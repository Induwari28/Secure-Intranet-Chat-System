package com.corporatechat.tasks;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.corporatechat.database.DatabaseConnectionPool;
import com.corporatechat.model.MessageDto;
import com.corporatechat.model.MessageDto.MessageType;

/**
 * Background task implementing Callable<List<MessageDto>> to asynchronously query chat history.
 * Performs flexible search matching against message content, sender, or recipient.
 */
public class SearchHistoryTask implements Callable<List<MessageDto>> {

    private static final Logger logger = LoggerFactory.getLogger(SearchHistoryTask.class);

    private final DatabaseConnectionPool connectionPool;
    private final String query;

    public SearchHistoryTask(DatabaseConnectionPool connectionPool, String query) {
        this.connectionPool = Objects.requireNonNull(connectionPool, "DatabaseConnectionPool must not be null");
        this.query = query != null ? query.trim() : "";
    }

    @Override
    public List<MessageDto> call() throws Exception {
        List<MessageDto> results = new ArrayList<>();
        String sql;
        boolean hasQuery = !query.isEmpty();

        if (hasQuery) {
            sql = "SELECT msg_type, sender, recipient, content, msg_timestamp FROM chat_history " +
                  "WHERE content LIKE ? OR sender LIKE ? OR recipient LIKE ? " +
                  "ORDER BY msg_timestamp ASC";
        } else {
            sql = "SELECT msg_type, sender, recipient, content, msg_timestamp FROM chat_history " +
                  "ORDER BY msg_timestamp ASC";
        }

        try (Connection conn = connectionPool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {

            if (hasQuery) {
                String searchPattern = "%" + query + "%";
                ps.setString(1, searchPattern);
                ps.setString(2, searchPattern);
                ps.setString(3, searchPattern);
            }

            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String typeStr = rs.getString("msg_type");
                    MessageType type;
                    try {
                        type = MessageType.valueOf(typeStr);
                    } catch (Exception e) {
                        type = MessageType.CHAT_BROADCAST;
                    }
                    String sender = rs.getString("sender");
                    String recipient = rs.getString("recipient");
                    String content = rs.getString("content");
                    long timestamp = rs.getLong("msg_timestamp");

                    MessageDto dto = new MessageDto(type, sender, recipient, content, timestamp);
                    results.add(dto);
                }
            }
            logger.debug("Search query '{}' returned {} results", query, results.size());
        } catch (SQLException e) {
            logger.error("Failed to execute search history query", e);
            throw e;
        }

        return results;
    }
}
