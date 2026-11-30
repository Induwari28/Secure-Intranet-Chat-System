package com.corporatechat.concurrency;

import javax.crypto.SecretKey;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.util.concurrent.locks.ReentrantLock;

final class ClientConnection implements Closeable {
    final String username;
    final Socket socket;
    final InputStream in;
    final OutputStream out;
    final SecretKey key;
    final ReentrantLock writeLock = new ReentrantLock();
    long sendSeq = 0;  // guarded by writeLock
    long recvSeq = 0;  // touched only by this connection's reader thread

    ClientConnection(String username, Socket socket, SecretKey key) throws IOException {
        this.username = username;
        this.socket = socket;
        this.in = socket.getInputStream();
        this.out = socket.getOutputStream();
        this.key = key;
    }

    @Override public void close() {
        try { socket.close(); } catch (IOException ignored) {}
    }
}
