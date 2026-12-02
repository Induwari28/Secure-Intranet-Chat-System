package com.corporatechat.concurrency;

import com.corporatechat.auth.AccountLockedException;
import com.corporatechat.auth.AuthenticationException;
import com.corporatechat.concurrency.adapters.M5Adapter;
import com.corporatechat.database.M5_DatabaseManager;
import com.corporatechat.model.MessageDto;
import com.corporatechat.model.MessageDto.MessageType;
import com.corporatechat.model.UserSession;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

/** Checks the M3-M5 seam against M5's real interface, with a fake database behind it. */
class M5AdapterTest {

    /** Fake M5: password "good" works, "locked" users are locked out, anything else fails; writes take 400 ms. */
    private static final class FakeDb implements M5_DatabaseManager {
        volatile boolean writeFinished, closedAfterWrite;

        @Override public UserSession authenticate(String u, String p) throws AuthenticationException {
            if (u.equals("locked")) throw new AccountLockedException("locked", Instant.now().plusSeconds(300));
            if (!p.equals("good")) throw new AuthenticationException("Invalid username or password.");
            return new UserSession(u, "USER");
        }
        @Override public Future<Void> logMessageAsync(MessageDto m) {
            return CompletableFuture.runAsync(() -> {
                try { Thread.sleep(400); } catch (InterruptedException ignored) {}
                writeFinished = true;
            });
        }
        @Override public Future<List<MessageDto>> searchHistory(String q) {
            return CompletableFuture.completedFuture(List.of(new MessageDto(MessageType.CHAT_BROADCAST, "alice", null, q)));
        }
        @Override public void shutdown() { closedAfterWrite = writeFinished; }
    }

    @Test
    void successfulLoginReturnsTheCanonicalUsername() {
        assertEquals("alice", new M5Adapter(new FakeDb()).authenticate("alice", "good"));
    }

    @Test
    void wrongPasswordIsRejectedWithoutDetails() {
        assertNull(new M5Adapter(new FakeDb()).authenticate("alice", "bad"));
    }

    @Test
    void lockoutBecomesALoginRejectedWithAUsableMessage() {
        try {
            new M5Adapter(new FakeDb()).authenticate("locked", "good");
            fail("expected LoginRejectedException");
        } catch (ChatPorts.LoginRejectedException e) {
            assertTrue(e.getMessage().startsWith("account locked until "));
        }
    }

    @Test
    void historySearchIsDelegated() throws Exception {
        List<MessageDto> rows = new M5Adapter(new FakeDb()).searchHistory("hello").get();
        assertEquals(1, rows.size());
        assertEquals("hello", rows.get(0).getContent());
    }

    @Test
    void shutdownWaitsForInFlightLogWritesBeforeClosingTheDatabase() throws Exception {
        FakeDb db = new FakeDb();
        M5Adapter adapter = new M5Adapter(db);
        adapter.logAsync(new MessageDto(MessageType.CHAT_BROADCAST, "alice", null, "x"));
        assertFalse(db.writeFinished);
        adapter.shutdown();
        assertTrue(db.closedAfterWrite);        // the pool was closed only after the slow write finished
    }
}
