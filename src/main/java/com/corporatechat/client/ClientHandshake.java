package com.corporatechat.client;

import com.corporatechat.model.MessageDto;
import com.corporatechat.model.MessageDto.MessageType;
import com.corporatechat.nio.M4_FrameCodec;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.Socket;
import java.util.Base64;

/**
 * Client side of the login exchange with the M3 server (plaintext inside TLS):
 *   LOGIN_REQUEST  ->  SESSION_KEY (Base64 AES key)   on success
 *                  ->  LOGIN_RESPONSE ("FAILED: ...") on failure, then the server closes the connection.
 */
public final class ClientHandshake {
    private ClientHandshake() {}

    /** The text is safe to show to the user (e.g. in LoginFrame's status line). */
    public static final class LoginFailedException extends Exception {
        private static final long serialVersionUID = 1L;
        public LoginFailedException(String message) { super(message); }
    }

    public static SecretKey login(Socket socket, String username, String password) throws IOException, LoginFailedException {
        M4_FrameCodec.writeFrame(socket.getOutputStream(),
                new MessageDto(MessageType.LOGIN_REQUEST, username, null, password).toJsonBytes());

        byte[] frame = M4_FrameCodec.readFrame(socket.getInputStream());
        if (frame == null) throw new LoginFailedException("The server closed the connection.");

        MessageDto reply;
        try { reply = MessageDto.fromJsonBytes(frame); }
        catch (IllegalArgumentException e) { throw new LoginFailedException("Unexpected reply from the server."); }

        if (reply.getType() == MessageType.SESSION_KEY) {
            try { return new SecretKeySpec(Base64.getDecoder().decode(reply.getContent()), "AES"); }
            catch (IllegalArgumentException | NullPointerException e) { throw new LoginFailedException("The server sent an invalid session key."); }
        }
        String text = reply.getContent() == null ? "" : reply.getContent();
        if (reply.getType() == MessageType.LOGIN_RESPONSE && text.startsWith("FAILED: ")) {
            String reason = text.substring("FAILED: ".length());
            throw new LoginFailedException(reason.isEmpty() ? "Login failed." : Character.toUpperCase(reason.charAt(0)) + reason.substring(1) + ".");
        }
        throw new LoginFailedException("Login failed.");
    }
}
