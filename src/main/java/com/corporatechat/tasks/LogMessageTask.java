package com.corporatechat.tasks;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Objects;
import java.util.concurrent.Callable;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.corporatechat.database.DatabaseConnectionPool;
import com.corporatechat.model.MessageDto;
import com.corporatechat.model.MessageDto.MessageType;

/**
 * Background task implementing Callable<Void> to asynchronously log messages into chat_history.
 * Prevents real-time chat threads from blocking on disk/database operations.
 */
public class LogMessageTask implements Callable<Void> {

    private static final Logger logger = LoggerFactory.getLogger(LogMessageTask.class);

    private final DatabaseConnectionPool connectionPool;
    private final MessageDto message;

    public LogMessageTask(DatabaseConnectionPool connectionPool, MessageDto message) {
        this.connectionPool = Objects.requireNonNull(connectionPool, "DatabaseConnectionPool must not be null");
        this.message = Objects.requireNonNull(message, "MessageDto must not be null");
    }

    @Override
    public Void call() throws Exception {
        // We do not persist credentials or session keys in plain chat history
        if (message.getType() == MessageType.LOGIN_REQUEST || message.getType() == MessageType.SESSION_KEY) {
            logger.debug("Skipping persistence for sensitive message type: {}", message.getType());
            return null;
        }

        String sql = "INSERT INTO chat_history (msg_type, sender, recipient, content, msg_timestamp) VALUES (?, ?, ?, ?, ?)";
        try (Connection conn = connectionPool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {

            ps.setString(1, message.getType() != null ? message.getType().name() : MessageType.CHAT_BROADCAST.name());
            ps.setString(2, message.getSender() != null ? message.getSender() : "unknown");
            ps.setString(3, message.getRecipient());
            ps.setString(4, message.getContent() != null ? message.getContent() : "");
            ps.setLong(5, message.getTimestamp() > 0 ? message.getTimestamp() : System.currentTimeMillis());

            ps.executeUpdate();
            logger.debug("Persisted message asynchronously: id sender={} recipient={}", message.getSender(), message.getRecipient());
        } catch (SQLException e) {
            logger.error("Failed to persist message asynchronously", e);
            throw e;
        }
        return null;
    }
}
