package com.corporatechat.auth;

import java.time.Instant;

/**
 * Thrown when an account is temporarily locked due to exceeding rate-limited login attempts.
 */
public class AccountLockedException extends AuthenticationException {

    private static final long serialVersionUID = 1L;

    private final Instant lockoutUntil;

    public AccountLockedException(String message, Instant lockoutUntil) {
        super(message);
        this.lockoutUntil = lockoutUntil;
    }

    public Instant getLockoutUntil() {
        return lockoutUntil;
    }
}
