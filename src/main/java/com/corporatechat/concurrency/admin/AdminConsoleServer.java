package com.corporatechat.concurrency.admin;

import com.corporatechat.concurrency.M3_ConnectionOrchestrator;
import com.corporatechat.concurrency.MessageRouter;
import com.corporatechat.concurrency.ServerMessages;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Iterator;
import java.util.Locale;
import java.util.TreeSet;

/**
 * Non-blocking admin console (NIO): ONE thread multiplexes every admin connection with a Selector,
 * in contrast to the chat server's one-virtual-thread-per-connection model.
 * Loopback only; every session must AUTH with a token before issuing commands.
 */
public final class AdminConsoleServer implements Runnable {
    private static final int MAX_AUTH_FAILURES = 3;

    private final Selector selector;
    private final ServerSocketChannel server;
    private final byte[] token;
    private final MessageRouter router;
    private final M3_ConnectionOrchestrator orchestrator;
    private volatile boolean running = true;

    public AdminConsoleServer(int port, MessageRouter router, M3_ConnectionOrchestrator orchestrator,
                              String token) throws IOException {
        if (token == null || token.isBlank()) throw new IllegalArgumentException("admin token required");
        this.token = token.getBytes(StandardCharsets.UTF_8);
        this.router = router;
        this.orchestrator = orchestrator;
        this.selector = Selector.open();
        this.server = ServerSocketChannel.open();
        server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));   // 127.0.0.1 only
        server.configureBlocking(false);
        server.register(selector, SelectionKey.OP_ACCEPT);
    }

    /** Token comes from the environment (never hard-coded): ADMIN_TOKEN, or -Dadmin.token for dev. */
    public static String tokenFromEnvironment() {
        String t = System.getenv("ADMIN_TOKEN");
        if (t == null || t.isBlank()) t = System.getProperty("admin.token");
        if (t == null || t.isBlank()) throw new IllegalStateException("ADMIN_TOKEN is not set");
        return t;
    }

    public int port() throws IOException { return ((InetSocketAddress) server.getLocalAddress()).getPort(); }

    public void start() { new Thread(this, "admin-nio").start(); }

    public void stop() { running = false; selector.wakeup(); }   // wakeup() is required: select() blocks

    @Override public void run() {
        try {
            while (running) {
                selector.select();
                if (!running) break;
                Iterator<SelectionKey> it = selector.selectedKeys().iterator();
                while (it.hasNext()) {
                    SelectionKey key = it.next();
                    it.remove();                                   // easy to forget -> busy loop
                    try {
                        if (!key.isValid()) continue;
                        if (key.isAcceptable()) accept();
                        if (key.isValid() && key.isReadable()) read(key);
                        if (key.isValid() && key.isWritable()) flush(key);
                    } catch (IOException | CancelledKeyException e) {
                        close(key);
                    }
                }
            }
        } catch (IOException e) {
            System.out.println("[admin] selector error: " + e.getMessage());
        } finally {
            closeEverything();
        }
    }

    private void accept() throws IOException {
        SocketChannel ch = server.accept();
        if (ch == null) return;
        ch.configureBlocking(false);
        SelectionKey key = ch.register(selector, SelectionKey.OP_READ, new AdminSession());
        ((AdminSession) key.attachment()).reply("OK admin console ready - AUTH <token>");
        flush(key);
    }

    private void read(SelectionKey key) throws IOException {
        SocketChannel ch = (SocketChannel) key.channel();
        AdminSession s = (AdminSession) key.attachment();
        int n = ch.read(s.inBuffer());
        if (n < 0) { close(key); return; }                         // client closed
        for (String line : s.drainLines()) {
            handle(s, line);
            if (s.isClosing()) break;
        }
        if (s.overflowed() && !s.isClosing()) { s.reply("ERR line too long"); s.closeAfterFlush(); }
        flush(key);
    }

    /** Writes pending output; registers OP_WRITE only while something is left unsent. */
    private void flush(SelectionKey key) throws IOException {
        SocketChannel ch = (SocketChannel) key.channel();
        AdminSession s = (AdminSession) key.attachment();
        s.drainTo(ch);
        if (s.hasPendingOutput()) {
            key.interestOps(s.isClosing() ? SelectionKey.OP_WRITE
                                          : SelectionKey.OP_READ | SelectionKey.OP_WRITE);
            return;
        }
        Runnable after = s.takeAfterFlush();
        if (after != null) after.run();
        if (s.isClosing()) close(key);
        else key.interestOps(SelectionKey.OP_READ);
    }

    // ---- commands -------------------------------------------------------------------------

    private void handle(AdminSession s, String line) {
        String[] p = line.trim().split("\\s+", 2);
        String cmd = p[0].toUpperCase(Locale.ROOT);
        String arg = p.length > 1 ? p[1].trim() : "";
        if (cmd.isEmpty()) return;

        if (!s.isAuthenticated()) {
            if (cmd.equals("AUTH") && tokenMatches(arg)) {
                s.setAuthenticated();
                s.reply("OK authenticated");
            } else if (s.recordFailure() >= MAX_AUTH_FAILURES) {
                s.reply("ERR too many failures");
                s.closeAfterFlush();
            } else {
                s.reply(cmd.equals("AUTH") ? "ERR invalid token" : "ERR authenticate first: AUTH <token>");
            }
            return;                                                // never echo or log the token
        }

        switch (cmd) {
            case "HELP"   -> s.reply("OK commands: STATUS USERS KICK <user> BROADCAST <text> SHUTDOWN QUIT");
            case "STATUS" -> s.reply("OK running=" + orchestrator.isRunning()
                    + " users=" + router.onlineUsers().size()
                    + " uptime=" + orchestrator.uptimeSeconds() + "s");
            case "USERS"  -> s.reply("OK " + String.join(",", new TreeSet<>(router.onlineUsers())));
            case "KICK"   -> {
                if (arg.isEmpty()) s.reply("ERR usage: KICK <user>");
                else if (!router.isOnline(arg)) s.reply("ERR no such user");
                else {
                    Thread.startVirtualThread(() -> router.kick(arg));   // closing a TLS socket may block
                    s.reply("OK kicked " + arg);
                }
            }
            case "BROADCAST" -> {
                if (arg.isEmpty()) s.reply("ERR usage: BROADCAST <text>");
                else {
                    // never write to chat sockets on the selector thread: a slow client would stall every admin
                    Thread.startVirtualThread(() -> router.broadcast(ServerMessages.notice("[ADMIN] " + arg)));
                    s.reply("OK broadcast queued");
                }
            }
            case "SHUTDOWN" -> {
                s.reply("OK shutting down");
                // platform (non-daemon) thread: virtual threads are daemons, so the JVM could exit before step 3
                s.afterFlush(() -> new Thread(orchestrator::shutdown, "admin-shutdown").start());
                s.closeAfterFlush();
            }
            case "QUIT"   -> { s.reply("OK bye"); s.closeAfterFlush(); }
            default       -> s.reply("ERR unknown command (try HELP)");
        }
    }

    private boolean tokenMatches(String candidate) {
        return MessageDigest.isEqual(token, candidate.getBytes(StandardCharsets.UTF_8)); // constant time
    }

    // ---- cleanup --------------------------------------------------------------------------

    private void close(SelectionKey key) {
        key.cancel();
        try { key.channel().close(); } catch (IOException ignored) {}
    }

    private void closeEverything() {
        try {
            for (SelectionKey k : selector.keys()) { try { k.channel().close(); } catch (IOException ignored) {} }
            selector.close();
        } catch (IOException ignored) {}
        System.out.println("[admin] console stopped");
    }
}
