package com.corporatechat.concurrency;

import com.corporatechat.model.MessageDto;
import com.corporatechat.model.MessageDto.MessageType;
import com.corporatechat.nio.M4_FrameCodec;
import org.junit.jupiter.api.Test;

import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.*;

/** End-to-end tests of the M3 server using M4's real wire code and a sequence-checking crypto double. */
class ChatServerTest {

    private TestClient connect(ServerFixture fx, String user) throws Exception {
        return TestClient.connect(fx.chatPort(), user, fx.crypto);
    }

    @Test
    void loginDeliversSessionKeyThenSequencedChatFlows() throws Exception {
        try (ServerFixture fx = new ServerFixture(); TestClient alice = connect(fx, "alice")) {
            MessageDto joined = alice.await("alice joined", 2000);
            assertNotNull(joined);
            assertEquals(MessageType.CHAT_BROADCAST, joined.getType());
            assertEquals("SERVER", joined.getSender());

            alice.send(MessageType.CHAT_BROADCAST, null, "hello");
            MessageDto echo = alice.await("hello", 2000);
            assertNotNull(echo);
            assertEquals("alice", echo.getSender());
            assertEquals(1, alice.transport.getSendSeq());
            assertTrue(alice.transport.getRecvSeq() >= 2);
        }
    }

    @Test
    void broadcastReachesEveryoneAndSenderCannotBeSpoofed() throws Exception {
        try (ServerFixture fx = new ServerFixture();
             TestClient alice = connect(fx, "alice"); TestClient bob = connect(fx, "bob")) {
            alice.transport.send(new MessageDto(MessageType.CHAT_BROADCAST, "mallory", "ALL", "hi all"));
            MessageDto got = bob.await("hi all", 2000);
            assertNotNull(got);
            assertEquals("alice", got.getSender());      // server overwrote the forged sender
            assertTrue(got.isBroadcast());
        }
    }

    @Test
    void directMessageGoesToRecipientAndSenderOnly() throws Exception {
        try (ServerFixture fx = new ServerFixture(); TestClient alice = connect(fx, "alice");
             TestClient bob = connect(fx, "bob"); TestClient carol = connect(fx, "carol")) {
            alice.send(MessageType.CHAT_DIRECT, "bob", "secret plan");
            MessageDto atBob = bob.await("secret plan", 2000);
            assertNotNull(atBob);
            assertEquals(MessageType.CHAT_DIRECT, atBob.getType());
            assertNotNull(alice.await("secret plan", 2000));           // echo so the sender's UI shows it
            assertNull(carol.await("secret plan", 600));               // third party never sees it
        }
    }

    @Test
    void directMessageToOfflineUserReturnsError() throws Exception {
        try (ServerFixture fx = new ServerFixture(); TestClient alice = connect(fx, "alice")) {
            alice.send(MessageType.CHAT_DIRECT, "ghost", "anyone there?");
            MessageDto err = alice.await("User offline", 2000);
            assertNotNull(err);
            assertEquals(MessageType.ERROR, err.getType());
        }
    }

    @Test
    void wrongPasswordIsRejected() throws Exception {
        try (ServerFixture fx = new ServerFixture(); Socket s = TestClient.open(fx.chatPort())) {
            MessageDto reply = TestClient.rawLogin(s, "alice", "wrong");
            assertEquals(MessageType.LOGIN_RESPONSE, reply.getType());
            assertTrue(reply.getContent().startsWith("FAILED"));
            assertFalse(fx.router.isOnline("alice"));
        }
    }

    @Test
    void lockedAccountGetsASpecificMessageButUnknownUserDoesNot() throws Exception {
        ChatPorts.Auth auth = (u, p) -> {
            if (u.equals("locky")) throw new ChatPorts.LoginRejectedException("account locked until 14:05");
            return null;
        };
        try (ServerFixture fx = new ServerFixture(auth)) {
            try (Socket s = TestClient.open(fx.chatPort())) {
                MessageDto locked = TestClient.rawLogin(s, "locky", "whatever");
                assertEquals(MessageType.LOGIN_RESPONSE, locked.getType());
                assertEquals("FAILED: account locked until 14:05", locked.getContent());
            }
            try (Socket s = TestClient.open(fx.chatPort())) {
                MessageDto unknown = TestClient.rawLogin(s, "nobody", "whatever");
                assertEquals("FAILED: invalid credentials", unknown.getContent());
            }
        }
    }

    @Test
    void duplicateLoginIsRejectedAndOriginalSessionSurvives() throws Exception {
        try (ServerFixture fx = new ServerFixture(); TestClient alice = connect(fx, "alice");
             Socket second = TestClient.open(fx.chatPort())) {
            MessageDto reply = TestClient.rawLogin(second, "alice", "test");
            assertEquals(MessageType.LOGIN_RESPONSE, reply.getType());
            assertTrue(reply.getContent().contains("already logged in"));

            alice.send(MessageType.CHAT_BROADCAST, null, "still here");
            assertNotNull(alice.await("still here", 2000));
        }
    }

    @Test
    void malformedLoginFrameIsDroppedAndServerKeepsServing() throws Exception {
        try (ServerFixture fx = new ServerFixture(); Socket bad = TestClient.open(fx.chatPort())) {
            M4_FrameCodec.writeFrame(bad.getOutputStream(), "this is not json".getBytes());
            assertNull(M4_FrameCodec.readFrame(bad.getInputStream()));      // server closed it
            try (TestClient ok = connect(fx, "alice")) {                      // and is still healthy
                assertNotNull(ok.await("alice joined", 2000));
            }
        }
    }

    @Test
    void replayedFrameDropsOnlyThatConnection() throws Exception {
        try (ServerFixture fx = new ServerFixture(); TestClient bob = connect(fx, "bob")) {
            Socket s = TestClient.open(fx.chatPort());
            MessageDto first = TestClient.rawLogin(s, "mallory", "test");
            javax.crypto.SecretKey key = new javax.crypto.spec.SecretKeySpec(
                    java.util.Base64.getDecoder().decode(first.getContent()), "AES");

            byte[] frame = fx.crypto.encrypt(
                    new MessageDto(MessageType.CHAT_BROADCAST, "mallory", null, "once").toJsonBytes(), key, 0);
            M4_FrameCodec.writeFrame(s.getOutputStream(), frame);   // legitimate: sequence 0
            M4_FrameCodec.writeFrame(s.getOutputStream(), frame);   // replay: sequence 0 again

            assertNotNull(bob.await("once", 2000));                 // first copy delivered
            assertNotNull(bob.await("mallory left", 2000));         // replay killed only mallory
            assertNull(bob.await("once", 400));                     // and was never delivered twice
            bob.send(MessageType.CHAT_BROADCAST, null, "bob unaffected");
            assertNotNull(bob.await("bob unaffected", 2000));
            s.close();
        }
    }

    @Test
    void concurrentBroadcastsNeverBreakSequenceOrder() throws Exception {
        final int threads = 8, perThread = 60;
        try (ServerFixture fx = new ServerFixture(); TestClient bob = connect(fx, "bob")) {
            assertNotNull(bob.await("bob joined", 2000));
            CountDownLatch go = new CountDownLatch(1);
            List<Thread> workers = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                final int id = t;
                workers.add(Thread.startVirtualThread(() -> {
                    try { go.await(); } catch (InterruptedException e) { return; }
                    for (int i = 0; i < perThread; i++) fx.router.broadcast(ServerMessages.notice("m-" + id + "-" + i));
                }));
            }
            go.countDown();

            int received = 0;                      // SeqCrypto on the client throws if any frame is out of order
            while (received < threads * perThread) {
                MessageDto m = bob.next(3000);
                assertNotNull(m, "lost frames after " + received);
                if (m.getContent().startsWith("m-")) received++;
            }
            for (Thread w : workers) w.join();
            assertEquals(threads * perThread, received);
        }
    }

    @Test
    void historySearchShowsOnlyMessagesTheUserMayRead() throws Exception {
        try (ServerFixture fx = new ServerFixture(); TestClient alice = connect(fx, "alice");
             TestClient bob = connect(fx, "bob"); TestClient carol = connect(fx, "carol")) {
            alice.send(MessageType.CHAT_BROADCAST, null, "budget plan");
            alice.send(MessageType.CHAT_DIRECT, "bob", "budget secret");
            long end = System.currentTimeMillis() + 2000;
            while (fx.sink.logged().size() < 2 && System.currentTimeMillis() < end) Thread.sleep(20);
            assertEquals(2, fx.sink.logged().size());

            carol.send(MessageType.HISTORY_SEARCH, null, "budget");
            MessageDto forCarol = carol.awaitType(MessageType.HISTORY_RESPONSE, 2000);
            assertNotNull(forCarol);
            assertTrue(forCarol.getContent().contains("budget plan"));     // the public broadcast is found
            assertFalse(forCarol.getContent().contains("budget secret"));   // someone else's DM is hidden

            bob.send(MessageType.HISTORY_SEARCH, null, "budget");
            MessageDto forBob = bob.awaitType(MessageType.HISTORY_RESPONSE, 2000);
            assertNotNull(forBob);
            assertTrue(forBob.getContent().contains("budget secret"));       // his own DM is visible to him
        }
    }

    @Test
    void gracefulShutdownNotifiesClientsClosesSocketsAndFlushesSink() throws Exception {
        try (ServerFixture fx = new ServerFixture(); TestClient alice = connect(fx, "alice")) {
            assertNotNull(alice.await("alice joined", 2000));
            fx.orch.shutdown();
            assertNotNull(alice.await("shutting down", 2000));
            assertTrue(alice.awaitClosedByServer(2000));
            assertTrue(fx.sink.wasShutdown());
            assertFalse(fx.orch.isRunning());
        }
    }
}
