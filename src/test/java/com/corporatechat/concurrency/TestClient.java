package com.corporatechat.concurrency;

import com.corporatechat.client.ClientCryptoWrapper;
import com.corporatechat.client.ClientMessageTransport;
import com.corporatechat.model.MessageDto;
import com.corporatechat.model.MessageDto.MessageType;
import com.corporatechat.nio.M4_FrameCodec;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.Base64;

/** A chat client built from M4's real ClientMessageTransport + M4_FrameCodec. */
public final class TestClient implements AutoCloseable {
    public final String user;
    public final Socket socket;
    public final ClientMessageTransport transport;
    public final SecretKey key;

    private TestClient(String user, Socket s, ClientMessageTransport t, SecretKey key) {
        this.user = user; this.socket = s; this.transport = t; this.key = key;
    }

    public static Socket open(int port) throws IOException {
        Socket s = new Socket(InetAddress.getLoopbackAddress(), port);
        s.setSoTimeout(3000);
        return s;
    }

    /** Sends LOGIN_REQUEST and returns whatever the server answers first (SESSION_KEY or LOGIN_RESPONSE). */
    public static MessageDto rawLogin(Socket s, String user, String pass) throws IOException {
        M4_FrameCodec.writeFrame(s.getOutputStream(), new MessageDto(MessageType.LOGIN_REQUEST, user, null, pass).toJsonBytes());
        byte[] f = M4_FrameCodec.readFrame(s.getInputStream());
        return f == null ? null : MessageDto.fromJsonBytes(f);
    }

    public static TestClient connect(int port, String user, ClientCryptoWrapper crypto) throws Exception {
        Socket s = open(port);
        MessageDto first = rawLogin(s, user, "test");
        if (first == null || first.getType() != MessageType.SESSION_KEY)
            throw new IllegalStateException("login failed: " + (first == null ? "closed" : first.getContent()));
        SecretKey key = new SecretKeySpec(Base64.getDecoder().decode(first.getContent()), "AES");
        return new TestClient(user, s, new ClientMessageTransport(s.getInputStream(), s.getOutputStream(), key, crypto), key);
    }

    public void send(MessageType type, String recipient, String content) throws Exception {
        transport.send(new MessageDto(type, user, recipient, content));
    }

    /** Next message, or null if nothing arrives within ms (or the server closed the connection). */
    public MessageDto next(int ms) throws Exception {
        socket.setSoTimeout(ms);
        try { return transport.receive(); }
        catch (SocketTimeoutException e) { return null; }
    }

    /** Reads until a message whose content contains the text arrives; null on timeout/close. */
    public MessageDto await(String text, int totalMs) throws Exception {
        long end = System.currentTimeMillis() + totalMs;
        while (System.currentTimeMillis() < end) {
            MessageDto m = next((int) Math.max(50, end - System.currentTimeMillis()));
            if (m == null) return null;
            if (m.getContent() != null && m.getContent().contains(text)) return m;
        }
        return null;
    }

    /** Reads until a message of the given type arrives (live broadcasts in between are skipped); null on timeout/close. */
    public MessageDto awaitType(MessageType type, int totalMs) throws Exception {
        long end = System.currentTimeMillis() + totalMs;
        while (System.currentTimeMillis() < end) {
            MessageDto m = next((int) Math.max(50, end - System.currentTimeMillis()));
            if (m == null) return null;
            if (m.getType() == type) return m;
        }
        return null;
    }

    /** True once the server has closed this connection (EOF or reset). */
    public boolean awaitClosedByServer(int totalMs) {
        long end = System.currentTimeMillis() + totalMs;
        try {
            while (System.currentTimeMillis() < end) {
                socket.setSoTimeout((int) Math.max(50, end - System.currentTimeMillis()));
                if (transport.receive() == null) return true;
            }
        } catch (SocketTimeoutException e) { return false; }
        catch (IOException | java.security.GeneralSecurityException e) { return true; }
        return false;
    }

    @Override public void close() { try { socket.close(); } catch (IOException ignored) {} }
}
