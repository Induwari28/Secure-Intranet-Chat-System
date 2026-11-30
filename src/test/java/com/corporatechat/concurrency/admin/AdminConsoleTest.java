package com.corporatechat.concurrency.admin;

import com.corporatechat.concurrency.ServerFixture;
import com.corporatechat.concurrency.TestClient;
import org.junit.jupiter.api.Test;

import java.io.*;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests of the Selector-based admin console. The key NIO checks send commands one byte per TCP segment,
 * split across writes, pipelined in one write, with CRLF, oversized and unauthenticated.
 */
class AdminConsoleTest {
    private static final String TOKEN = ServerFixture.ADMIN_TOKEN;

    /** Minimal blocking client for the line-based admin protocol. */
    private static final class Cli implements Closeable {
        private final Socket s;
        private final BufferedReader in;
        private final OutputStream out;

        Cli(int port) throws IOException {
            s = new Socket(InetAddress.getLoopbackAddress(), port);
            s.setTcpNoDelay(true);
            s.setSoTimeout(3000);
            in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            out = s.getOutputStream();
        }
        Cli authenticated() throws Exception { line(); send("AUTH " + TOKEN + "\n"); assertEquals("OK authenticated", line()); return this; }
        void send(String text) throws IOException { out.write(text.getBytes(StandardCharsets.UTF_8)); out.flush(); }
        void sendSlowly(String text) throws Exception {
            for (byte b : text.getBytes(StandardCharsets.UTF_8)) { out.write(b); out.flush(); Thread.sleep(8); }
        }
        String line() { try { return in.readLine(); } catch (IOException e) { return "<" + e.getClass().getSimpleName() + ">"; } }
        boolean closed() { try { return in.read() == -1; } catch (IOException e) { return false; } }
        @Override public void close() throws IOException { s.close(); }
    }

    @Test
    void bannerThenCommandsAreRefusedUntilAuthenticated() throws Exception {
        try (ServerFixture fx = new ServerFixture(); Cli c = new Cli(fx.adminPort())) {
            assertTrue(c.line().startsWith("OK admin console ready"));
            c.send("USERS\n");
            assertTrue(c.line().startsWith("ERR authenticate first"));
            c.send("AUTH wrong\n");
            assertEquals("ERR invalid token", c.line());
        }
    }

    @Test
    void commandsSentOneByteAtATimeAreReassembled() throws Exception {
        try (ServerFixture fx = new ServerFixture(); Cli c = new Cli(fx.adminPort())) {
            c.line();
            c.sendSlowly("AUTH " + TOKEN + "\n");
            assertEquals("OK authenticated", c.line());
            c.sendSlowly("STATUS\n");
            assertTrue(c.line().startsWith("OK running=true users=0"));
        }
    }

    @Test
    void crlfLineEndingsAndPipelinedCommandsWork() throws Exception {
        try (ServerFixture fx = new ServerFixture(); Cli c = new Cli(fx.adminPort()).authenticated()) {
            c.sendSlowly("USERS\r\n");
            assertTrue(c.line().startsWith("OK"));
            c.send("STATUS\nUSERS\nHELP\n");                      // three commands, one write
            assertTrue(c.line().startsWith("OK running"));
            assertTrue(c.line().startsWith("OK"));
            assertTrue(c.line().startsWith("OK commands:"));
        }
    }

    @Test
    void commandSplitAcrossTwoWritesWithPauseIsReassembled() throws Exception {
        try (ServerFixture fx = new ServerFixture(); Cli c = new Cli(fx.adminPort()).authenticated()) {
            c.send("KICK no");
            Thread.sleep(150);
            c.send("body\n");
            assertEquals("ERR no such user", c.line());
        }
    }

    @Test
    void oversizedLineIsRejectedAndSessionClosed() throws Exception {
        try (ServerFixture fx = new ServerFixture(); Cli c = new Cli(fx.adminPort())) {
            c.line();
            c.send("A".repeat(700));                              // no newline, larger than MAX_LINE
            assertEquals("ERR line too long", c.line());
            assertTrue(c.closed());
        }
    }

    @Test
    void threeFailedAuthAttemptsCloseTheSession() throws Exception {
        try (ServerFixture fx = new ServerFixture(); Cli c = new Cli(fx.adminPort())) {
            c.line();
            c.send("AUTH a\n"); c.line();
            c.send("AUTH b\n"); c.line();
            c.send("AUTH c\n");
            assertEquals("ERR too many failures", c.line());
            assertTrue(c.closed());
        }
    }

    @Test
    void usersBroadcastAndKickAffectTheLiveChat() throws Exception {
        try (ServerFixture fx = new ServerFixture(); Cli admin = new Cli(fx.adminPort()).authenticated();
             TestClient alice = TestClient.connect(fx.chatPort(), "alice", fx.crypto)) {
            assertNotNull(alice.await("alice joined", 2000));

            admin.send("USERS\n");
            assertEquals("OK alice", admin.line());

            admin.send("BROADCAST maintenance at 6pm\n");
            assertEquals("OK broadcast queued", admin.line());
            assertNotNull(alice.await("[ADMIN] maintenance at 6pm", 2000));

            admin.send("KICK alice\n");
            assertEquals("OK kicked alice", admin.line());
            assertTrue(alice.awaitClosedByServer(2000));

            String users = "";
            for (int i = 0; i < 20 && !users.trim().equals("OK"); i++) {   // unregister happens on alice's thread
                Thread.sleep(50);
                admin.send("USERS\n");
                users = admin.line();
            }
            assertEquals("OK", users.trim());
        }
    }

    @Test
    void shutdownCommandIsAcknowledgedThenRunsAllThreeStepsAndClosesAdminPort() throws Exception {
        try (ServerFixture fx = new ServerFixture(); Cli c = new Cli(fx.adminPort()).authenticated()) {
            int port = fx.adminPort();
            c.send("SHUTDOWN\n");
            assertEquals("OK shutting down", c.line());          // reply is flushed BEFORE shutdown starts

            for (int i = 0; i < 40 && !fx.sink.wasShutdown(); i++) Thread.sleep(50);
            assertTrue(fx.sink.wasShutdown());                   // step 3 really ran (the daemon-thread bug)
            assertFalse(fx.orch.isRunning());
            try (Socket s = new Socket(InetAddress.getLoopbackAddress(), port)) {
                fail("admin port should be closed");
            } catch (IOException expected) { /* connection refused */ }
        }
    }
}
