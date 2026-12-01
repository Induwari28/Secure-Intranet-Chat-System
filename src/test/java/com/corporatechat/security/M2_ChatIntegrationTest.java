package com.corporatechat.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Base64;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;

import com.corporatechat.concurrency.M3_ConnectionOrchestrator;
import com.corporatechat.concurrency.MessageRouter;
import com.corporatechat.concurrency.TestClient;
import com.corporatechat.concurrency.stub.StubPorts;
import com.corporatechat.model.MessageDto;
import com.corporatechat.model.MessageDto.MessageType;
import com.corporatechat.nio.M4_FrameCodec;

/** Exercises real AES-GCM across the server and client socket transports. */
class M2_ChatIntegrationTest {

    @Test
    void encryptedBroadcastAndDirectMessagesFlowBetweenClients() throws Exception {
        try (TestServer server = new TestServer();
                TestClient alice = TestClient.connect(server.port(), "alice", new M2_CryptoEngine());
                TestClient bob = TestClient.connect(server.port(), "bob", new M2_CryptoEngine())) {
            alice.send(MessageType.CHAT_BROADCAST, null, "team update");
            MessageDto broadcast = bob.await("team update", 2000);
            assertNotNull(broadcast);
            assertEquals("alice", broadcast.getSender());

            bob.send(MessageType.CHAT_DIRECT, "alice", "private reply");
            MessageDto direct = alice.await("private reply", 2000);
            assertNotNull(direct);
            assertEquals(MessageType.CHAT_DIRECT, direct.getType());
            assertEquals("bob", direct.getSender());
            assertEquals("alice", direct.getRecipient());
        }
    }

    @Test
    void replayedEncryptedFrameDisconnectsOnlyAttacker() throws Exception {
        try (TestServer server = new TestServer();
                TestClient bob = TestClient.connect(server.port(), "bob", new M2_CryptoEngine());
                Socket attacker = TestClient.open(server.port())) {
            MessageDto login = TestClient.rawLogin(attacker, "mallory", "test");
            assertEquals(MessageType.SESSION_KEY, login.getType());
            SecretKey key = new SecretKeySpec(Base64.getDecoder().decode(login.getContent()), "AES");
            byte[] frame = new M2_CryptoEngine().encrypt(
                    new MessageDto(MessageType.CHAT_BROADCAST, "mallory", null, "once only")
                            .toJsonBytes(), key, 0);
            M4_FrameCodec.writeFrame(attacker.getOutputStream(), frame);
            M4_FrameCodec.writeFrame(attacker.getOutputStream(), frame);

            assertNotNull(bob.await("once only", 2000));
            assertNotNull(bob.await("mallory left", 2000));
            assertNull(bob.await("once only", 300));
            assertFalse(server.router.isOnline("mallory"));
            bob.send(MessageType.CHAT_BROADCAST, null, "still connected");
            assertNotNull(bob.await("still connected", 2000));
        }
    }

    private static final class TestServer implements AutoCloseable {
        private final ServerSocket listener;
        private final M3_ConnectionOrchestrator orchestrator;
        private final MessageRouter router;

        private TestServer() throws Exception {
            listener = new ServerSocket(0, 20, InetAddress.getLoopbackAddress());
            M2_CryptoEngine crypto = new M2_CryptoEngine();
            router = new MessageRouter(crypto);
            orchestrator = new M3_ConnectionOrchestrator(listener, crypto, StubPorts.AUTH,
                    new StubPorts.InMemorySink(), router);
            orchestrator.start();
        }

        private int port() {
            return listener.getLocalPort();
        }

        @Override
        public void close() {
            orchestrator.shutdown();
        }
    }
}
