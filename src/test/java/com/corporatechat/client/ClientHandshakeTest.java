package com.corporatechat.client;

import com.corporatechat.concurrency.ChatPorts;
import com.corporatechat.concurrency.ServerFixture;
import com.corporatechat.concurrency.TestClient;
import org.junit.jupiter.api.Test;

import javax.crypto.SecretKey;
import java.net.Socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

/** The client half of the login exchange against the real M3 server. */
class ClientHandshakeTest {

    @Test
    void successfulLoginReturnsAn256BitAesSessionKey() throws Exception {
        try (ServerFixture fx = new ServerFixture(); Socket s = TestClient.open(fx.chatPort())) {
            SecretKey key = ClientHandshake.login(s, "alice", "test");
            assertEquals("AES", key.getAlgorithm());
            assertEquals(32, key.getEncoded().length);
        }
    }

    @Test
    void wrongPasswordGivesAUserFriendlyMessage() throws Exception {
        try (ServerFixture fx = new ServerFixture(); Socket s = TestClient.open(fx.chatPort())) {
            try {
                ClientHandshake.login(s, "alice", "nope");
                fail("expected LoginFailedException");
            } catch (ClientHandshake.LoginFailedException e) {
                assertEquals("Invalid credentials.", e.getMessage());
            }
        }
    }

    @Test
    void lockoutReasonReachesTheLoginScreen() throws Exception {
        ChatPorts.Auth auth = (u, p) -> { throw new ChatPorts.LoginRejectedException("account locked until 14:05"); };
        try (ServerFixture fx = new ServerFixture(auth); Socket s = TestClient.open(fx.chatPort())) {
            try {
                ClientHandshake.login(s, "alice", "x");
                fail("expected LoginFailedException");
            } catch (ClientHandshake.LoginFailedException e) {
                assertEquals("Account locked until 14:05.", e.getMessage());
            }
        }
    }
}
