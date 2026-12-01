package com.corporatechat.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.corporatechat.auth.AccountLockedException;
import com.corporatechat.auth.AuthenticationException;
import com.corporatechat.auth.PasswordHasher;
import com.corporatechat.model.MessageDto;
import com.corporatechat.model.UserSession;
import com.corporatechat.tasks.LogMessageTask;
import com.corporatechat.tasks.SearchHistoryTask;

/**
 * Implementation of M5_DatabaseManager handling:
 * - PBKDF2 user authentication and lockout enforcement
 * - Relational persistence via HikariCP
 * - Non-blocking asynchronous message logging and history search tasks
 * - Coordinated graceful shutdown
 */
public class DatabaseManager implements M5_DatabaseManager {

    private static final Logger logger = LoggerFactory.getLogger(DatabaseManager.class);

    public static final int MAX_FAILED_ATTEMPTS = 5;
    public static final Duration DEFAULT_LOCKOUT_DURATION = Duration.ofMinutes(5);

    private final DatabaseConnectionPool connectionPool;
    private final ExecutorService backgroundExecutor;
    private final Duration lockoutDuration;
    private final AtomicBoolean shutdownCalled = new AtomicBoolean(false);

    public DatabaseManager() {
        this(DatabaseConfig.fromEnvironment(), DEFAULT_LOCKOUT_DURATION);
    }

    public DatabaseManager(DatabaseConfig config) {
        this(config, DEFAULT_LOCKOUT_DURATION);
    }

    public DatabaseManager(DatabaseConfig config, Duration lockoutDuration) {
        this.connectionPool = new DatabaseConnectionPool(config);
        this.lockoutDuration = lockoutDuration != null ? lockoutDuration : DEFAULT_LOCKOUT_DURATION;
        this.backgroundExecutor = Executors.newFixedThreadPool(4, task -> {
            Thread thread = new Thread(task, "m5-db-worker");
            thread.setDaemon(true);
            return thread;
        });
        logger.info("DatabaseManager initialized with pool and background workers.");
    }

    // visible for tests
    public DatabaseManager(DatabaseConnectionPool pool, ExecutorService executor, Duration lockoutDuration) {
        this.connectionPool = pool;
        this.backgroundExecutor = executor;
        this.lockoutDuration = lockoutDuration;
    }

    public DatabaseConnectionPool getConnectionPool() {
        return connectionPool;
    }

    @Override
    public UserSession authenticate(String username, String password) throws AuthenticationException {
        if (username == null || username.isBlank() || password == null) {
            throw new AuthenticationException("Username and password must not be empty.");
        }

        String sql = "SELECT password_hash, salt, role, failed_attempts, lockout_until FROM users WHERE username = ?";
        try (Connection conn = connectionPool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {

            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    recordAuditLog("LOGIN_FAILURE", username, "User not found");
                    // To prevent user enumeration timing attacks, compute a dummy hash
                    PasswordHasher.verifyPassword(password, "dGVzdHNhbHQ=", "dGVzdGhhc2g=");
                    throw new AuthenticationException("Invalid username or password.");
                }

                String passwordHash = rs.getString("password_hash");
                String salt = rs.getString("salt");
                String role = rs.getString("role");
                int failedAttempts = rs.getInt("failed_attempts");
                Timestamp lockoutUntilTs = rs.getTimestamp("lockout_until");
                Instant now = Instant.now();

                // Check active lockout
                if (lockoutUntilTs != null) {
                    Instant lockoutUntil = lockoutUntilTs.toInstant();
                    if (now.isBefore(lockoutUntil)) {
                        recordAuditLog("LOCKOUT_ATTEMPT", username, "Attempt during lockout period");
                        throw new AccountLockedException(
                                "Account is temporarily locked due to too many failed attempts. Try again later.",
                                lockoutUntil
                        );
                    } else {
                        // Lockout period has elapsed; reset counters
                        resetFailedAttempts(conn, username);
                        failedAttempts = 0;
                    }
                }

                // Verify password using PBKDF2 with salt (constant time)
                boolean passwordMatches = PasswordHasher.verifyPassword(password, salt, passwordHash);

                if (passwordMatches) {
                    // Reset failed attempts on success
                    resetFailedAttempts(conn, username);
                    recordAuditLog("LOGIN_SUCCESS", username, "Successful authentication");
                    logger.info("User '{}' authenticated successfully with role '{}'.", username, role);
                    return new UserSession(username, role);
                } else {
                    int newFailedCount = failedAttempts + 1;
                    if (newFailedCount >= MAX_FAILED_ATTEMPTS) {
                        Instant lockoutEnd = now.plus(lockoutDuration);
                        setAccountLockout(conn, username, newFailedCount, lockoutEnd);
                        recordAuditLog("ACCOUNT_LOCKED", username, "Reached max failed attempts: " + newFailedCount);
                        logger.warn("User '{}' account locked until {}.", username, lockoutEnd);
                        throw new AccountLockedException(
                                "Account has been locked due to " + MAX_FAILED_ATTEMPTS + " consecutive failed attempts.",
                                lockoutEnd
                        );
                    } else {
                        incrementFailedAttempts(conn, username, newFailedCount);
                        recordAuditLog("LOGIN_FAILURE", username, "Invalid password attempt " + newFailedCount + "/" + MAX_FAILED_ATTEMPTS);
                        int remaining = MAX_FAILED_ATTEMPTS - newFailedCount;
                        throw new AuthenticationException("Invalid username or password. Remaining attempts: " + remaining);
                    }
                }
            }
        } catch (SQLException e) {
            logger.error("Database error during authentication for user '{}'", username, e);
            throw new AuthenticationException("Internal authentication service error: " + e.getMessage(), e);
        }
    }

    /**
     * Registers a new user with a unique salt and PBKDF2 hash.
     */
    public void registerUser(String username, String password, String role) throws SQLException, IllegalArgumentException {
        Objects.requireNonNull(username, "Username must not be null");
        Objects.requireNonNull(password, "Password must not be null");
        if (username.isBlank() || password.isBlank()) {
            throw new IllegalArgumentException("Username and password must not be blank.");
        }

        PasswordHasher.HashedResult result = PasswordHasher.hashPassword(password);

        String sql = "INSERT INTO users (username, password_hash, salt, role) VALUES (?, ?, ?, ?)";
        try (Connection conn = connectionPool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            ps.setString(2, result.hashBase64());
            ps.setString(3, result.saltBase64());
            ps.setString(4, (role == null || role.isBlank()) ? "USER" : role);
            ps.executeUpdate();
            recordAuditLog("USER_REGISTERED", username, "New user registered");
            logger.info("User '{}' registered successfully.", username);
        }
    }

    public boolean userExists(String username) throws SQLException {
        String sql = "SELECT 1 FROM users WHERE username = ?";
        try (Connection conn = connectionPool.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    @Override
    public Future<Void> logMessageAsync(MessageDto msg) {
        Objects.requireNonNull(msg, "MessageDto must not be null");
        return backgroundExecutor.submit(new LogMessageTask(connectionPool, msg));
    }

    @Override
    public Future<List<MessageDto>> searchHistory(String query) {
        return backgroundExecutor.submit(new SearchHistoryTask(connectionPool, query));
    }

    public void recordAuditLog(String eventType, String username, String details) {
        try (Connection conn = connectionPool.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "INSERT INTO audit_logs (event_type, username, details, event_timestamp) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, eventType);
            ps.setString(2, username);
            ps.setString(3, details);
            ps.setLong(4, System.currentTimeMillis());
            ps.executeUpdate();
        } catch (SQLException e) {
            logger.warn("Could not record audit log: event={}, user={}, details={}", eventType, username, details, e);
        }
    }

    private void resetFailedAttempts(Connection conn, String username) throws SQLException {
        String sql = "UPDATE users SET failed_attempts = 0, lockout_until = NULL WHERE username = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            ps.executeUpdate();
        }
    }

    private void incrementFailedAttempts(Connection conn, String username, int count) throws SQLException {
        String sql = "UPDATE users SET failed_attempts = ? WHERE username = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, count);
            ps.setString(2, username);
            ps.executeUpdate();
        }
    }

    private void setAccountLockout(Connection conn, String username, int count, Instant lockoutUntil) throws SQLException {
        String sql = "UPDATE users SET failed_attempts = ?, lockout_until = ? WHERE username = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, count);
            ps.setTimestamp(2, Timestamp.from(lockoutUntil));
            ps.setString(3, username);
            ps.executeUpdate();
        }
    }

    @Override
    public void shutdown() {
        if (!shutdownCalled.compareAndSet(false, true)) {
            return;
        }
        logger.info("Executing 3-step graceful shutdown for DatabaseManager...");
        backgroundExecutor.shutdown();
        try {
            if (!backgroundExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                logger.warn("Background executor did not terminate in 5 seconds; forcing shutdown...");
                backgroundExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            backgroundExecutor.shutdownNow();
        } finally {
            connectionPool.close();
            logger.info("DatabaseManager shutdown complete.");
        }
    }
}
