package com.corporatechat.client;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.ActionEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;

/**
 * Client-Side Login Screen UI developed for Member 5.
 * Handles user credential input, input validation, lockout/error feedback,
 * and memory-safe password handling.
 */
public class LoginFrame extends JFrame {

    private static final long serialVersionUID = 1L;

    public interface LoginCallback {
        void onLogin(String host, int port, String username, char[] password, LoginFrame frame) throws Exception;
    }

    private final JTextField hostField = new JTextField("localhost", 15);
    private final JTextField portField = new JTextField("8443", 6);
    private final JTextField usernameField = new JTextField(15);
    private final JPasswordField passwordField = new JPasswordField(15);
    private final JLabel statusLabel = new JLabel(" ", SwingConstants.CENTER);
    private final JButton loginButton = new JButton("Sign In");
    private final JButton cancelButton = new JButton("Cancel");

    private final ExecutorService authWorker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "client-login-worker");
        t.setDaemon(true);
        return t;
    });

    private volatile LoginCallback loginCallback;

    public LoginFrame() {
        this(null);
    }

    public LoginFrame(LoginCallback callback) {
        super("Corporate Intranet Chat - Sign In");
        this.loginCallback = callback;
        initUi();
    }

    public void setLoginCallback(LoginCallback callback) {
        this.loginCallback = callback;
    }

    private void initUi() {
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setLayout(new BorderLayout(10, 10));
        setResizable(false);

        // Header Panel
        JPanel headerPanel = new JPanel(new BorderLayout());
        headerPanel.setBackground(new Color(30, 41, 59));
        headerPanel.setBorder(BorderFactory.createEmptyBorder(18, 20, 18, 20));

        JLabel titleLabel = new JLabel("Secure Intranet Chat System", SwingConstants.CENTER);
        titleLabel.setFont(new Font("Segoe UI", Font.BOLD, 18));
        titleLabel.setForeground(Color.WHITE);

        JLabel subtitleLabel = new JLabel("Departmental Encrypted Communication Portal", SwingConstants.CENTER);
        subtitleLabel.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        subtitleLabel.setForeground(new Color(203, 213, 225));

        headerPanel.add(titleLabel, BorderLayout.NORTH);
        headerPanel.add(subtitleLabel, BorderLayout.SOUTH);
        add(headerPanel, BorderLayout.NORTH);

        // Form Panel
        JPanel formPanel = new JPanel(new GridBagLayout());
        formPanel.setBorder(BorderFactory.createEmptyBorder(20, 25, 10, 25));
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(6, 6, 6, 6);
        gbc.fill = GridBagConstraints.HORIZONTAL;

        // Server Host & Port
        gbc.gridx = 0;
        gbc.gridy = 0;
        formPanel.add(new JLabel("Server Host:"), gbc);

        gbc.gridx = 1;
        formPanel.add(hostField, gbc);

        gbc.gridx = 0;
        gbc.gridy = 1;
        formPanel.add(new JLabel("Port:"), gbc);

        gbc.gridx = 1;
        formPanel.add(portField, gbc);

        // Username
        gbc.gridx = 0;
        gbc.gridy = 2;
        formPanel.add(new JLabel("Username:"), gbc);

        gbc.gridx = 1;
        formPanel.add(usernameField, gbc);

        // Password
        gbc.gridx = 0;
        gbc.gridy = 3;
        formPanel.add(new JLabel("Password:"), gbc);

        gbc.gridx = 1;
        formPanel.add(passwordField, gbc);

        add(formPanel, BorderLayout.CENTER);

        // Bottom Action & Status Panel
        JPanel bottomPanel = new JPanel(new BorderLayout(5, 5));
        bottomPanel.setBorder(BorderFactory.createEmptyBorder(0, 25, 20, 25));

        statusLabel.setForeground(new Color(220, 38, 38));
        statusLabel.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        statusLabel.setPreferredSize(new Dimension(350, 25));
        bottomPanel.add(statusLabel, BorderLayout.NORTH);

        JPanel buttonPanel = new JPanel();
        loginButton.setFont(new Font("Segoe UI", Font.BOLD, 13));
        loginButton.setBackground(new Color(37, 99, 235));
        loginButton.setForeground(Color.WHITE);
        loginButton.setFocusPainted(false);

        cancelButton.setFont(new Font("Segoe UI", Font.PLAIN, 13));

        buttonPanel.add(loginButton);
        buttonPanel.add(cancelButton);
        bottomPanel.add(buttonPanel, BorderLayout.SOUTH);

        add(bottomPanel, BorderLayout.SOUTH);

        // Event listeners
        loginButton.addActionListener(this::handleLoginAction);
        cancelButton.addActionListener(e -> dispose());
        passwordField.addActionListener(this::handleLoginAction);
        usernameField.addActionListener(e -> passwordField.requestFocusInWindow());

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent e) {
                authWorker.shutdownNow();
            }
        });

        pack();
        setLocationRelativeTo(null);
    }

    private void handleLoginAction(ActionEvent event) {
        String username = usernameField.getText().trim();
        char[] password = passwordField.getPassword();
        String host = hostField.getText().trim();
        String portStr = portField.getText().trim();

        if (username.isEmpty()) {
            showError("Please enter your username.");
            usernameField.requestFocusInWindow();
            return;
        }

        if (password.length == 0) {
            showError("Please enter your password.");
            passwordField.requestFocusInWindow();
            return;
        }

        int port;
        try {
            port = Integer.parseInt(portStr);
            if (port < 1 || port > 65535) {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException e) {
            showError("Invalid server port number.");
            portField.requestFocusInWindow();
            return;
        }

        setBusy(true);
        statusLabel.setForeground(new Color(30, 64, 175));
        statusLabel.setText("Connecting and authenticating...");

        authWorker.submit(() -> {
            try {
                if (loginCallback != null) {
                    loginCallback.onLogin(host, port, username, password, this);
                } else {
                    // Default fallback: direct loopback launch
                    SwingUtilities.invokeLater(() -> {
                        try {
                            ChatClientFrame chatFrame = ChatClientApp.createLoopbackFrame(username);
                            chatFrame.setVisible(true);
                            dispose();
                        } catch (Exception ex) {
                            showError("Could not launch chat: " + ex.getMessage());
                        }
                    });
                }
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> showError(ex.getMessage()));
            } finally {
                // Wipe password characters from memory
                Arrays.fill(password, '\0');
                SwingUtilities.invokeLater(() -> setBusy(false));
            }
        });
    }

    public void showError(String message) {
        statusLabel.setForeground(new Color(220, 38, 38));
        statusLabel.setText(message == null ? "Authentication failed." : message);
    }

    public void showSuccess(String message) {
        statusLabel.setForeground(new Color(22, 101, 52));
        statusLabel.setText(message);
    }

    public void setBusy(boolean busy) {
        loginButton.setEnabled(!busy);
        usernameField.setEnabled(!busy);
        passwordField.setEnabled(!busy);
        hostField.setEnabled(!busy);
        portField.setEnabled(!busy);
    }

    public String getUsername() {
        return usernameField.getText().trim();
    }

    public void setUsername(String username) {
        usernameField.setText(username);
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            LoginFrame frame = new LoginFrame();
            frame.setVisible(true);
        });
    }
}
