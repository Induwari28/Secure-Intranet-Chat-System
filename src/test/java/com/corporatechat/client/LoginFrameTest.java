package com.corporatechat.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.Test;

class LoginFrameTest {

    @Test
    void loginFrameInitializesAndSetsPropertiesCorrectly() {
        LoginFrame frame = new LoginFrame();
        try {
            assertNotNull(frame);
            assertEquals("Corporate Intranet Chat - Sign In", frame.getTitle());

            frame.setUsername("testuser");
            assertEquals("testuser", frame.getUsername());

            frame.showError("Test error");
            frame.showSuccess("Test success");
        } finally {
            frame.dispose();
        }
    }
}
