package com.corporatechat.concurrency.adapters;

import com.corporatechat.auth.AccountLockedException;
import com.corporatechat.auth.AuthenticationException;
import com.corporatechat.concurrency.ChatPorts;
import com.corporatechat.database.M5_DatabaseManager;
import com.corporatechat.model.MessageDto;
import com.corporatechat.model.UserSession;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;

/**
 * Connects M3 to Member 5's database layer: login (PBKDF2 + lockout), async message logging,
 * history search, and the flush-on-shutdown that is step 3 of the graceful shutdown.
 */
public final class M5Adapter implements ChatPorts.Auth, ChatPorts.MessageSink {
    private static final long FLUSH_TIMEOUT_SECONDS = 10;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());

    private final M5_DatabaseManager db;
    private final Set<Future<Void>> pendingWrites = ConcurrentHashMap.newKeySet();

    public M5Adapter(M5_DatabaseManager db) { this.db = db; }

    /**
     * @return the authenticated username; null when rejected (same generic text for unknown user and wrong password).
     * @throws ChatPorts.LoginRejectedException when M5 reports a lockout, so the login screen can say so.
     */
    @Override public String authenticate(String user, String pass) {
        try {
            UserSession session = db.authenticate(user, pass);
            return session == null ? null : session.getUsername();
        } catch (AccountLockedException e) {
            throw new ChatPorts.LoginRejectedException("account locked until " + TIME.format(e.getLockoutUntil()));
        } catch (AuthenticationException e) {
            return null;            // details (including M5 internal errors) are never sent to the client
        }
    }

    @Override public void logAsync(MessageDto m) {
        try {
            pendingWrites.add(db.logMessageAsync(m));
            pendingWrites.removeIf(Future::isDone);          // keep the set small
        } catch (RejectedExecutionException e) {
            // M5's pool is already closed (shutdown in progress): nothing more can be logged
        }
    }

    @Override public Future<List<MessageDto>> searchHistory(String query) {
        return db.searchHistory(query);
    }

    /** Waits for in-flight log writes first, so the flush guarantee does not depend on M5's own shutdown details. */
    @Override public void shutdown() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(FLUSH_TIMEOUT_SECONDS);
        for (Future<Void> f : pendingWrites) {
            try { f.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS); }
            catch (ExecutionException | TimeoutException e) { /* a failed or slow write must not block shutdown */ }
        }
        db.shutdown();                                       // flushes M5's executor and closes the Hikari pool
    }
}
