package com.corporatechat.concurrency;

import com.corporatechat.concurrency.admin.AdminConsoleServer;
import com.corporatechat.concurrency.stub.StubPorts;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;

/** A complete M3 server on ephemeral loopback ports (plain TCP, so tests need no keystore files). */
public final class ServerFixture implements AutoCloseable {
    public static final String ADMIN_TOKEN = "test-token-123";

    public final StubPorts.InMemorySink sink = new StubPorts.InMemorySink();
    public final SeqCrypto crypto = new SeqCrypto();
    public final MessageRouter router = new MessageRouter(crypto);
    public final M3_ConnectionOrchestrator orch;
    public final AdminConsoleServer admin;
    private final ServerSocket chat;

    public ServerFixture() throws IOException { this(StubPorts.AUTH); }

    public ServerFixture(ChatPorts.Auth auth) throws IOException {
        chat = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        orch = new M3_ConnectionOrchestrator(chat, crypto, auth, sink, router);
        admin = new AdminConsoleServer(0, router, orch, ADMIN_TOKEN);
        orch.onStop(admin::stop);
        orch.start();
        admin.start();
    }

    public int chatPort()  { return chat.getLocalPort(); }
    public int adminPort() throws IOException { return admin.port(); }

    @Override public void close() { orch.shutdown(); }   // idempotent
}
