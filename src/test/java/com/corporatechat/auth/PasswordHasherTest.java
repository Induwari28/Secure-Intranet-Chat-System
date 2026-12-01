package com.corporatechat.auth;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PasswordHasherTest {

    @Test
    void hashPasswordGeneratesUniqueSaltAndValidHash() {
        String password = "SecretPassword123!";
        PasswordHasher.HashedResult result1 = PasswordHasher.hashPassword(password);
        PasswordHasher.HashedResult result2 = PasswordHasher.hashPassword(password);

        assertNotNull(result1.saltBase64());
        assertNotNull(result1.hashBase64());
        assertNotNull(result2.saltBase64());
        assertNotNull(result2.hashBase64());

        // Unique salts must produce distinct hashes for the same password
        assertNotEquals(result1.saltBase64(), result2.saltBase64());
        assertNotEquals(result1.hashBase64(), result2.hashBase64());
    }

    @Test
    void verifyPasswordSucceedsWithCorrectPassword() {
        String password = "EnterpriseCorporateChatPassword@2026";
        PasswordHasher.HashedResult result = PasswordHasher.hashPassword(password);

        boolean verified = PasswordHasher.verifyPassword(password, result.saltBase64(), result.hashBase64());
        assertTrue(verified, "Password verification should succeed with correct credentials");
    }

    @Test
    void verifyPasswordFailsWithIncorrectPassword() {
        String password = "CorrectPassword123";
        PasswordHasher.HashedResult result = PasswordHasher.hashPassword(password);

        boolean verified = PasswordHasher.verifyPassword("WrongPassword456", result.saltBase64(), result.hashBase64());
        assertFalse(verified, "Password verification should fail with incorrect credentials");
    }

    @Test
    void verifyPasswordFailsWithNullOrEmptyInputs() {
        PasswordHasher.HashedResult result = PasswordHasher.hashPassword("SomePass");

        assertFalse(PasswordHasher.verifyPassword((String) null, result.saltBase64(), result.hashBase64()));
        assertFalse(PasswordHasher.verifyPassword((char[]) null, result.saltBase64(), result.hashBase64()));
        assertFalse(PasswordHasher.verifyPassword("SomePass", null, result.hashBase64()));
        assertFalse(PasswordHasher.verifyPassword("SomePass", result.saltBase64(), null));
    }

    @Test
    void charArrayOverloadWorksAndMaintainsIntegrity() {
        char[] password = "CharArraySecretPass".toCharArray();
        PasswordHasher.HashedResult result = PasswordHasher.hashPassword(password);

        assertTrue(PasswordHasher.verifyPassword(password, result.saltBase64(), result.hashBase64()));
    }
}
