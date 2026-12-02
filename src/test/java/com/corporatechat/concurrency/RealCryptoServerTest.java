package com.corporatechat.concurrency;

import com.corporatechat.concurrency.stub.StubPorts;
import com.corporatechat.model.MessageDto;
import com.corporatechat.model.MessageDto.MessageType;
import com.corporatechat.nio.M4_FrameCodec;
import com.corporatechat.security.M2_CryptoEngine;
import org.junit.jupiter.api.Test;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.*;

/** The same server, but with Member 2's real AES-256-GCM (sequence number as AAD) on both ends. */
class RealCryptoServerTest {

    private static final class Server implements AutoCloseable {
        final M2_CryptoEngine crypto = new M2_CryptoEngine();
        final ServerSocket socket;
        final MessageRouter router = new MessageRouter(crypto);
        final M3_ConnectionOrchestrator orch;

        Server() throws IOException {
            socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            orch = new M3_ConnectionOrchestrator(socket, crypto, StubPorts.AUTH, new StubPorts.InMemorySink(), router);
            orch.start();
        }
        TestClient client(String user) throws Exception { return TestClient.connect(socket.getLocalPort(), user, crypto); }
        @Override public void close() { orch.shutdown(); }
    }

    @Test
    void chatRoundTripWorksWithRealAesGcm() throws Exception {
        try (Server srv = new Server(); TestClient alice = srv.client("alice"); TestClient bob = srv.client("bob")) {
            alice.send(MessageType.CHAT_BROADCAST, null, "hello over AES-GCM");
            MessageDto got = bob.await("hello over AES-GCM", 2000);
            assertNotNull(got);
            assertEquals("alice", got.getSender());
            alice.send(MessageType.CHAT_DIRECT, "bob", "private");
            assertNotNull(bob.await("private", 2000));
        }
    }

    @Test
    void concurrentBroadcastsStayValidUnderRealGcm() throws Exception {
        final int threads = 8, perThread = 60;
        try (Server srv = new Server(); TestClient bob = srv.client("bob")) {
            assertNotNull(bob.await("bob joined", 2000));
            CountDownLatch go = new CountDownLatch(1);
            List<Thread> workers = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                final int id = t;
                workers.add(Thread.startVirtualThread(() -> {
                    try { go.await(); } catch (InterruptedException e) { return; }
                    for (int i = 0; i < perThread; i++) srv.router.broadcast(ServerMessages.notice("m-" + id + "-" + i));
                }));
            }
            go.countDown();
            int received = 0;        // a wrong sequence number would fail GCM authentication on the client
            while (received < threads * perThread) {
                MessageDto m = bob.next(3000);
                assertNotNull(m, "lost or rejected frames after " + received);
                if (m.getContent().startsWith("m-")) received++;
            }
            for (Thread w : workers) w.join();
            assertEquals(threads * perThread, received);
        }
    }

    private static byte[] clientFrame(M2_CryptoEngine crypto, SecretKey key, long seq, String text) throws Exception {
        return crypto.encrypt(new MessageDto(MessageType.CHAT_BROADCAST, "mallory", null, text).toJsonBytes(), key, seq);
    }

    private static SecretKey keyFrom(MessageDto sessionKey) {
        return new SecretKeySpec(Base64.getDecoder().decode(sessionKey.getContent()), "AES");
    }

    @Test
    void replayedFrameIsRejectedByRealGcmAndOnlyTheAttackerIsDropped() throws Exception {
        try (Server srv = new Server(); TestClient bob = srv.client("bob"); Socket s = TestClient.open(srv.socket.getLocalPort())) {
            SecretKey key = keyFrom(TestClient.rawLogin(s, "mallory", "test"));
            byte[] frame = clientFrame(srv.crypto, key, 0, "once");
            M4_FrameCodec.writeFrame(s.getOutputStream(), frame);
            M4_FrameCodec.writeFrame(s.getOutputStream(), frame);      // identical bytes again = replay

            assertNotNull(bob.await("once", 2000));
            assertNotNull(bob.await("mallory left", 2000));
            assertNull(bob.await("once", 400));
        }
    }

    @Test
    void tamperedCiphertextIsRejectedByTheGcmTag() throws Exception {
        try (Server srv = new Server(); TestClient bob = srv.client("bob"); Socket s = TestClient.open(srv.socket.getLocalPort())) {
            SecretKey key = keyFrom(TestClient.rawLogin(s, "mallory", "test"));
            byte[] frame = clientFrame(srv.crypto, key, 0, "do not deliver");
            frame[frame.length - 1] ^= 0x01;                            // flip one bit of the authentication tag
            M4_FrameCodec.writeFrame(s.getOutputStream(), frame);

            assertNotNull(bob.await("mallory left", 2000));
            assertNull(bob.await("do not deliver", 400));
        }
    }

    @Test
    void anOversizedMessageIsSkippedWithoutBreakingTheRouter() throws Exception {
        try (Server srv = new Server(); TestClient bob = srv.client("bob")) {
            assertNotNull(bob.await("bob joined", 2000));
            srv.router.broadcast(ServerMessages.notice("x".repeat(2_000_000)));   // cannot fit in one 1 MB frame
            srv.router.broadcast(ServerMessages.notice("after the big one"));
            assertNotNull(bob.await("after the big one", 2000));                  // still connected, sequence still in step
            assertTrue(srv.router.isOnline("bob"));
        }
    }
}
