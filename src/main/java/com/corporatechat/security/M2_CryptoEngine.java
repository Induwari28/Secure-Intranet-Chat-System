package com.corporatechat.security;

import com.corporatechat.client.ClientCryptoWrapper;
import com.corporatechat.concurrency.ChatPorts;
import com.corporatechat.nio.M4_FrameCodec;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.InvalidAlgorithmParameterException;
import java.security.InvalidKeyException;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * AES-256-GCM for chat frames. The frame payload is nonce (12 bytes) followed by
 * ciphertext and the GCM authentication tag (16 bytes). The expected sequence
 * number is authenticated as AAD and is maintained by each transport, not sent
 * in the payload. A new random nonce is generated for every encryption.
 */
public final class M2_CryptoEngine implements ChatPorts.Crypto, ClientCryptoWrapper {
    private static final int KEY_BITS = 256;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int TAG_BYTES = TAG_BITS / Byte.SIZE;
    private static final int OVERHEAD = NONCE_BYTES + TAG_BYTES;

    private final SecureRandom random = new SecureRandom();

    @Override
    public SecretKey generateSessionKey() {
        try {
            KeyGenerator generator = KeyGenerator.getInstance("AES");
            generator.init(KEY_BITS, random);
            return generator.generateKey();
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("AES-256 is unavailable", exception);
        }
    }

    @Override
    public byte[] encrypt(byte[] plaintext, SecretKey key, long seqNum) throws GeneralSecurityException {
        validateKey(key);
        validateSequence(seqNum);
        if (plaintext == null) {
            throw new IllegalArgumentException("Plaintext must not be null");
        }
        if (plaintext.length > M4_FrameCodec.MAX_FRAME_SIZE - OVERHEAD) {
            throw new IllegalArgumentException("Encrypted message exceeds the maximum frame size");
        }

        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
        cipher.updateAAD(sequenceBytes(seqNum));
        byte[] encrypted = cipher.doFinal(plaintext);
        return ByteBuffer.allocate(NONCE_BYTES + encrypted.length).put(nonce).put(encrypted).array();
    }

    @Override
    public byte[] decrypt(byte[] ciphertext, SecretKey key, long expectedSeqNum)
            throws GeneralSecurityException {
        validateKey(key);
        validateSequence(expectedSeqNum);
        if (ciphertext == null || ciphertext.length < OVERHEAD
                || ciphertext.length > M4_FrameCodec.MAX_FRAME_SIZE) {
            throw new GeneralSecurityException("Invalid encrypted frame length");
        }

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key,
                new GCMParameterSpec(TAG_BITS, ciphertext, 0, NONCE_BYTES));
        cipher.updateAAD(sequenceBytes(expectedSeqNum));
        return cipher.doFinal(ciphertext, NONCE_BYTES, ciphertext.length - NONCE_BYTES);
    }

    private static byte[] sequenceBytes(long sequence) {
        return ByteBuffer.allocate(Long.BYTES).putLong(sequence).array();
    }

    private static void validateSequence(long sequence) throws InvalidAlgorithmParameterException {
        if (sequence < 0) {
            throw new InvalidAlgorithmParameterException("Sequence number must not be negative");
        }
    }

    private static void validateKey(SecretKey key) throws InvalidKeyException {
        if (key == null || !"AES".equalsIgnoreCase(key.getAlgorithm())
                || key.getEncoded() == null || key.getEncoded().length != KEY_BITS / Byte.SIZE) {
            throw new InvalidKeyException("A 256-bit AES key is required");
        }
    }
}
