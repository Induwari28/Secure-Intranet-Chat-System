package com.corporatechat.database;

import java.util.List;
import java.util.concurrent.Future;

import com.corporatechat.auth.AuthenticationException;
import com.corporatechat.model.MessageDto;
import com.corporatechat.model.UserSession;

/**
 * Clean Integration Contract for Member 5:
 * User Authentication, Database Persistence & Asynchronous Tasks.
 */
public interface M5_DatabaseManager extends AutoCloseable {

    /**
     * Authenticates a user against PBKDF2 hashes in the database.
     * Enforces rate limiting (e.g., 5 failed attempts trigger a temporary lockout).
     *
     * @param username user identifier
     * @param password plaintext credentials (never logged)
     * @return UserSession upon successful verification
     * @throws AuthenticationException if credentials are invalid or account is locked
     */
    UserSession authenticate(String username, String password) throws AuthenticationException;

    /**
     * Asynchronously logs a chat message into the database without blocking real-time chat.
     *
     * @param msg the message DTO to persist
     * @return Future tracking completion
     */
    Future<Void> logMessageAsync(MessageDto msg);

    /**
     * Asynchronously searches historical messages based on the given query.
     *
     * @param query search keyword (matches content, sender, or recipient)
     * @return Future containing matched messages
     */
    Future<List<MessageDto>> searchHistory(String query);

    /**
     * Coordinates the 3-step graceful shutdown:
     * Flushes all pending asynchronous log writes and closes the connection pool.
     */
    void shutdown();

    @Override
    default void close() {
        shutdown();
    }
}
