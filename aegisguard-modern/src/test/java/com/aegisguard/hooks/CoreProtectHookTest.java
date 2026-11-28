package com.aegisguard.hooks;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoreProtectHookTest {

    @Test
    void missingOrDisabledApiStaysInactive() {
        assertFalse(CoreProtectHook.bind(null, "#aegisguard").active());
        assertFalse(CoreProtectHook.bind(new Object(), "#aegisguard").active());

        StubApi disabled = new StubApi();
        disabled.enabled = false;
        assertFalse(CoreProtectHook.bind(disabled, "#aegisguard").active());

        StubApi old = new StubApi();
        old.version = 5;
        assertFalse(CoreProtectHook.bind(old, "#aegisguard").active());
    }

    @Test
    void currentApiBindsAndIgnoresALocationWithNoWorld() {
        StubApi api = new StubApi();
        BlockChangeLogger logger = CoreProtectHook.bind(api, "  #aegisguard  ");
        assertTrue(logger.active());
        logger.logChange(new Location(null, 1, 2, 3), null, null);
        assertTrue(api.calls.isEmpty(), "a location with no world must not be logged");
    }

    @Test
    void blockDataOverloadWinsOverStringOverload() throws Exception {
        Method chosen = CoreProtectHook.findLogMethod(BothOverloads.class, "logPlacement");
        assertEquals(BlockData.class, chosen.getParameterTypes()[3]);
        Method stringOnly = CoreProtectHook.findLogMethod(StringOnly.class, "logRemoval");
        assertEquals(String.class, stringOnly.getParameterTypes()[3]);
        assertTrue(CoreProtectHook.bind(new StringOnly(), "#aegisguard").active());
    }

    @Test
    void userFallsBackAndTruncates() {
        assertEquals("#aegisguard", CoreProtectHook.sanitizeUser("   "));
        assertEquals(32, CoreProtectHook.sanitizeUser("123456789012345678901234567890EXTRA").length());
    }

    public static final class StubApi {
        boolean enabled = true;
        int version = 10;
        final java.util.List<String> calls = new java.util.ArrayList<>();

        public boolean isEnabled() {
            return enabled;
        }

        public int APIVersion() {
            return version;
        }

        public boolean logRemoval(String user, Location location, Material type, BlockData data) {
            calls.add("removal");
            return true;
        }

        public boolean logPlacement(String user, Location location, Material type, BlockData data) {
            calls.add("placement");
            return true;
        }
    }

    public static final class BothOverloads {
        public boolean logPlacement(String user, Location location, Material type, String data) {
            return true;
        }

        public boolean logPlacement(String user, Location location, Material type, BlockData data) {
            return true;
        }

        public boolean logRemoval(String user, Location location, Material type, BlockData data) {
            return true;
        }

        public boolean isEnabled() {
            return true;
        }

        public int APIVersion() {
            return 10;
        }
    }

    public static final class StringOnly {
        public boolean isEnabled() {
            return true;
        }

        public int APIVersion() {
            return 9;
        }

        public boolean logRemoval(String user, Location location, Material type, String data) {
            return true;
        }

        public boolean logPlacement(String user, Location location, Material type, String data) {
            return true;
        }
    }
}
