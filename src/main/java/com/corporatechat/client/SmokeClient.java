package com.corporatechat.client;

import com.corporatechat.model.MessageDto;
import com.corporatechat.model.MessageDto.MessageType;
import com.corporatechat.nio.M4_FrameCodec;
import com.corporatechat.security.M1_SecurityManager;
import com.corporatechat.security.M2_CryptoEngine;
import com.corporatechat.security.M2_CryptoEngine;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.util.Base64;

/**
 * Console client built from M4's real pieces (M4_FrameCodec, ClientMessageTransport) for testing the server
 * until M5's login screen exists. Usage: SmokeClient <user> <password>
 * Type text to broadcast, "/dm <user> <text>" for a direct message, "/hist <text>" to search history.
 */
public class SmokeClient {
    public static void main(String[] a) throws Exception {
        Socket s = new M1_SecurityManager(0).createClientSocket("localhost", 5443, null);
        InputStream in = s.getInputStream(); OutputStream out = s.getOutputStream();

        // login (plaintext inside TLS) -> SESSION_KEY or LOGIN_RESPONSE(failure)
        M4_FrameCodec.writeFrame(out, new MessageDto(MessageType.LOGIN_REQUEST, a[0], null, a[1]).toJsonBytes());
        MessageDto first = MessageDto.fromJsonBytes(M4_FrameCodec.readFrame(in));
        if (first.getType() != MessageType.SESSION_KEY) { System.out.println("login failed: " + first.getContent()); return; }
        SecretKey key = new SecretKeySpec(Base64.getDecoder().decode(first.getContent()), "AES");
        System.out.println("logged in as " + a[0]);

        ClientMessageTransport t = new ClientMessageTransport(in, out, key, new M2_CryptoEngine());

        Thread.startVirtualThread(() -> {
            try {
                for (MessageDto m; (m = t.receive()) != null; )
                    System.out.println(m.getSender() + (m.isBroadcast() ? "" : " -> " + m.getRecipient())
                            + " [" + m.getType() + "]: " + m.getContent());
            } catch (Exception e) { /* closed */ }
            System.out.println("[connection closed]"); System.exit(0);
        });

        var r = new BufferedReader(new InputStreamReader(System.in));
        for (String line; (line = r.readLine()) != null; ) {
            if (line.startsWith("/dm ")) {
                String[] p = line.split(" ", 3);
                t.send(new MessageDto(MessageType.CHAT_DIRECT, a[0], p[1], p[2]));
            } else if (line.startsWith("/hist ")) {
                t.send(new MessageDto(MessageType.HISTORY_SEARCH, a[0], null, line.substring(6)));
            } else t.send(new MessageDto(MessageType.CHAT_BROADCAST, a[0], null, line));
        }
    }
}
