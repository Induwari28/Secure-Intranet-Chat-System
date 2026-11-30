package com.corporatechat.concurrency.admin;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.WritableByteChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Per-channel state for the NIO admin console: buffers, line parser, auth state.
 * Both buffers are kept in "write mode" between calls (position = bytes held),
 * so every method that flips a buffer must restore it with compact().
 */
final class AdminSession {
    static final int MAX_LINE = 512;

    private final ByteBuffer in  = ByteBuffer.allocate(1024);
    private final ByteBuffer out = ByteBuffer.allocate(4096);

    private boolean authenticated;
    private boolean closing;
    private boolean overflow;
    private int failures;
    private Runnable afterFlush;

    /** Buffer the selector loop reads into (write mode). */
    ByteBuffer inBuffer() { return in; }

    /**
     * Extracts every complete line currently buffered. Partial trailing data stays in the
     * buffer until the rest arrives, which is what makes one-byte-at-a-time clients work.
     */
    List<String> drainLines() {
        List<String> lines = new ArrayList<>();
        in.flip();                                   // write mode -> read mode
        int lineStart = in.position();
        for (int i = in.position(); i < in.limit(); i++) {
            if (in.get(i) != '\n') continue;
            int end = i;
            if (end > lineStart && in.get(end - 1) == '\r') end--;   // accept CRLF (telnet)
            if (end - lineStart > MAX_LINE) { overflow = true; }
            else {
                byte[] b = new byte[end - lineStart];
                in.get(lineStart, b);                // absolute get: does not move position
                lines.add(new String(b, StandardCharsets.UTF_8));
            }
            lineStart = i + 1;
        }
        in.position(lineStart);                      // skip consumed lines
        if (in.remaining() > MAX_LINE) overflow = true;   // unterminated line too long
        in.compact();                                // back to write mode, keeps the partial tail
        return lines;
    }

    boolean overflowed() { return overflow; }

    /** Queue a reply line. If the client is not reading and the buffer fills, drop the client. */
    void reply(String text) {
        byte[] b = (text + "\n").getBytes(StandardCharsets.UTF_8);
        if (b.length > out.remaining()) { closing = true; return; }
        out.put(b);
    }

    boolean hasPendingOutput() { return out.position() > 0; }

    /** Writes as much as the socket accepts; the rest stays queued for the next OP_WRITE. */
    void drainTo(WritableByteChannel ch) throws IOException {
        out.flip();
        try { ch.write(out); }
        finally { out.compact(); }
    }

    boolean isAuthenticated() { return authenticated; }
    void setAuthenticated()   { authenticated = true; }
    int recordFailure()       { return ++failures; }

    boolean isClosing()       { return closing; }
    void closeAfterFlush()    { closing = true; }

    /** Action to run once the pending reply has been fully written (used by SHUTDOWN). */
    void afterFlush(Runnable r) { afterFlush = r; }
    Runnable takeAfterFlush() { Runnable r = afterFlush; afterFlush = null; return r; }
}
