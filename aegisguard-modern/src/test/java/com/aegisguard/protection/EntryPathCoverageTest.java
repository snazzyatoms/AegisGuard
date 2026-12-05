package com.aegisguard.protection;

import org.bukkit.event.EventHandler;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reflection over the compiled listener, not source text. Removing an entry
 * adapter (walk, teleport, respawn, join, or vehicle) fails the build.
 */
class EntryPathCoverageTest {

    @Test
    void entryListenersStayRegistered() {
        Set<Class<?>> handled = new HashSet<>();
        for (Method method : ProtectionManager.class.getDeclaredMethods()) {
            if (method.getAnnotation(EventHandler.class) == null || method.getParameterCount() == 0) {
                continue;
            }
            handled.add(method.getParameterTypes()[0]);
        }
        assertTrue(handled.contains(PlayerMoveEvent.class), "walk-in entry");
        assertTrue(handled.contains(PlayerTeleportEvent.class), "teleport entry");
        assertTrue(handled.contains(PlayerRespawnEvent.class), "respawn entry");
        assertTrue(handled.contains(PlayerJoinEvent.class), "join entry");
        assertTrue(handled.contains(VehicleMoveEvent.class), "vehicle passenger entry");
    }
}
