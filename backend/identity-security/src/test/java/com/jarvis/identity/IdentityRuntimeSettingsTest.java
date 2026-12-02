package com.jarvis.identity;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class IdentityRuntimeSettingsTest {
    @Test
    void acceptsOnlyExplicitFoundationLoopback() {
        IdentityRuntimeSettings settings = IdentityRuntimeSettings.from("local-foundation", "127.0.0.1");
        assertEquals(IdentityRuntimeSettings.Mode.LOCAL_FOUNDATION, settings.mode());
        assertEquals("127.0.0.1", settings.address().getHostAddress());
    }

    @Test
    void rejectsMissingOrUnsupportedModeAndBinding() {
        assertThrows(IllegalStateException.class, () -> IdentityRuntimeSettings.from(null, "127.0.0.1"));
        assertThrows(IllegalStateException.class, () -> IdentityRuntimeSettings.from("", "127.0.0.1"));
        assertThrows(IllegalStateException.class,
                () -> IdentityRuntimeSettings.from("local-authenticated", "127.0.0.1"));
        assertThrows(IllegalStateException.class, () -> IdentityRuntimeSettings.from("local-foundation", null));
        assertThrows(IllegalStateException.class,
                () -> IdentityRuntimeSettings.from("local-foundation", "0.0.0.0"));
        assertThrows(IllegalStateException.class, () -> IdentityRuntimeSettings.from("local-foundation", "::1"));
    }
}
