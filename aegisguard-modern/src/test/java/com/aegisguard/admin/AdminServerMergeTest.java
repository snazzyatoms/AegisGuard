package com.aegisguard.admin;

import com.aegisguard.AegisGuard;
import com.aegisguard.beacon.BeaconService;
import com.aegisguard.claimblocks.ClaimBlockManager;
import com.aegisguard.config.AGConfig;
import com.aegisguard.data.MarketStall;
import com.aegisguard.data.Plot;
import com.aegisguard.gui.GUIManager;
import com.aegisguard.language.CodexEngine;
import com.aegisguard.scheduler.AegisScheduler;
import com.aegisguard.snapshots.SnapshotManager;
import com.aegisguard.territory.PlotDeletionService;
import com.aegisguard.territory.TerritoryLifeService;
import com.aegisguard.testkit.FakeDataStore;
import com.aegisguard.util.ConsoleMessages;
import com.aegisguard.util.MessagesUtil;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #209 — the staff server-zone merge must carry the absorbed zone's
 * TradeStalls and travel beacons to the survivor (the player-merge behaviour
 * #112 established), and restore them when the delete fails.
 */
class AdminServerMergeTest {

    private AegisGuard plugin;
    private FakeDataStore store;
    private BeaconService beacons;
    private AdminCommand admin;
    private MockedStatic<Bukkit> bukkit;

    private Player player;
    private Plot current;
    private Plot adjacent;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        store = new FakeDataStore();
        beacons = mock(BeaconService.class);
        MessagesUtil messages = mock(MessagesUtil.class);
        ConsoleMessages console = mock(ConsoleMessages.class);
        TerritoryLifeService territoryLife = mock(TerritoryLifeService.class);
        SnapshotManager snapshots = mock(SnapshotManager.class);
        AGConfig cfg = mock(AGConfig.class);
        YamlConfiguration raw = new YamlConfiguration();
        when(cfg.raw()).thenReturn(raw);
        AegisScheduler scheduler = mock(AegisScheduler.class);
        when(scheduler.runEntity(any(), any(Runnable.class), any())).thenAnswer(inv -> {
            inv.getArgument(1, Runnable.class).run();
            return null;
        });
        when(scheduler.runAsync(any(Runnable.class))).thenAnswer(inv -> {
            inv.getArgument(0, Runnable.class).run();
            return null;
        });

        when(plugin.store()).thenReturn(store);
        when(plugin.scheduler()).thenReturn(scheduler);
        when(plugin.msg()).thenReturn(messages);
        when(plugin.console()).thenReturn(console);
        when(plugin.cfg()).thenReturn(cfg);
        when(plugin.claimBlocks()).thenReturn(mock(ClaimBlockManager.class));
        when(plugin.beacons()).thenReturn(beacons);
        when(plugin.snapshots()).thenReturn(snapshots);
        when(plugin.territoryLife()).thenReturn(territoryLife);
        when(plugin.plotDeletion()).thenReturn(new PlotDeletionService(plugin));

        // GUIManager's static init touches Bukkit.getServer() — hold a static
        // mock for the whole fixture so instrumentation loads cleanly.
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
        bukkit.when(Bukkit::getItemFactory).thenReturn(mock(org.bukkit.inventory.ItemFactory.class));
        GUIManager gui = mock(GUIManager.class);
        when(gui.tr(any(Player.class), anyString(), anyString(), any()))
                .thenAnswer(inv -> inv.getArgument(2));
        when(plugin.gui()).thenReturn(gui);
        when(plugin.codex()).thenReturn(mock(CodexEngine.class));

        World world = mock(World.class);
        when(world.getName()).thenReturn("world");
        player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn("Admin");
        when(player.hasPermission("aegis.admin")).thenReturn(true);
        when(player.hasPermission("aegis.admin.access")).thenReturn(true);
        when(player.hasPermission("aegis.admin.merge")).thenReturn(true);
        when(player.getLocation()).thenReturn(new Location(world, 8, 64, 8));

        current = new Plot(UUID.randomUUID(), Plot.SERVER_OWNER_UUID, "Server",
                "world", 0, 0, 16, 16);
        adjacent = new Plot(UUID.randomUUID(), Plot.SERVER_OWNER_UUID, "Server",
                "world", 17, 0, 33, 16);
        store.addPlot(current);
        store.addPlot(adjacent);
        admin = new AdminCommand(plugin);
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    private MarketStall stewardStall() {
        return new MarketStall(UUID.randomUUID(), "Steward", "world",
                20, 64, 5, 20, 65, 5, "Steward's Stall", "East Wing", 1L);
    }

    private void runMerge() {
        admin.onCommand(player, mock(Command.class), "agadmin",
                new String[]{"merge", "east", "confirm"});
    }

    @Test
    void absorbedZoneStallLandsOnSurvivor() {
        MarketStall stall = stewardStall();
        adjacent.addStall(stall);

        runMerge();

        assertTrue(current.getStalls().contains(stall),
                "absorbed zone's stall should survive on the merged zone");
        assertTrue(adjacent.getStalls().isEmpty(),
                "absorbed zone should no longer hold the stall");
        assertTrue(store.removed().contains(adjacent.getPlotId()));
        assertTrue(store.saved().contains(current.getPlotId()),
                "survivor must be persisted so the carried stall survives restart");
    }

    @Test
    void absorbedZoneBeaconsAreReassignedNotRemoved() {
        UUID beaconId = UUID.randomUUID();
        when(beacons.reassignPlot(adjacent.getPlotId(), current.getPlotId()))
                .thenReturn(List.of(beaconId));

        runMerge();

        verify(beacons).reassignPlot(adjacent.getPlotId(), current.getPlotId());
        verify(beacons).save();
        verify(beacons, never()).removeForPlot(adjacent.getPlotId());
    }

    @Test
    void failedDeleteRestoresStallsAndBeacons() {
        MarketStall stall = stewardStall();
        adjacent.addStall(stall);
        UUID beaconId = UUID.randomUUID();
        when(beacons.reassignPlot(adjacent.getPlotId(), current.getPlotId()))
                .thenReturn(List.of(beaconId));
        // Force the durable delete to fail inside the merge transaction.
        FakeDataStore failing = new FakeDataStore() {
            @Override
            public void removePlot(UUID owner, UUID plotId) {
                throw new RuntimeException("disk full");
            }
        };
        failing.addPlot(current);
        failing.addPlot(adjacent);
        when(plugin.store()).thenReturn(failing);
        when(plugin.plotDeletion()).thenReturn(new PlotDeletionService(plugin));

        runMerge();

        assertTrue(adjacent.getStalls().contains(stall),
                "rolled-back merge should return the stall to the absorbed zone");
        assertFalse(current.getStalls().contains(stall));
        verify(beacons).moveBeacons(eq(List.of(beaconId)), eq(adjacent.getPlotId()));
        assertTrue(failing.getPlot(null, adjacent.getPlotId()) != null
                || !failing.removed().contains(adjacent.getPlotId()),
                "absorbed zone must remain listed after rollback");
    }
}
