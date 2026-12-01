package com.corporatechat.concurrency;

import com.corporatechat.client.ClientCryptoWrapper;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;

/**
 * Test double that mimics what GCM+AAD gives us: every frame carries its sequence number and decrypt()
 * rejects anything but the expected one. If M3 ever sends frames out of order, tests fail loudly.
 * Implements both the server-side port and M4's client-side wrapper.
 */
public final class SeqCrypto implements ChatPorts.Crypto, ClientCryptoWrapper {
    private static final SecureRandom RNG = new SecureRandom();

    @Override public SecretKey generateSessionKey() {
        byte[] k = new byte[32]; RNG.nextBytes(k);
        return new SecretKeySpec(k, "AES");
    }

    @Override public byte[] encrypt(byte[] plain, SecretKey key, long seq) {
        return ByteBuffer.allocate(8 + plain.length).putLong(seq).put(plain).array();
    }

    @Override public byte[] decrypt(byte[] cipher, SecretKey key, long expectedSeq) throws GeneralSecurityException {
        if (cipher.length < 8) throw new GeneralSecurityException("frame too short");
        ByteBuffer b = ByteBuffer.wrap(cipher);
        long seq = b.getLong();
        if (seq != expectedSeq) throw new GeneralSecurityException("sequence mismatch: expected " + expectedSeq + " got " + seq);
        byte[] plain = new byte[b.remaining()];
        b.get(plain);
        return plain;
    }
}
