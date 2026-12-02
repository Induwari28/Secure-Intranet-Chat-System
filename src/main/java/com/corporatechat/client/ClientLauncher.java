package com.corporatechat.client;

import com.corporatechat.security.M1_SecurityManager;
import com.corporatechat.security.M2_CryptoEngine;

import javax.crypto.SecretKey;
import javax.net.ssl.SSLException;
import javax.swing.*;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;

/**
 * Real client entry point: LoginFrame (M5) -> TLS connection (M1) -> login + session key (M3 server)
 * -> ChatClientFrame (M4) using AES-256-GCM (M2). Run this instead of ChatClientApp, which is only a local loopback demo.
 */
public final class ClientLauncher {
    private static final int LOGIN_TIMEOUT_MS = 15_000;

    private ClientLauncher() {}

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new LoginFrame(ClientLauncher::connect).setVisible(true));
    }

    /** Runs on LoginFrame's worker thread. Any exception thrown here is shown in the login window's status line. */
    static void connect(String host, int port, String username, char[] password, LoginFrame loginFrame) throws Exception {
        Socket socket;
        try {
            socket = new M1_SecurityManager(0).createClientSocket(host, port, null);   // TLS 1.3 + hostname verification
        } catch (ConnectException | UnknownHostException e) {
            throw new Exception("Cannot reach the server at " + host + ":" + port + ".");
        } catch (SSLException e) {
            throw new Exception("Secure connection failed: the server certificate is not trusted.");
        }

        try {
            socket.setSoTimeout(LOGIN_TIMEOUT_MS);
            SecretKey key = ClientHandshake.login(socket, username, new String(password));
            socket.setSoTimeout(0);                                                    // chat reads block indefinitely
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            M2_CryptoEngine crypto = new M2_CryptoEngine();

            SwingUtilities.invokeLater(() -> {
                ChatClientFrame chat = new ChatClientFrame(username, in, out, key, crypto);
                chat.setStatusText("Connected to " + host + ":" + port + " (TLS 1.3 + AES-256-GCM)");
                chat.setVisible(true);
                loginFrame.dispose();
            });
        } catch (SocketTimeoutException e) {
            closeQuietly(socket);
            throw new Exception("The server did not answer in time.");
        } catch (IOException | ClientHandshake.LoginFailedException | RuntimeException e) {
            closeQuietly(socket);
            throw e;
        }
    }

    private static void closeQuietly(Socket s) { try { s.close(); } catch (IOException ignored) {} }
}
