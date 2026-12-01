package com.corporatechat.concurrency.stub;

import com.corporatechat.concurrency.ChatPorts;
import com.corporatechat.model.MessageDto;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/** TEMPORARY stand-ins for M2 (crypto) and M5 (auth + history). Delete once those modules merge. */
public final class StubPorts {
    private StubPorts() {}

    /** Identity "encryption": the wire format of M2 is not available yet. NOT SECURE. */
    public static final ChatPorts.Crypto CRYPTO = new ChatPorts.Crypto() {
        public SecretKey generateSessionKey() {
            try { KeyGenerator g = KeyGenerator.getInstance("AES"); g.init(256); return g.generateKey(); }
            catch (Exception e) { throw new IllegalStateException(e); }
        }
        public byte[] encrypt(byte[] p, SecretKey k, long seq) { return p; }
        public byte[] decrypt(byte[] c, SecretKey k, long seq) { return c; }
    };

    /** Any non-blank username with password "test". */
    public static final ChatPorts.Auth AUTH =
            (u, p) -> (u != null && !u.isBlank() && "test".equals(p)) ? u : null;

    /** In-memory log + search, so HISTORY_SEARCH can be demonstrated before M5 exists. */
    public static final class InMemorySink implements ChatPorts.MessageSink {
        private final List<MessageDto> history = new CopyOnWriteArrayList<>();
        private final AtomicBoolean shutdownCalled = new AtomicBoolean();

        public void logAsync(MessageDto m) { history.add(m); }

        public Future<List<MessageDto>> searchHistory(String query) {
            String q = query.toLowerCase(Locale.ROOT);
            List<MessageDto> hits = new ArrayList<>();
            for (MessageDto m : history)
                if (m.getContent() != null && m.getContent().toLowerCase(Locale.ROOT).contains(q)) hits.add(m);
            return CompletableFuture.completedFuture(hits);
        }

        public void shutdown() { shutdownCalled.set(true); System.out.println("[sink] flushed"); }
        public boolean wasShutdown() { return shutdownCalled.get(); }
        public List<MessageDto> logged() { return List.copyOf(history); }
    }
}
