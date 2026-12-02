package com.corporatechat.concurrency;

import com.corporatechat.model.MessageDto;
import javax.crypto.SecretKey;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.concurrent.Future;

/**
 * The only seams left between M3 and teammates' modules. Framing (M4_FrameCodec) and the DTO
 * (MessageDto) are used directly because they are merged; M2 and M5 plug in through these.
 */
public final class ChatPorts {
    private ChatPorts() {}

    /** Implemented by an adapter over M2_CryptoEngine. */
    public interface Crypto {
        SecretKey generateSessionKey();
        byte[] encrypt(byte[] plain, SecretKey k, long seq) throws GeneralSecurityException;
        byte[] decrypt(byte[] cipher, SecretKey k, long expectedSeq) throws GeneralSecurityException;
    }

    /** Thrown by an Auth implementation to give the client a specific, safe-to-show reason (e.g. account locked). */
    public static class LoginRejectedException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public LoginRejectedException(String clientMessage) { super(clientMessage); }
    }

    /** Implemented by an adapter over M5_DatabaseManager.authenticate(). */
    public interface Auth {
        /** @return the authenticated username, or null when credentials are rejected */
        String authenticate(String user, String pass);
    }

    /** Implemented by an adapter over M5_DatabaseManager (async logging + history search). */
    public interface MessageSink {
        void logAsync(MessageDto m);
        Future<List<MessageDto>> searchHistory(String query);
        /** Blocks until pending writes are flushed and the pool is closed. */
        void shutdown() throws InterruptedException;
    }
}
