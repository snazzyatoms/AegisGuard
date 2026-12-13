package com.aegisguard.selection;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.gui.GUIManager;
import com.aegisguard.util.MessagesUtil;
import com.aegisguard.snapshots.ClaimSnapshot;
import com.aegisguard.snapshots.SnapshotManager;
import com.aegisguard.territory.PlotDeletionService;
import com.aegisguard.territory.PlotDeletionService.DeletionReason;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #208 — {@code /ag unclaim} is a two-step confirm: the first call arms a
 * pending entry and deletes nothing; {@code confirm} deletes only for a
 * matching, unexpired entry, after writing a PRE_DELETE snapshot.
 */
class SelectionServiceUnclaimTest {

    private AegisGuard plugin;
    private IDataStore store;
    private PlotDeletionService deletion;
    private MessagesUtil messages;
    private GUIManager gui;
    private SnapshotManager snapshots;
    private SelectionService service;
    private MockedStatic<Bukkit> bukkit;

    private UUID owner;
    private Player player;
    private Plot plot;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        store = mock(IDataStore.class);
        deletion = mock(PlotDeletionService.class);
        messages = mock(MessagesUtil.class);
        snapshots = mock(SnapshotManager.class);
        when(plugin.store()).thenReturn(store);
        when(plugin.plotDeletion()).thenReturn(deletion);
        when(plugin.msg()).thenReturn(messages);
        when(plugin.snapshots()).thenReturn(snapshots);
        when(plugin.getSnapshotManager()).thenReturn(snapshots);
        // The durable write acknowledges inline in tests.
        when(snapshots.createSnapshotDurableAsync(any(), any(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(null));
        // GUIManager's static init touches Bukkit.getServer() — hold a static
        // mock for the whole fixture so instrumentation loads cleanly.
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getItemFactory).thenReturn(mock(org.bukkit.inventory.ItemFactory.class));
        gui = mock(GUIManager.class);
        when(gui.tr(any(Player.class), anyString(), anyString(), any()))
                .thenAnswer(inv -> inv.getArgument(2));
        when(plugin.gui()).thenReturn(gui);
        service = new SelectionService(plugin);

        owner = UUID.randomUUID();
        player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(owner);
        World world = mock(World.class);
        when(player.getLocation()).thenReturn(new Location(world, 8, 64, 8));
        plot = new Plot(UUID.randomUUID(), owner, "Owner", "world", 0, 0, 16, 16);
        when(store.getPlotAt(any(Location.class))).thenReturn(plot);
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    @Test
    void firstUnclaimArmsAndDeletesNothing() {
        service.unclaimHere(player);

        verify(deletion, never()).delete(any(), any(), any());
        verify(snapshots, never()).createSnapshotDurableAsync(any(), any(), any(), any());
        verify(messages, never()).send(player, "plot_unclaimed");
        verify(player).sendMessage(anyString());
    }

    @Test
    void confirmWithinWindowDeletesAndSnapshotsOnce() {
        service.unclaimHere(player);
        service.unclaimHere(player, true);

        verify(deletion, times(1)).delete(plot, DeletionReason.UNCLAIM, owner);
        ArgumentCaptor<ClaimSnapshot.SnapshotType> type =
                ArgumentCaptor.forClass(ClaimSnapshot.SnapshotType.class);
        verify(snapshots, times(1)).createSnapshotDurableAsync(eq(plot), type.capture(),
                eq("Before unclaim"), eq(owner));
        assertEquals(ClaimSnapshot.SnapshotType.PRE_DELETE, type.getValue());
        verify(messages, times(1)).send(player, "plot_unclaimed");
    }

    @Test
    void confirmWithoutPendingIsRefused() {
        service.unclaimHere(player, true);

        verify(deletion, never()).delete(any(), any(), any());
        verify(snapshots, never()).createSnapshotDurableAsync(any(), any(), any(), any());
        verify(messages, times(1)).send(player, "unclaim_confirm_expired");
    }

    @Test
    void confirmAfterPendingConsumedIsRefused() {
        service.unclaimHere(player);
        service.unclaimHere(player, true);
        service.unclaimHere(player, true);

        verify(deletion, times(1)).delete(any(), any(), any());
        verify(snapshots, times(1)).createSnapshotDurableAsync(any(), any(), any(), any());
        verify(messages, times(1)).send(player, "unclaim_confirm_expired");
    }

    @Test
    void failedSnapshotPersistSkipsDelete() {
        when(snapshots.createSnapshotDurableAsync(any(), any(), any(), any()))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("disk full")));

        service.unclaimHere(player);
        service.unclaimHere(player, true);

        verify(deletion, never()).delete(any(), any(), any());
        verify(messages, times(1)).send(player, "error_generic");
        verify(messages, never()).send(player, "plot_unclaimed");
    }

    @Test
    void nonOwnerIsStillDenied() {
        UUID stranger = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(stranger);
        when(player.hasPermission(anyString())).thenReturn(false);

        service.unclaimHere(player);
        service.unclaimHere(player, true);

        verify(deletion, never()).delete(any(), any(), any());
        verify(snapshots, never()).createSnapshotDurableAsync(any(), any(), any(), any());
        verify(messages, times(2)).send(player, "no_permission");
    }

    @Test
    void unclaimedOutsidePlotStillShortCircuits() {
        when(store.getPlotAt(any(Location.class))).thenReturn(null);

        service.unclaimHere(player);
        service.unclaimHere(player, true);

        verify(deletion, never()).delete(any(), any(), any());
        verify(messages, times(2)).send(player, "unstuck_not_in_plot");
    }
}
