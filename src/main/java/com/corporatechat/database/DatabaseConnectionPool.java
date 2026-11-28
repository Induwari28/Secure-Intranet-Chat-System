package com.corporatechat.database;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

/**
 * Manages the HikariCP connection pool and handles automated database schema setup.
 */
public class DatabaseConnectionPool implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(DatabaseConnectionPool.class);

    private final HikariDataSource dataSource;

    public DatabaseConnectionPool(DatabaseConfig config) {
        Objects.requireNonNull(config, "DatabaseConfig must not be null");

        HikariConfig hikariConfig = new HikariConfig();
        hikariConfig.setJdbcUrl(config.getJdbcUrl());
        hikariConfig.setUsername(config.getUsername());
        hikariConfig.setPassword(config.getPassword());
        hikariConfig.setMaximumPoolSize(config.getMaxPoolSize());
        hikariConfig.setMinimumIdle(config.getMinIdle());
        hikariConfig.setConnectionTimeout(config.getConnectionTimeoutMs());
        hikariConfig.setPoolName("ChatDB-Pool");

        this.dataSource = new HikariDataSource(hikariConfig);
        initializeSchema();
    }

    public Connection getConnection() throws SQLException {
        return dataSource.getConnection();
    }

    /**
     * Initializes the relational database schema:
     * - users: credentials, salts, rate-limiting counters, and lockout state
     * - chat_history: persistent searchable log of corporate messages
     * - audit_logs: security events (logins, lockouts, errors)
     */
    private void initializeSchema() {
        logger.info("Initializing relational database schema...");
        try (Connection conn = getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS users (
                    username VARCHAR(64) PRIMARY KEY,
                    password_hash VARCHAR(256) NOT NULL,
                    salt VARCHAR(128) NOT NULL,
                    role VARCHAR(32) NOT NULL DEFAULT 'USER',
                    failed_attempts INT NOT NULL DEFAULT 0,
                    lockout_until TIMESTAMP NULL,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                );
            """);

            stmt.execute("""
                CREATE TABLE IF NOT EXISTS chat_history (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    msg_type VARCHAR(32) NOT NULL,
                    sender VARCHAR(64) NOT NULL,
                    recipient VARCHAR(64),
                    content CLOB NOT NULL,
                    msg_timestamp BIGINT NOT NULL
                );
            """);

            stmt.execute("CREATE INDEX IF NOT EXISTS idx_chat_history_ts ON chat_history(msg_timestamp);");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_chat_history_sender ON chat_history(sender);");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_chat_history_recipient ON chat_history(recipient);");

            stmt.execute("""
                CREATE TABLE IF NOT EXISTS audit_logs (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    event_type VARCHAR(64) NOT NULL,
                    username VARCHAR(64),
                    details VARCHAR(255),
                    event_timestamp BIGINT NOT NULL
                );
            """);

            logger.info("Database schema initialized successfully.");
        } catch (SQLException e) {
            logger.error("Failed to initialize database schema", e);
            throw new RuntimeException("Could not initialize database schema", e);
        }
    }

    @Override
    public void close() {
        if (dataSource != null && !dataSource.isClosed()) {
            logger.info("Closing HikariCP connection pool...");
            dataSource.close();
            logger.info("HikariCP connection pool closed.");
        }
    }
}
