package com.corporatechat.database;

/**
 * Configuration for database connectivity and connection pool tuning.
 * Reads settings from environment variables or system properties with safe defaults.
 */
public final class DatabaseConfig {

    public static final String DEFAULT_MEM_URL = "jdbc:h2:mem:corporatechat;DB_CLOSE_DELAY=-1;MODE=REGULAR";
    public static final String DEFAULT_FILE_URL = "jdbc:h2:./data/corporatechat;DB_CLOSE_DELAY=-1;AUTO_SERVER=TRUE";
    public static final String DEFAULT_USER = "sa";
    public static final String DEFAULT_PASSWORD = "";

    private final String jdbcUrl;
    private final String username;
    private final String password;
    private final int maxPoolSize;
    private final int minIdle;
    private final long connectionTimeoutMs;

    public DatabaseConfig(String jdbcUrl, String username, String password, int maxPoolSize, int minIdle, long connectionTimeoutMs) {
        this.jdbcUrl = jdbcUrl;
        this.username = username;
        this.password = password;
        this.maxPoolSize = maxPoolSize;
        this.minIdle = minIdle;
        this.connectionTimeoutMs = connectionTimeoutMs;
    }

    public static DatabaseConfig inMemory(String dbName) {
        String url = "jdbc:h2:mem:" + (dbName == null || dbName.isBlank() ? "test" : dbName) + ";DB_CLOSE_DELAY=-1;MODE=REGULAR";
        return new DatabaseConfig(url, DEFAULT_USER, DEFAULT_PASSWORD, 10, 2, 5000);
    }

    public static DatabaseConfig defaultFileBased() {
        return new DatabaseConfig(DEFAULT_FILE_URL, DEFAULT_USER, DEFAULT_PASSWORD, 10, 2, 5000);
    }

    public static DatabaseConfig fromEnvironment() {
        String url = getEnvOrProp("DB_URL", "db.url", DEFAULT_FILE_URL);
        String user = getEnvOrProp("DB_USER", "db.user", DEFAULT_USER);
        String pass = getEnvOrProp("DB_PASSWORD", "db.password", DEFAULT_PASSWORD);
        int maxPool = Integer.parseInt(getEnvOrProp("DB_MAX_POOL_SIZE", "db.pool.maxSize", "10"));
        int minIdle = Integer.parseInt(getEnvOrProp("DB_MIN_IDLE", "db.pool.minIdle", "2"));
        long timeout = Long.parseLong(getEnvOrProp("DB_CONN_TIMEOUT_MS", "db.pool.timeoutMs", "5000"));

        return new DatabaseConfig(url, user, pass, maxPool, minIdle, timeout);
    }

    private static String getEnvOrProp(String envKey, String propKey, String defaultValue) {
        String val = System.getenv(envKey);
        if (val != null && !val.isBlank()) {
            return val;
        }
        val = System.getProperty(propKey);
        if (val != null && !val.isBlank()) {
            return val;
        }
        return defaultValue;
    }

    public String getJdbcUrl() {
        return jdbcUrl;
    }

    public String getUsername() {
        return username;
    }

    public String getPassword() {
        return password;
    }

    public int getMaxPoolSize() {
        return maxPoolSize;
    }

    public int getMinIdle() {
        return minIdle;
    }

    public long getConnectionTimeoutMs() {
        return connectionTimeoutMs;
    }
}
