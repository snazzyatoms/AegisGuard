package com.aegisguard.protection;

import com.aegisguard.AegisGuard;
import com.aegisguard.config.AGConfig;
import com.aegisguard.data.Plot;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * Enter is offered first. A cancelled enter emits no leave, and a denial
 * emits nothing — the player is still standing in the plot they never left.
 */
class TransitionOrderingTest {

    private AegisGuard plugin;
    private ProtectionManager protection;
    private RecordingEvents events;
    private UUID ownerId;
    private Plot home;
    private Plot next;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        when(plugin.isAdmin(any())).thenReturn(false);
        when(plugin.isBypassing(any())).thenReturn(false);
        FileConfiguration raw = mock(FileConfiguration.class);
        when(raw.getStringList(anyString())).thenReturn(List.of());
        AGConfig cfg = mock(AGConfig.class);
        when(cfg.raw()).thenReturn(raw);
        when(plugin.cfg()).thenReturn(cfg);
        protection = new ProtectionManager(plugin);
        events = new RecordingEvents();
        protection.setTransitionEvents(events);
        ownerId = UUID.randomUUID();
        home = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 16, 16);
        next = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 32, 0, 48, 16);
    }

    @Test
    void allowedMoveFiresEnterThenLeave() {
        ProtectionManager.Transition transition = protection.guardTransition(player(ownerId), home, next);

        assertEquals(ProtectionManager.Transition.ALLOW, transition);
        assertEquals(List.of("enter", "leave"), events.order);
    }

    @Test
    void vetoedEnterEmitsNoLeave() {
        events.cancelEnter = true;

        ProtectionManager.Transition transition = protection.guardTransition(player(ownerId), home, next);

        assertEquals(ProtectionManager.Transition.DENY_VETOED, transition);
        assertEquals(List.of("enter"), events.order);
    }

    @Test
    void privatePlotDeniesWithNoEvents() {
        UUID strangerId = UUID.randomUUID();
        withServer(() -> {
            next.setFlag("entry", false);
            ProtectionManager.Transition transition = protection.guardTransition(player(strangerId), home, next);

            assertEquals(ProtectionManager.Transition.DENY_PRIVATE, transition);
            assertTrue(events.order.isEmpty());
        });
    }

    @Test
    void samePlotMoveEmitsNothing() {
        ProtectionManager.Transition transition = protection.guardTransition(player(ownerId), home, home);

        assertEquals(ProtectionManager.Transition.ALLOW, transition);
        assertTrue(events.order.isEmpty());
    }

    @Test
    void wildernessToPlotFiresEnterAndNoLeave() {
        ProtectionManager.Transition transition = protection.guardTransition(player(ownerId), null, home);

        assertEquals(ProtectionManager.Transition.ALLOW, transition);
        assertEquals(List.of("enter"), events.order);
    }

    @Test
    void plotToWildernessFiresLeaveOnly() {
        ProtectionManager.Transition transition = protection.guardTransition(player(ownerId), home, null);

        assertEquals(ProtectionManager.Transition.ALLOW, transition);
        assertEquals(List.of("leave"), events.order);
    }

    @Test
    void staffBypassEntersAPrivatePlotAndStillFiresEnterThenLeave() {
        when(plugin.isAdmin(any())).thenReturn(true);
        withServer(() -> {
            next.setFlag("entry", false);
            ProtectionManager.Transition transition =
                    protection.guardTransition(player(UUID.randomUUID()), home, next);

            assertEquals(ProtectionManager.Transition.ALLOW, transition);
            assertEquals(List.of("enter", "leave"), events.order);
        });
    }

    private void withServer(Runnable body) {
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getServer).thenReturn(null);
            bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
            body.run();
        }
    }

    private static Player player(UUID id) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        return player;
    }

    private static final class RecordingEvents implements ProtectionManager.TransitionEvents {
        private final List<String> order = new ArrayList<>();
        private boolean cancelEnter;

        @Override
        public boolean fireEnter(Player player, Plot to) {
            order.add("enter");
            return cancelEnter;
        }

        @Override
        public void fireLeave(Player player, Plot from) {
            order.add("leave");
        }
    }
}
