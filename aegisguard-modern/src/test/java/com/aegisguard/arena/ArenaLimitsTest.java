package com.aegisguard.arena;

import com.aegisguard.AegisGuard;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.io.File;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * #188 — the {@code arena.limits.*} caps that shipped as dead config keys now
 * enforce: per-run roster clamp, global enabled-arena cap, and auto-disable
 * after consecutive infrastructure-fault starts.
 */
class ArenaLimitsTest {

    @TempDir
    File dataFolder;

    private AegisGuard plugin;
    private YamlConfiguration config;
    private ArenaService service;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        config = new YamlConfiguration();
        when(plugin.getDataFolder()).thenReturn(dataFolder);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getName()).thenReturn("AegisGuard");
        service = new ArenaService(plugin);
    }

    private ArenaDefinition validArena(String id) {
        ArenaDefinition def = service.createArena(id);
        def.setLobbyPlotId(UUID.randomUUID());
        def.setArenaPlotId(UUID.randomUUID());
        UUID world = UUID.randomUUID();
        def.setEntrySpawn(new ArenaSpawnPoint(world, "world", 0, 64, 0, 0, 0));
        def.setExitSpawn(new ArenaSpawnPoint(world, "world", 8, 64, 8, 0, 0));
        def.getMobSpawns().add(new ArenaSpawnPoint(world, "world", 4, 64, 4, 0, 0));
        def.getWaves().add(ArenaWaveSpec.wave("w1", 3, ArenaRarity.COMMON));
        def.revalidate(true);
        assertTrue(def.isConfigValid(), "fixture arena must validate: " + def.getConfigError());
        return def;
    }

    @Test
    void effectiveMaxPlayersClampsToGlobalCap() {
        ArenaDefinition def = validArena("clamp");
        def.setMaxPlayers(8);
        config.set("arena.limits.max_players_per_run", 5);
        assertEquals(5, service.effectiveMaxPlayers(def));
    }

    @Test
    void effectiveMaxPlayersZeroCapDisablesClamp() {
        ArenaDefinition def = validArena("nocap");
        def.setMaxPlayers(8);
        config.set("arena.limits.max_players_per_run", 0);
        assertEquals(8, service.effectiveMaxPlayers(def));
    }

    @Test
    void setArenaEnabledHonorsMaxActiveArenas() {
        config.set("arena.limits.max_active_arenas", 1);
        ArenaDefinition first = validArena("first");
        ArenaDefinition second = validArena("second");

        assertNull(service.setArenaEnabled("first", true));
        assertEquals("arena_max_arenas_reached", service.setArenaEnabled("second", true));
        assertTrue(first.isEnabled());
        assertFalse(second.isEnabled());

        // Re-enabling an already-enabled arena is a no-op, not a cap rejection.
        assertNull(service.setArenaEnabled("first", true));
    }

    @Test
    void noteStartOutcomeDisablesAfterFaultThreshold() {
        config.set("arena.limits.auto_disable_after_failures", 2);
        ArenaDefinition def = validArena("flaky");
        def.setEnabled(true);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of());

            service.noteStartOutcome(def, "arena_not_ready");
            assertTrue(def.isEnabled(), "first fault below threshold keeps arena enabled");

            service.noteStartOutcome(def, "arena_not_ready");
            assertFalse(def.isEnabled(), "second consecutive fault auto-disables the arena");
        }
    }

    @Test
    void noteStartOutcomeResetsOnSuccessAndPartyFaults() {
        config.set("arena.limits.auto_disable_after_failures", 2);
        ArenaDefinition def = validArena("steady");
        def.setEnabled(true);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of());

            service.noteStartOutcome(def, "arena_not_ready");
            // A party-caused failure (not an arena fault) resets the streak.
            service.noteStartOutcome(def, "arena_party_leader_only_start");
            service.noteStartOutcome(def, "arena_not_ready");
            assertTrue(def.isEnabled(), "streak reset by party fault");

            service.noteStartOutcome(def, null);
            service.noteStartOutcome(def, "arena_not_ready");
            assertTrue(def.isEnabled(), "streak reset by success");
        }
    }

    // ---------------------------------------------------------------
    // #200 — a pending instanced start is not a success: the async
    // continuation alone records the outcome, so consecutive failed
    // pastes must accumulate to the auto-disable threshold.
    // ---------------------------------------------------------------

    private Player pendingInstancedStartFixture(ArenaDefinition def) {
        def.setEnabled(true);
        // Instanced floor: schematic + recorded capture bounds.
        def.setPrimarySchematic("floor", "world", 0, 0, 0, 16, 16, 16);

        com.aegisguard.arena.ArenaSchematicService schematics =
                mock(com.aegisguard.arena.ArenaSchematicService.class);
        when(schematics.prepareInstance(any(), any()))
                .thenReturn(java.util.concurrent.CompletableFuture.completedFuture(false));
        when(plugin.arenaSchematics()).thenReturn(schematics);
        when(plugin.msg()).thenReturn(mock(com.aegisguard.util.MessagesUtil.class));
        com.aegisguard.scheduler.AegisScheduler scheduler =
                mock(com.aegisguard.scheduler.AegisScheduler.class);
        when(plugin.scheduler()).thenReturn(scheduler);
        when(scheduler.runEntity(any(), any(), any())).thenAnswer(inv -> {
            inv.<Runnable>getArgument(1).run();
            return com.aegisguard.scheduler.AegisScheduler.DispatchResult.ACCEPTED;
        });

        Player leader = mock(Player.class);
        when(leader.getUniqueId()).thenReturn(UUID.randomUUID());
        when(leader.isOnline()).thenReturn(true);
        return leader;
    }

    @Test
    void failedInstancePastesAccumulateToAutoDisable() {
        config.set("arena.limits.auto_disable_after_failures", 3);
        ArenaDefinition def = validArena("instanced");
        Player leader = pendingInstancedStartFixture(def);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of());
            bukkit.when(() -> Bukkit.getPlayer(org.mockito.ArgumentMatchers.any(UUID.class)))
                    .thenReturn(leader);
            for (int i = 0; i < 3; i++) {
                assertNull(service.tryStart(leader, "instanced", null),
                        "an in-flight instanced start still returns null to callers");
            }
            // Without the pending marker each tryStart would have cleared the
            // streak as a "success" before the failed paste bumped it to 1.
            assertFalse(def.isEnabled(),
                    "consecutive failed pastes must accumulate and disable the arena");
        }
    }

    @Test
    void pendingInstancedStartDoesNotClearStreak() {
        config.set("arena.limits.auto_disable_after_failures", 2);
        ArenaDefinition def = validArena("instancedx");
        Player leader = pendingInstancedStartFixture(def);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of());
            bukkit.when(() -> Bukkit.getPlayer(org.mockito.ArgumentMatchers.any(UUID.class)))
                    .thenReturn(leader);
            service.noteStartOutcome(def, "arena_not_ready"); // streak = 1
            assertNull(service.tryStart(leader, "instancedx", null));
            // streak hits 2 only because pending did not reset it first.
            assertFalse(def.isEnabled(), "pending start must not reset the failure streak");
        }
    }

    @Test
    void mainWorldOnlyFailCarriesWorldToken() {
        // #201 — arena_main_world_only's pack text is "...built in {WORLD}.";
        // the fail path must supply WORLD or players read the raw token.
        config.set("arena.main_world", "arenavoid");
        validArena("worldgate");
        org.bukkit.World offworld = mock(org.bukkit.World.class);
        when(offworld.getName()).thenReturn("world_nether");
        Player p = mock(Player.class);
        when(p.getLocation()).thenReturn(new org.bukkit.Location(offworld, 0, 64, 0));

        assertEquals("arena_main_world_only",
                service.addFloorVariant(p, "worldgate", "v2", 1));
        assertEquals("arenavoid", service.takeFailVars().get("WORLD"));
    }
}
