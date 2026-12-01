package com.corporatechat.client;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.crypto.SecretKey;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

import com.corporatechat.model.MessageDto;
import com.corporatechat.model.MessageDto.MessageType;

public class ChatClientFrame extends JFrame {

    private static final long serialVersionUID = 1L;

    private static final Color FRAME_BACKGROUND = new Color(0x0F172A);
    private static final Color PANEL_BACKGROUND = new Color(0x1E293B);
    private static final Color CHAT_BACKGROUND = new Color(0x111827);
    private static final Color BORDER_COLOR = new Color(0x334155);
    private static final Color TEXT_COLOR = new Color(0xF8FAFC);
    private static final Color MUTED_TEXT_COLOR = new Color(0xCBD5E1);
    private static final Color SEND_COLOR = new Color(0x3B82F6);
    private static final Color SEND_HOVER_COLOR = new Color(0x2563EB);

    private final JTextField usernameField = new JTextField("user", 12);
    private final JTextField recipientField = new JTextField(12);
    private final JTextArea messageArea = new JTextArea();
    private final JTextField messageInput = new JTextField();
    private final JButton sendButton = new JButton("Send");
    private final JLabel statusLabel = new JLabel("Not connected");
    private final Object attachLock = new Object();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final ExecutorService sendExecutor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "chat-client-send");
        thread.setDaemon(true);
        return thread;
    });

    private volatile ClientMessageTransport transport;
    private volatile boolean connected;
    private boolean transportAttached;

    public ChatClientFrame() {
        super("Corporate Chat");
        buildUi();
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent event) {
                disconnect("Disconnected");
            }
        });
    }

    public ChatClientFrame(String username, InputStream input, OutputStream output,
            SecretKey sessionKey, ClientCryptoWrapper crypto) {
        this();
        usernameField.setText(username == null ? "" : username);
        attachTransport(input, output, sessionKey, crypto);
    }

    private void buildUi() {
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        JPanel root = new JPanel(new BorderLayout(0, 12));
        root.setBackground(FRAME_BACKGROUND);
        root.setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));

        styleField(usernameField);
        styleField(recipientField);
        styleField(messageInput);

        JPanel connectionPanel = new JPanel(new GridBagLayout());
        connectionPanel.setBackground(PANEL_BACKGROUND);
        connectionPanel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER_COLOR),
                BorderFactory.createEmptyBorder(12, 16, 12, 16)));

        GridBagConstraints headerConstraints = new GridBagConstraints();
        headerConstraints.gridy = 0;
        headerConstraints.fill = GridBagConstraints.HORIZONTAL;
        headerConstraints.anchor = GridBagConstraints.WEST;
        headerConstraints.insets = new Insets(0, 0, 0, 14);
        headerConstraints.weightx = 0.35;
        connectionPanel.add(createInputGroup("Username", usernameField), headerConstraints);

        headerConstraints.gridx = 1;
        headerConstraints.weightx = 0.55;
        connectionPanel.add(createInputGroup("Recipient (blank/ALL = broadcast)", recipientField),
                headerConstraints);

        styleStatusLabel("Not connected");
        headerConstraints.gridx = 2;
        headerConstraints.weightx = 0;
        headerConstraints.insets = new Insets(0, 0, 0, 0);
        headerConstraints.anchor = GridBagConstraints.CENTER;
        connectionPanel.add(statusLabel, headerConstraints);
        root.add(connectionPanel, BorderLayout.NORTH);

        messageArea.setEditable(false);
        messageArea.setLineWrap(true);
        messageArea.setWrapStyleWord(true);
        messageArea.setFont(uiFont(Font.PLAIN, 14));
        messageArea.setForeground(TEXT_COLOR);
        messageArea.setBackground(CHAT_BACKGROUND);
        messageArea.setCaretColor(TEXT_COLOR);
        messageArea.setMargin(new Insets(10, 10, 10, 10));

        JScrollPane transcriptScrollPane = new JScrollPane(messageArea);
        transcriptScrollPane.setBorder(BorderFactory.createEmptyBorder());
        transcriptScrollPane.setBackground(CHAT_BACKGROUND);
        transcriptScrollPane.getViewport().setBackground(CHAT_BACKGROUND);
        transcriptScrollPane.getVerticalScrollBar().setBackground(CHAT_BACKGROUND);

        JPanel transcriptPanel = new JPanel(new BorderLayout());
        transcriptPanel.setBackground(CHAT_BACKGROUND);
        transcriptPanel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER_COLOR),
                BorderFactory.createEmptyBorder(10, 12, 10, 12)));
        transcriptPanel.add(transcriptScrollPane, BorderLayout.CENTER);
        root.add(transcriptPanel, BorderLayout.CENTER);

        JPanel composePanel = new JPanel(new BorderLayout(10, 0));
        composePanel.setBackground(PANEL_BACKGROUND);
        composePanel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER_COLOR),
                BorderFactory.createEmptyBorder(10, 12, 10, 12)));
        composePanel.add(messageInput, BorderLayout.CENTER);
        messageInput.setPreferredSize(new Dimension(100, 40));
        styleSendButton();
        composePanel.add(sendButton, BorderLayout.EAST);
        root.add(composePanel, BorderLayout.SOUTH);

        sendButton.setEnabled(false);
        sendButton.addActionListener(event -> sendCurrentMessage());
        messageInput.addActionListener(event -> sendCurrentMessage());

        setContentPane(root);
        setSize(820, 540);
        setMinimumSize(new java.awt.Dimension(560, 360));
        setLocationByPlatform(true);
    }

    private JPanel createInputGroup(String labelText, JTextField field) {
        JPanel group = new JPanel(new BorderLayout(0, 5));
        group.setBackground(PANEL_BACKGROUND);
        JLabel label = new JLabel(labelText);
        label.setFont(uiFont(Font.PLAIN, 12));
        label.setForeground(MUTED_TEXT_COLOR);
        group.add(label, BorderLayout.NORTH);
        group.add(field, BorderLayout.CENTER);
        return group;
    }

    private void styleField(JTextField field) {
        field.setFont(uiFont(Font.PLAIN, 14));
        field.setForeground(TEXT_COLOR);
        field.setBackground(CHAT_BACKGROUND);
        field.setCaretColor(TEXT_COLOR);
        field.setSelectionColor(SEND_COLOR);
        field.setSelectedTextColor(TEXT_COLOR);
        field.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER_COLOR),
                BorderFactory.createEmptyBorder(7, 9, 7, 9)));
    }

    private void styleStatusLabel(String status) {
        statusLabel.setText(status);
        boolean isConnected = status != null && status.startsWith("Connected");
        Color background = isConnected ? new Color(0x14532D) : new Color(0x334155);
        Color foreground = isConnected ? new Color(0x86EFAC) : MUTED_TEXT_COLOR;
        Color border = isConnected ? new Color(0x166534) : new Color(0x475569);
        statusLabel.setFont(uiFont(Font.BOLD, 12));
        statusLabel.setForeground(foreground);
        statusLabel.setBackground(background);
        statusLabel.setOpaque(true);
        statusLabel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(border),
                BorderFactory.createEmptyBorder(6, 10, 6, 10)));
    }

    private void styleSendButton() {
        sendButton.setFont(uiFont(Font.BOLD, 14));
        sendButton.setForeground(TEXT_COLOR);
        sendButton.setBackground(SEND_COLOR);
        sendButton.setFocusPainted(true);
        sendButton.setRolloverEnabled(true);
        sendButton.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(SEND_COLOR),
                BorderFactory.createEmptyBorder(8, 18, 8, 18)));
        sendButton.setPreferredSize(new Dimension(92, 40));
        sendButton.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent event) {
                sendButton.setBackground(SEND_HOVER_COLOR);
            }

            @Override
            public void mouseExited(MouseEvent event) {
                sendButton.setBackground(SEND_COLOR);
            }
        });
        sendButton.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent event) {
                sendButton.setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createLineBorder(new Color(0x93C5FD), 2),
                        BorderFactory.createEmptyBorder(7, 17, 7, 17)));
            }

            @Override
            public void focusLost(FocusEvent event) {
                sendButton.setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createLineBorder(SEND_COLOR),
                        BorderFactory.createEmptyBorder(8, 18, 8, 18)));
            }
        });
    }

    private Font uiFont(int style, int size) {
        return new Font("Segoe UI", style, size);
    }

    public final void attachTransport(InputStream input, OutputStream output,
            SecretKey sessionKey, ClientCryptoWrapper crypto) {
        synchronized (attachLock) {
            if (transportAttached || closed.get()) {
                throw new IllegalStateException("A transport is already attached or the client is closed");
            }
            transport = new ClientMessageTransport(input, output, sessionKey, crypto);
            transportAttached = true;
            connected = true;
        }

        SwingUtilities.invokeLater(() -> {
            sendButton.setEnabled(true);
            styleStatusLabel("Connected");
        });

        Thread receiver = new Thread(this::receiveLoop, "chat-client-receive");
        receiver.setDaemon(true);
        receiver.start();
    }

    private void sendCurrentMessage() {
        if (!connected) {
            setStatus("Not connected");
            return;
        }

        String sender = usernameField.getText().trim();
        String content = messageInput.getText();
        String target = recipientField.getText().trim();
        if (sender.isEmpty()) {
            setStatus("Enter a username");
            return;
        }
        if (content.isBlank()) {
            return;
        }

        boolean broadcast = target.isEmpty() || MessageDto.BROADCAST.equalsIgnoreCase(target);
        MessageDto message = new MessageDto(
                broadcast ? MessageType.CHAT_BROADCAST : MessageType.CHAT_DIRECT,
                sender,
                broadcast ? null : target,
                content);
        try {
            sendExecutor.execute(() -> transmit(message, content));
        } catch (RejectedExecutionException exception) {
            setStatus("Send unavailable: " + exception.getMessage());
        }
    }

    private void transmit(MessageDto message, String submittedText) {
        try {
            if (!connected || closed.get()) {
                throw new IOException("Connection is closed");
            }
            transport.send(message);

            SwingUtilities.invokeLater(() -> {
                if (submittedText.equals(messageInput.getText())) {
                    messageInput.setText("");
                }
            });
        } catch (GeneralSecurityException | IOException | IllegalArgumentException exception) {
            disconnect("Send failed: " + exception.getMessage());
        }
    }

    private void receiveLoop() {
        try {
            while (!closed.get()) {
                MessageDto message = transport.receive();
                if (message == null) {
                    disconnect("Disconnected by server");
                    return;
                }

                String formatted = formatMessage(message);
                SwingUtilities.invokeLater(() -> appendMessage(formatted));
            }
        } catch (EOFException exception) {
            disconnect("Connection ended during a frame: " + exception.getMessage());
        } catch (IOException exception) {
            disconnect("Connection error: " + exception.getMessage());
        } catch (GeneralSecurityException | IllegalArgumentException exception) {
            disconnect("Could not decode server message: " + exception.getMessage());
        }
    }

    private String formatMessage(MessageDto message) {
        String sender = message.getSender() == null ? "unknown" : message.getSender();
        String recipient = message.isBroadcast()
                ? MessageDto.BROADCAST
                : message.getRecipient();
        String content = message.getType() == MessageType.LOGIN_REQUEST
                || message.getType() == MessageType.SESSION_KEY
                ? "[hidden]"
                : message.getContent() == null ? "" : message.getContent();

        return "[" + Instant.ofEpochMilli(message.getTimestamp()) + "] "
                + sender + " -> " + recipient + ": " + content;
    }

    private void appendMessage(String message) {
        if (messageArea.getDocument().getLength() > 0) {
            messageArea.append(System.lineSeparator());
        }
        messageArea.append(message);
        messageArea.setCaretPosition(messageArea.getDocument().getLength());
    }

    private void setStatus(String status) {
        SwingUtilities.invokeLater(() -> styleStatusLabel(status));
    }

    void setStatusText(String status) {
        setStatus(status);
    }

    void reportLoopbackFailure(IOException exception) {
        disconnect("Loopback error: " + exception.getMessage());
    }

    private void disconnect(String status) {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        sendExecutor.shutdownNow();

        ClientMessageTransport activeTransport;
        synchronized (attachLock) {
            connected = false;
            activeTransport = transport;
        }
        String finalStatus = status;
        if (activeTransport != null) {
            try {
                activeTransport.close();
            } catch (IOException exception) {
                finalStatus += " (failed to close transport: " + exception.getMessage() + ")";
            }
        }
        String displayStatus = finalStatus;
        SwingUtilities.invokeLater(() -> {
            sendButton.setEnabled(false);
            styleStatusLabel(displayStatus);
        });
    }

}
