package com.corporatechat.concurrency;

import com.corporatechat.model.MessageDto;
import com.corporatechat.model.MessageDto.MessageType;
import com.corporatechat.nio.M4_FrameCodec;

import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public class M3_ConnectionOrchestrator {
    private static final int LOGIN_TIMEOUT_MS = 15_000;
    private static final int IDLE_TIMEOUT_MS  = 10 * 60_000;
    private static final int MAX_QUERY_CHARS  = 200;
    private static final int MAX_HISTORY_ROWS = 100;

    private final ServerSocket serverSocket;     // SSLServerSocket from M1 in production
    private final ChatPorts.Crypto crypto;
    private final ChatPorts.Auth auth;
    private final ChatPorts.MessageSink sink;
    private final MessageRouter router;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean stopped = new AtomicBoolean(false);
    private final List<Runnable> stopHooks = new CopyOnWriteArrayList<>();
    private volatile long startedAtMillis;
    private ExecutorService executor;
    private Thread acceptor;

    public M3_ConnectionOrchestrator(ServerSocket ss, ChatPorts.Crypto crypto, ChatPorts.Auth auth,
                                     ChatPorts.MessageSink sink, MessageRouter router) {
        this.serverSocket = ss; this.crypto = crypto; this.auth = auth;
        this.sink = sink; this.router = router;
    }

    public MessageRouter router() { return router; }
    public boolean isRunning() { return running.get(); }
    public long uptimeSeconds() {
        return running.get() ? (System.currentTimeMillis() - startedAtMillis) / 1000 : 0;
    }
    /** Runs at the very start of shutdown step 1 (e.g. to close the admin port). */
    public void onStop(Runnable hook) { stopHooks.add(hook); }

    public void start() {
        if (!running.compareAndSet(false, true)) return;
        startedAtMillis = System.currentTimeMillis();
        executor = Executors.newVirtualThreadPerTaskExecutor();
        acceptor = new Thread(this::acceptLoop, "acceptor");
        acceptor.start();
        Runtime.getRuntime().addShutdownHook(new Thread(this::shutdown, "shutdown-hook"));
        log("listening on port " + serverSocket.getLocalPort());
    }

    private void acceptLoop() {
        while (running.get()) {
            try {
                Socket s = serverSocket.accept();      // TLS handshake happens later, in the worker
                executor.submit(() -> handle(s));
            } catch (IOException e) {
                if (running.get()) log("accept failed: " + e.getMessage());
            }
        }
    }

    // ---- one connection, start to finish (runs on its own virtual thread) --------------------

    private void handle(Socket socket) {
        ClientConnection conn = null;
        boolean joined = false;
        try {
            socket.setSoTimeout(LOGIN_TIMEOUT_MS);      // covers handshake + login
            if (socket instanceof SSLSocket ssl) ssl.startHandshake();
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();

            // 1. login: plaintext at application layer, protected by TLS
            MessageDto login = readPlain(in);
            if (login == null || login.getType() != MessageType.LOGIN_REQUEST) {
                sendPlain(out, loginResponse(null, "FAILED: login expected"));
                return;
            }
            LoginResult result = authenticate(login.getSender(), login.getContent());
            if (result.user() == null) {
                sendPlain(out, loginResponse(login.getSender(), result.failure()));
                return;
            }
            String user = result.user();

            // 2. create session; register + deliver key while holding the write lock so that
            //    no broadcast can reach this client before it has received its key
            ClientConnection c = new ClientConnection(user, socket, crypto.generateSessionKey());
            conn = c;
            boolean registered;
            c.writeLock.lock();
            try {
                registered = router.register(c);
                sendPlain(out, registered
                        ? new MessageDto(MessageType.SESSION_KEY, ServerMessages.SERVER, user,
                        Base64.getEncoder().encodeToString(c.key.getEncoded()))
                        : loginResponse(user, "FAILED: already logged in"));
            } finally { c.writeLock.unlock(); }
            if (!registered) return;

            // 3. encrypted chat loop
            socket.setSoTimeout(IDLE_TIMEOUT_MS);
            joined = true;
            router.broadcast(ServerMessages.notice(user + " joined"));
            chatLoop(c);

        } catch (SocketTimeoutException e) {
            log("timeout: " + socket.getRemoteSocketAddress());
        } catch (IOException | GeneralSecurityException | IllegalArgumentException e) {
            log("connection closed: " + e.getClass().getSimpleName());   // never log message contents
        } finally {
            if (conn != null) router.unregister(conn);
            try { socket.close(); } catch (IOException ignored) {}
            if (joined && running.get()) router.broadcast(ServerMessages.notice(conn.username + " left"));
        }
    }

    private static final String GENERIC_FAILURE = "FAILED: invalid credentials";

    private record LoginResult(String user, String failure) {}

    /** Wrong password and unknown user give the same text; only an explicit LoginRejectedException (e.g. lockout) differs. */
    private LoginResult authenticate(String user, String pass) {
        if (user == null || user.isBlank() || pass == null) return new LoginResult(null, GENERIC_FAILURE);
        try {
            String name = auth.authenticate(user, pass);
            return name != null ? new LoginResult(name, null) : new LoginResult(null, GENERIC_FAILURE);
        } catch (ChatPorts.LoginRejectedException e) {
            return new LoginResult(null, "FAILED: " + e.getMessage());
        } catch (RuntimeException e) {
            return new LoginResult(null, GENERIC_FAILURE);
        }
    }

    private void chatLoop(ClientConnection c) throws IOException, GeneralSecurityException {
        while (running.get()) {
            byte[] frame = M4_FrameCodec.readFrame(c.in);
            if (frame == null) return;                                // clean disconnect by client
            byte[] plain = crypto.decrypt(frame, c.key, c.recvSeq);   // throws on replay / tamper
            c.recvSeq++;                                              // only after success
            MessageDto m = MessageDto.fromJsonBytes(plain);
            m.setSender(c.username);                                  // never trust the client's sender...
            m.setTimestamp(System.currentTimeMillis());               // ...or its clock
            switch (m.getType()) {
                case CHAT_BROADCAST -> { m.setRecipient(null); router.broadcast(m); sink.logAsync(m); }
                case CHAT_DIRECT    -> direct(c, m);
                case HISTORY_SEARCH -> historySearch(c, m);
                default -> throw new IOException("unexpected message type " + m.getType());
            }
        }
    }

    private void direct(ClientConnection c, MessageDto m) {
        String target = m.getRecipient();
        if (m.isBroadcast()) {
            router.sendDirect(c.username, ServerMessages.error(c.username, "Direct message needs a recipient"));
        } else if (!router.sendDirect(target, m)) {
            router.sendDirect(c.username, ServerMessages.error(c.username, "User offline: " + target));
        } else {
            // the client UI only shows messages it receives, so echo to the sender (once, even for self-DM)
            if (!target.equals(c.username)) router.sendDirect(c.username, m);
            sink.logAsync(m);
        }
    }

    /** Runs the search on M5's pool and replies from a separate virtual thread, so chat stays responsive. */
    private void historySearch(ClientConnection c, MessageDto req) {
        String query = req.getContent() == null ? "" : req.getContent().trim();
        if (query.isEmpty() || query.length() > MAX_QUERY_CHARS) {
            router.sendDirect(c.username, ServerMessages.error(c.username, "Invalid search query"));
            return;
        }
        Future<List<MessageDto>> pending;
        try { pending = sink.searchHistory(query); }
        catch (RuntimeException e) {
            router.sendDirect(c.username, ServerMessages.error(c.username, "History search unavailable"));
            return;
        }
        Thread.startVirtualThread(() -> {
            MessageDto reply;
            try {
                reply = new MessageDto(MessageType.HISTORY_RESPONSE, ServerMessages.SERVER, c.username,
                        formatHistory(c.username, pending.get(10, TimeUnit.SECONDS)));
            } catch (Exception e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                reply = ServerMessages.error(c.username, "History search failed");
            }
            router.sendDirect(c.username, reply);
        });
    }

    /** Privacy filter: a user may only see broadcasts and direct messages they sent or received. */
    private static String formatHistory(String viewer, List<MessageDto> rows) {
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (MessageDto r : rows) {
            boolean visible = r.isBroadcast() || viewer.equals(r.getSender()) || viewer.equals(r.getRecipient());
            if (!visible) continue;
            if (shown++ == MAX_HISTORY_ROWS) { sb.append("... (more results not shown)"); break; }
            sb.append('[').append(Instant.ofEpochMilli(r.getTimestamp())).append("] ")
                    .append(r.getSender()).append(" -> ").append(r.isBroadcast() ? MessageDto.BROADCAST : r.getRecipient())
                    .append(": ").append(r.getContent()).append('\n');
        }
        return shown == 0 ? "No matching messages" : sb.toString().stripTrailing();
    }

    private MessageDto loginResponse(String user, String text) {
        return new MessageDto(MessageType.LOGIN_RESPONSE, ServerMessages.SERVER, user, text);
    }

    private MessageDto readPlain(InputStream in) throws IOException {
        byte[] frame = M4_FrameCodec.readFrame(in);
        return frame == null ? null : MessageDto.fromJsonBytes(frame);   // IllegalArgumentException if malformed
    }

    private void sendPlain(OutputStream out, MessageDto m) throws IOException {
        M4_FrameCodec.writeFrame(out, m.toJsonBytes());
    }

    /** 3-step graceful shutdown. Idempotent: safe from Ctrl+C hook, admin command, or tests. */
    public void shutdown() {
        if (!stopped.compareAndSet(false, true)) return;
        running.set(false);

        log("[1/3] stop accepting new connections");
        for (Runnable hook : stopHooks) {
            try { hook.run(); } catch (RuntimeException e) { log("stop hook failed: " + e); }
        }
        try { serverSocket.close(); } catch (IOException ignored) {}
        try { if (acceptor != null) acceptor.join(2000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }

        log("[2/3] draining active sessions");
        router.broadcast(ServerMessages.notice("Server is shutting down"));
        router.closeAll();
        if (executor != null) {
            executor.shutdown();
            try {
                if (!executor.awaitTermination(10, TimeUnit.SECONDS)) executor.shutdownNow();
            } catch (InterruptedException e) { executor.shutdownNow(); Thread.currentThread().interrupt(); }
        }

        log("[3/3] flushing background tasks (M5)");
        try { sink.shutdown(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        log("shutdown complete");
    }

    private static void log(String s) { System.out.println("[M3] " + s); }
}
