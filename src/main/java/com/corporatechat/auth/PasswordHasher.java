package com.corporatechat.auth;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.spec.InvalidKeySpecException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Secure password hashing utility implementing PBKDF2 with unique salts.
 * Follows cryptographic best practices:
 * - PBKDF2WithHmacSHA256
 * - 65,536 iterations
 * - 16-byte cryptographically secure random salt
 * - 256-bit derived key length
 * - MessageDigest.isEqual for constant-time hash comparison
 * - Zeroes out temporary char/byte arrays to minimize memory exposure
 */
public final class PasswordHasher {

    public static final String ALGORITHM = "PBKDF2WithHmacSHA256";
    public static final int DEFAULT_ITERATIONS = 65_536;
    public static final int SALT_BYTES = 16;
    public static final int HASH_BITS = 256;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private PasswordHasher() {
    }

    public static record HashedResult(String saltBase64, String hashBase64) {
    }

    /**
     * Generates a new cryptographically secure random salt.
     */
    public static byte[] generateSalt() {
        byte[] salt = new byte[SALT_BYTES];
        SECURE_RANDOM.nextBytes(salt);
        return salt;
    }

    /**
     * Hashes a password string using a newly generated salt and default iterations.
     */
    public static HashedResult hashPassword(String password) {
        Objects.requireNonNull(password, "Password must not be null");
        char[] chars = password.toCharArray();
        try {
            return hashPassword(chars);
        } finally {
            Arrays.fill(chars, '\0');
        }
    }

    /**
     * Hashes a password char array using a newly generated salt and default iterations.
     */
    public static HashedResult hashPassword(char[] password) {
        byte[] salt = generateSalt();
        byte[] hash = computeHash(password, salt, DEFAULT_ITERATIONS, HASH_BITS);
        return new HashedResult(
                Base64.getEncoder().encodeToString(salt),
                Base64.getEncoder().encodeToString(hash)
        );
    }

    /**
     * Hashes a password with a specific existing salt.
     */
    public static String hashWithSalt(char[] password, byte[] salt) {
        byte[] hash = computeHash(password, salt, DEFAULT_ITERATIONS, HASH_BITS);
        return Base64.getEncoder().encodeToString(hash);
    }

    /**
     * Verifies whether the provided plaintext password matches the expected salt and hash.
     * Uses constant-time comparison to prevent timing side-channel attacks.
     */
    public static boolean verifyPassword(String password, String saltBase64, String expectedHashBase64) {
        if (password == null || saltBase64 == null || expectedHashBase64 == null) {
            return false;
        }
        char[] chars = password.toCharArray();
        try {
            return verifyPassword(chars, saltBase64, expectedHashBase64);
        } finally {
            Arrays.fill(chars, '\0');
        }
    }

    /**
     * Verifies whether the provided char array matches the expected salt and hash.
     */
    public static boolean verifyPassword(char[] password, String saltBase64, String expectedHashBase64) {
        if (password == null || saltBase64 == null || expectedHashBase64 == null) {
            return false;
        }
        try {
            byte[] salt = Base64.getDecoder().decode(saltBase64);
            byte[] expectedHash = Base64.getDecoder().decode(expectedHashBase64);
            byte[] computedHash = computeHash(password, salt, DEFAULT_ITERATIONS, HASH_BITS);

            return MessageDigest.isEqual(expectedHash, computedHash);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static byte[] computeHash(char[] password, byte[] salt, int iterations, int keyLengthBits) {
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, keyLengthBits);
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance(ALGORITHM);
            return factory.generateSecret(spec).getEncoded();
        } catch (NoSuchAlgorithmException | InvalidKeySpecException e) {
            throw new IllegalStateException("Failed to calculate PBKDF2 hash", e);
        } finally {
            spec.clearPassword();
        }
    }
}
