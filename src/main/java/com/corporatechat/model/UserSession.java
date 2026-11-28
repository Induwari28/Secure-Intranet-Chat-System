package com.corporatechat.model;

import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

/**
 * Represents an authenticated user's session.
 * Created upon successful authentication by Member 5.
 */
public class UserSession implements Serializable {

    private static final long serialVersionUID = 1L;

    private final String username;
    private final String sessionToken;
    private final String role;
    private final long loginTimestamp;

    public UserSession(String username, String role) {
        this(username, UUID.randomUUID().toString(), role, System.currentTimeMillis());
    }

    public UserSession(String username, String sessionToken, String role, long loginTimestamp) {
        this.username = Objects.requireNonNull(username, "Username must not be null");
        this.sessionToken = Objects.requireNonNull(sessionToken, "Session token must not be null");
        this.role = role == null ? "USER" : role;
        this.loginTimestamp = loginTimestamp;
    }

    public String getUsername() {
        return username;
    }

    public String getSessionToken() {
        return sessionToken;
    }

    public String getRole() {
        return role;
    }

    public long getLoginTimestamp() {
        return loginTimestamp;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        UserSession that = (UserSession) o;
        return loginTimestamp == that.loginTimestamp &&
                Objects.equals(username, that.username) &&
                Objects.equals(sessionToken, that.sessionToken) &&
                Objects.equals(role, that.role);
    }

    @Override
    public int hashCode() {
        return Objects.hash(username, sessionToken, role, loginTimestamp);
    }

    @Override
    public String toString() {
        return "UserSession{" +
                "username='" + username + '\'' +
                ", sessionToken='" + sessionToken + '\'' +
                ", role='" + role + '\'' +
                ", loginTimestamp=" + loginTimestamp +
                '}';
    }
}
