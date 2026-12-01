package com.corporatechat.database;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.corporatechat.auth.AccountLockedException;
import com.corporatechat.auth.AuthenticationException;
import com.corporatechat.model.MessageDto;
import com.corporatechat.model.MessageDto.MessageType;
import com.corporatechat.model.UserSession;

class DatabaseManagerTest {

    private DatabaseManager dbManager;

    @BeforeEach
    void setUp() {
        String dbName = "test_" + UUID.randomUUID().toString().replace("-", "");
        DatabaseConfig config = DatabaseConfig.inMemory(dbName);
        dbManager = new DatabaseManager(config, Duration.ofMinutes(5));
    }

    @AfterEach
    void tearDown() {
        if (dbManager != null) {
            dbManager.shutdown();
        }
    }

    @Test
    void registerAndAuthenticateUserSuccess() throws Exception {
        dbManager.registerUser("alice", "SecurePass123!", "ADMIN");
        assertTrue(dbManager.userExists("alice"));

        UserSession session = dbManager.authenticate("alice", "SecurePass123!");
        assertNotNull(session);
        assertEquals("alice", session.getUsername());
        assertEquals("ADMIN", session.getRole());
        assertNotNull(session.getSessionToken());
    }

    @Test
    void authenticateThrowsForUnknownUser() {
        AuthenticationException ex = assertThrows(AuthenticationException.class, () ->
                dbManager.authenticate("unknown_user", "AnyPassword")
        );
        assertTrue(ex.getMessage().contains("Invalid username or password"));
    }

    @Test
    void authenticateThrowsForWrongPasswordAndTracksRemainingAttempts() throws Exception {
        dbManager.registerUser("bob", "Password456", "USER");

        AuthenticationException ex = assertThrows(AuthenticationException.class, () ->
                dbManager.authenticate("bob", "WrongPassword")
        );
        assertTrue(ex.getMessage().contains("Remaining attempts: 4"));
    }

    @Test
    void rateLimiterLocksAccountAfterFiveFailedAttempts() throws Exception {
        dbManager.registerUser("charlie", "CharliePassword1", "USER");

        // 4 failed attempts
        for (int i = 1; i <= 4; i++) {
            final int attempt = i;
            AuthenticationException ex = assertThrows(AuthenticationException.class, () ->
                    dbManager.authenticate("charlie", "IncorrectPass" + attempt)
            );
            assertTrue(ex.getMessage().contains("Remaining attempts: " + (5 - attempt)));
        }

        // 5th failed attempt triggers AccountLockedException
        AccountLockedException lockEx = assertThrows(AccountLockedException.class, () ->
                dbManager.authenticate("charlie", "IncorrectPass5")
        );
        assertTrue(lockEx.getMessage().contains("locked due to 5 consecutive failed attempts"));
        assertNotNull(lockEx.getLockoutUntil());

        // Subsequent attempt while locked also fails immediately with AccountLockedException
        AccountLockedException subsequentEx = assertThrows(AccountLockedException.class, () ->
                dbManager.authenticate("charlie", "CharliePassword1")
        );
        assertTrue(subsequentEx.getMessage().contains("temporarily locked"));
    }

    @Test
    void successfulLoginResetsFailedAttemptCounter() throws Exception {
        dbManager.registerUser("dave", "CorrectPassword123", "USER");

        // 3 failed attempts
        for (int i = 0; i < 3; i++) {
            assertThrows(AuthenticationException.class, () ->
                    dbManager.authenticate("dave", "WrongPass")
            );
        }

        // Successful authentication resets counter
        UserSession session = dbManager.authenticate("dave", "CorrectPassword123");
        assertNotNull(session);

        // Can fail again without immediate lockout
        AuthenticationException ex = assertThrows(AuthenticationException.class, () ->
                dbManager.authenticate("dave", "WrongPassAgain")
        );
        assertTrue(ex.getMessage().contains("Remaining attempts: 4"));
    }

    @Test
    void logMessageAsyncPersistsMessageAndSearchHistoryFindsIt() throws Exception {
        MessageDto msg1 = new MessageDto(MessageType.CHAT_BROADCAST, "alice", "ALL", "Hello intranet team!");
        MessageDto msg2 = new MessageDto(MessageType.CHAT_DIRECT, "bob", "alice", "Confidential meeting notes about Q3.");

        Future<Void> f1 = dbManager.logMessageAsync(msg1);
        Future<Void> f2 = dbManager.logMessageAsync(msg2);

        f1.get(5, TimeUnit.SECONDS);
        f2.get(5, TimeUnit.SECONDS);

        // Search by keyword
        Future<List<MessageDto>> searchFuture = dbManager.searchHistory("Confidential");
        List<MessageDto> results = searchFuture.get(5, TimeUnit.SECONDS);

        assertEquals(1, results.size());
        assertEquals("bob", results.get(0).getSender());
        assertEquals("alice", results.get(0).getRecipient());
        assertEquals("Confidential meeting notes about Q3.", results.get(0).getContent());

        // Search all
        List<MessageDto> allResults = dbManager.searchHistory("").get(5, TimeUnit.SECONDS);
        assertEquals(2, allResults.size());
    }

    @Test
    void sensitiveMessagesAreNotLoggedToPlainChatHistory() throws Exception {
        MessageDto loginReq = new MessageDto(MessageType.LOGIN_REQUEST, "alice", null, "password=secret");
        MessageDto sessionKey = new MessageDto(MessageType.SESSION_KEY, "server", "alice", "base64aeskey");

        dbManager.logMessageAsync(loginReq).get(5, TimeUnit.SECONDS);
        dbManager.logMessageAsync(sessionKey).get(5, TimeUnit.SECONDS);

        List<MessageDto> results = dbManager.searchHistory("secret").get(5, TimeUnit.SECONDS);
        assertTrue(results.isEmpty(), "Sensitive messages should not be persisted in plain chat history");
    }
}
