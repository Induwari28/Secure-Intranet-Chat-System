package com.corporatechat.security;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;

import com.corporatechat.client.ClientCryptoWrapper;
import com.corporatechat.client.ClientMessageTransport;
import com.corporatechat.concurrency.ChatPorts;
import com.corporatechat.model.MessageDto;
import com.corporatechat.model.MessageDto.MessageType;
import com.corporatechat.nio.M4_FrameCodec;

class M2_CryptoEngineTest {
    private final M2_CryptoEngine engine = new M2_CryptoEngine();

    @Test
    void clientAndServerCanExchangeEncryptedMessages() throws Exception {
        ClientCryptoWrapper client = new M2_CryptoEngine();
        ChatPorts.Crypto server = engine;
        SecretKey key = server.generateSessionKey();
        assertEquals(32, key.getEncoded().length);

        byte[] request = "hello server".getBytes(StandardCharsets.UTF_8);
        byte[] response = "hello client".getBytes(StandardCharsets.UTF_8);
        byte[] encryptedRequest = client.encrypt(request, key, 0);
        assertFalse(Arrays.equals(request, encryptedRequest));
        assertEquals(request.length + 28, encryptedRequest.length);
        assertArrayEquals(request, server.decrypt(encryptedRequest, key, 0));
        assertArrayEquals(response, client.decrypt(server.encrypt(response, key, 0), key, 0));
        assertArrayEquals(new byte[0], client.decrypt(server.encrypt(new byte[0], key, 1), key, 1));
    }

    @Test
    void repeatedEncryptionUsesDistinctNonces() throws Exception {
        SecretKey key = engine.generateSessionKey();
        byte[] first = engine.encrypt(new byte[] {1, 2, 3}, key, 4);
        byte[] second = engine.encrypt(new byte[] {1, 2, 3}, key, 4);
        assertFalse(Arrays.equals(first, second));
        assertArrayEquals(new byte[] {1, 2, 3}, engine.decrypt(first, key, 4));
        assertArrayEquals(new byte[] {1, 2, 3}, engine.decrypt(second, key, 4));
    }

    @Test
    void changedNonceCiphertextAndTagAreRejected() throws Exception {
        SecretKey key = engine.generateSessionKey();
        byte[] frame = engine.encrypt("private".getBytes(StandardCharsets.UTF_8), key, 3);
        for (int position : new int[] {0, 12, frame.length - 1}) {
            byte[] modified = frame.clone();
            modified[position] ^= 1;
            assertThrows(GeneralSecurityException.class, () -> engine.decrypt(modified, key, 3));
        }
    }

    @Test
    void wrongSequenceAndKeyAreRejected() throws Exception {
        SecretKey key = engine.generateSessionKey();
        byte[] frame = engine.encrypt(new byte[] {42}, key, 7);
        assertThrows(GeneralSecurityException.class, () -> engine.decrypt(frame, key, 8));
        assertThrows(GeneralSecurityException.class,
                () -> engine.decrypt(frame, engine.generateSessionKey(), 7));
    }

    @Test
    void transportRejectsReplayAndOutOfOrderFramesWithoutAdvancingSequence() throws Exception {
        SecretKey key = engine.generateSessionKey();
        byte[] message = new MessageDto(MessageType.CHAT_BROADCAST, "alice", null, "hello")
                .toJsonBytes();
        byte[] first = engine.encrypt(message, key, 0);
        byte[] second = engine.encrypt(message, key, 1);
        byte[] third = engine.encrypt(message, key, 2);
        ByteArrayOutputStream frames = new ByteArrayOutputStream();
        M4_FrameCodec.writeFrame(frames, first);
        M4_FrameCodec.writeFrame(frames, first); // replay after sequence 0 was accepted
        M4_FrameCodec.writeFrame(frames, second);
        M4_FrameCodec.writeFrame(frames, engine.encrypt(message, key, 3)); // out of order
        M4_FrameCodec.writeFrame(frames, third);

        try (ClientMessageTransport receiver = new ClientMessageTransport(
                new ByteArrayInputStream(frames.toByteArray()), new ByteArrayOutputStream(), key, engine)) {
            assertEquals("hello", receiver.receive().getContent());
            assertEquals(1, receiver.getRecvSeq());
            assertThrows(GeneralSecurityException.class, receiver::receive);
            assertEquals(1, receiver.getRecvSeq());
            assertEquals("hello", receiver.receive().getContent());
            assertThrows(GeneralSecurityException.class, receiver::receive);
            assertEquals(2, receiver.getRecvSeq());
            assertEquals("hello", receiver.receive().getContent());
            assertEquals(3, receiver.getRecvSeq());
        }
    }

    @Test
    void malformedFramesAndInvalidParametersAreRejected() throws Exception {
        SecretKey key = engine.generateSessionKey();
        assertThrows(GeneralSecurityException.class, () -> engine.decrypt(new byte[27], key, 0));
        assertThrows(GeneralSecurityException.class, () -> engine.decrypt(null, key, 0));
        assertThrows(GeneralSecurityException.class, () -> engine.encrypt(new byte[0], key, -1));
        assertThrows(GeneralSecurityException.class,
                () -> engine.encrypt(new byte[0], new SecretKeySpec(new byte[16], "AES"), 0));
        assertThrows(IllegalArgumentException.class,
                () -> engine.encrypt(new byte[M4_FrameCodec.MAX_FRAME_SIZE - 27], key, 0));
    }
}
