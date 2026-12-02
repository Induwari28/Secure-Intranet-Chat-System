package com.corporatechat.concurrency;

import com.corporatechat.model.MessageDto;
import com.corporatechat.nio.M4_FrameCodec;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class MessageRouter {
    private final ConcurrentHashMap<String, ClientConnection> online = new ConcurrentHashMap<>();
    private final ChatPorts.Crypto crypto;

    public MessageRouter(ChatPorts.Crypto crypto) { this.crypto = crypto; }

    boolean register(ClientConnection c)  { return online.putIfAbsent(c.username, c) == null; }
    void unregister(ClientConnection c)   { online.remove(c.username, c); }  // removes only if same object

    public void broadcast(MessageDto msg) {
        for (ClientConnection c : online.values()) send(c, msg);   // one failure never stops the rest
    }

    public boolean sendDirect(String target, MessageDto msg) {
        if (target == null) return false;
        ClientConnection c = online.get(target);
        return c != null && send(c, msg);
    }

    public Set<String> onlineUsers() { return Set.copyOf(online.keySet()); }

    public boolean isOnline(String user) { return user != null && online.containsKey(user); }

    public boolean kick(String user) {
        ClientConnection c = online.get(user);
        if (c == null) return false;
        c.close();            // the reader thread's finally block unregisters it
        return true;
    }

    void closeAll() { online.values().forEach(ClientConnection::close); }

    boolean send(ClientConnection c, MessageDto msg) {
        byte[] plain = msg.toJsonBytes();
        c.writeLock.lock();   // encrypt + write + seq++ must be one atomic unit
        try {
            byte[] cipher = crypto.encrypt(plain, c.key, c.sendSeq);
            M4_FrameCodec.writeFrame(c.out, cipher);
            c.sendSeq++;
            return true;
        } catch (IOException | GeneralSecurityException e) {
            c.close();
            unregister(c);
            return false;
        } catch (IllegalArgumentException e) {
            return false;         // message too large for one frame: skip it, keep the connection and the sequence
        } finally {
            c.writeLock.unlock();
        }
    }
}
