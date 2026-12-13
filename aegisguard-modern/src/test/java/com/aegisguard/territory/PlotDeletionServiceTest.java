package com.aegisguard.territory;

import com.aegisguard.AegisGuard;
import com.aegisguard.claimblocks.ClaimBlockManager;
import com.aegisguard.config.AGConfig;
import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.scheduler.AegisScheduler;
import com.aegisguard.territory.PlotDeletionService.DeletionReason;
import com.aegisguard.territory.PlotDeletionService.Result;
import com.aegisguard.util.ConsoleMessages;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #127 — every deletion path routes through {@link PlotDeletionService}: one
 * call into the store, contained failures, and the reason table deciding
 * post-steps.
 */
class PlotDeletionServiceTest {

    private AegisGuard plugin;
    private IDataStore store;
    private AegisScheduler scheduler;
    private ConsoleMessages console;
    private ClaimBlockManager claimBlocks;
    private YamlConfiguration config;
    private PlotDeletionService service;

    private UUID owner;
    private Plot plot;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        store = mock(IDataStore.class);
        scheduler = mock(AegisScheduler.class);
        console = mock(ConsoleMessages.class);
        claimBlocks = mock(ClaimBlockManager.class);
        AGConfig cfg = mock(AGConfig.class);
        config = new YamlConfiguration();
        config.set("claim_blocks.enabled", true);
        when(cfg.raw()).thenReturn(config);
        when(plugin.store()).thenReturn(store);
        when(plugin.scheduler()).thenReturn(scheduler);
        when(plugin.console()).thenReturn(console);
        when(plugin.cfg()).thenReturn(cfg);
        when(plugin.claimBlocks()).thenReturn(claimBlocks);
        org.mockito.Mockito.doAnswer(inv -> {
            Runnable afterDelete = inv.getArgument(2);
            if (afterDelete != null) afterDelete.run();
            return null;
        }).when(store).removePlot(any(), any(), any(Runnable.class));
        service = new PlotDeletionService(plugin);

        owner = UUID.randomUUID();
        plot = new Plot(UUID.randomUUID(), owner, "Owner", "world", 0, 0, 16, 16);
    }

    @Test
    void deleteCallsStoreRemoveOnceWithOwnerAndIdForEveryReason() {
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            for (DeletionReason reason : DeletionReason.values()) {
                reset(store);
                Result result = service.delete(plot, reason, owner);
                assertTrue(result.removed(), reason + " should remove");
                verify(store, times(1)).removePlot(eq(owner), eq(plot.getPlotId()), any());
            }
        }
    }

    @Test
    void storeExceptionIsContainedAndReported() {
        RuntimeException boom = new RuntimeException("yml write failed");
        doThrow(boom).when(store).removePlot(any(), any(), any());
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            Result result = service.delete(plot, DeletionReason.STAFF, owner);
            assertFalse(result.removed());
            assertSame(boom, result.error());
        }
        verify(console, times(1)).plain(eq("log_plot_delete_failed"), anyString(),
                any(String[].class));
    }

    @Test
    void unclaimInvalidatesOwnerClaimBlocksAndOtherReasonsDoNot() {
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            service.delete(plot, DeletionReason.UNCLAIM, owner);
            verify(claimBlocks, times(1)).invalidateOwnerCache(owner);
            reset(claimBlocks);
            for (DeletionReason reason : DeletionReason.values()) {
                if (reason == DeletionReason.UNCLAIM) continue;
                service.delete(plot, reason, owner);
            }
            verify(claimBlocks, never()).invalidateOwnerCache(any());
        }
    }

    @Test
    void serverZoneUnclaimNeverInvalidatesClaimBlocks() {
        Plot zone = new Plot(UUID.randomUUID(), Plot.SERVER_OWNER_UUID, "Server", "world", 0, 0, 16, 16);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            service.delete(zone, DeletionReason.UNCLAIM, owner);
            verify(claimBlocks, never()).invalidateOwnerCache(any());
        }
    }

    @Test
    void offTickThreadHopsToGlobalRegion() {
        List<Runnable> hopped = new ArrayList<>();
        when(scheduler.isAccepting()).thenReturn(true);
        when(scheduler.isFolia()).thenReturn(false);
        when(scheduler.runGlobal(any())).thenAnswer(inv -> {
            hopped.add(inv.getArgument(0));
            return null;
        });
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(false);
            Result result = service.delete(plot, DeletionReason.UPKEEP, null);
            assertTrue(result.removed(), "hop reports optimistically");
            assertNull(result.error());
            assertEquals(1, hopped.size(), "delete must hop to the global region");
            verify(store, never()).removePlot(any(), any(), any());
            hopped.get(0).run();
            verify(store, times(1)).removePlot(eq(owner), eq(plot.getPlotId()), any());
        }
    }

    @Test
    void deleteAllOwnedByRemovesEveryPlotOfTheOwnerAndNoOthers() {
        UUID stranger = UUID.randomUUID();
        Plot mine1 = new Plot(UUID.randomUUID(), owner, "Owner", "world", 0, 0, 16, 16);
        Plot mine2 = new Plot(UUID.randomUUID(), owner, "Owner", "world", 32, 32, 48, 48);
        Plot theirs = new Plot(UUID.randomUUID(), stranger, "Other", "world", 64, 64, 80, 80);
        when(store.getAllPlots()).thenReturn(List.of(mine1, mine2, theirs));
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            int removed = service.deleteAllOwnedBy(owner, DeletionReason.BAN_WIPE, null);
            assertEquals(2, removed);
            verify(store).removePlot(eq(owner), eq(mine1.getPlotId()), any());
            verify(store).removePlot(eq(owner), eq(mine2.getPlotId()), any());
            verify(store, never()).removePlot(eq(stranger), any(), any());
        }
    }

    // ---------------------------------------------------------------
    // #199 — deleting a group plot frees the group's link
    // ---------------------------------------------------------------

    @Test
    void deletingAGroupPlotDetachesTheGroupLink() {
        com.aegisguard.groups.GroupManager groupManager = mock(com.aegisguard.groups.GroupManager.class);
        when(plugin.groups()).thenReturn(groupManager);
        UUID groupId = UUID.randomUUID();
        plot.setGroupPlot(true);
        plot.setGroupId(groupId);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            for (DeletionReason reason : DeletionReason.values()) {
                reset(groupManager);
                assertTrue(service.delete(plot, reason, owner).removed(), reason + " should remove");
                verify(groupManager, times(1)).detachPlot(groupId, plot.getPlotId());
            }
        }
    }

    @Test
    void unacknowledgedDeleteKeepsTheGroupLink() {
        // The store never runs the durable-delete callback (queued write lost)
        // — the link must stay so the group and the still-present row match.
        com.aegisguard.groups.GroupManager groupManager = mock(com.aegisguard.groups.GroupManager.class);
        when(plugin.groups()).thenReturn(groupManager);
        plot.setGroupPlot(true);
        plot.setGroupId(UUID.randomUUID());
        org.mockito.Mockito.doAnswer(inv -> null)
                .when(store).removePlot(any(), any(), any(Runnable.class));
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            assertTrue(service.delete(plot, DeletionReason.UNCLAIM, owner).removed());
        }
        verify(groupManager, never()).detachPlot(any(), any());
    }

    @Test
    void deletingAPlainPlotNeverTouchesGroups() {
        com.aegisguard.groups.GroupManager groupManager = mock(com.aegisguard.groups.GroupManager.class);
        when(plugin.groups()).thenReturn(groupManager);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            assertTrue(service.delete(plot, DeletionReason.UNCLAIM, owner).removed());
        }
        verify(groupManager, never()).detachPlot(any(), any());
    }

    // ---------------------------------------------------------------
    // #188 — economy.refund_on_unclaim / refund_percent
    // ---------------------------------------------------------------

    private TerritoryLifeService stubTerritoryLife() {
        TerritoryLifeService life = mock(TerritoryLifeService.class);
        when(plugin.territoryLife()).thenReturn(life);
        return life;
    }

    @Test
    void unclaimRefundsRecordedPurchaseThroughSettlements() {
        TerritoryLifeService life = stubTerritoryLife();
        plot.recordPurchase(200.0, "VAULT");
        config.set("economy.refund_on_unclaim", true);
        config.set("economy.refund_percent", 50.0);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            Result result = service.delete(plot, DeletionReason.UNCLAIM, owner);
            assertTrue(result.removed());
        }
        verify(life).addSettlement(eq(owner), eq(100.0), eq("Unclaim refund"));
        verify(life).queueNoticeKey(eq(owner), eq("unclaim_refund_paid"), anyString(), any());
    }

    @Test
    void staffDeleteDoesNotRefund() {
        TerritoryLifeService life = stubTerritoryLife();
        plot.recordPurchase(200.0, "VAULT");
        config.set("economy.refund_on_unclaim", true);
        config.set("economy.refund_percent", 50.0);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            assertTrue(service.delete(plot, DeletionReason.STAFF, owner).removed());
        }
        verify(life, never()).addSettlement(any(), anyDouble(), anyString());
        verify(claimBlocks, never()).adjustAvailableBlocks(any(), anyLong());
    }

    @Test
    void staffInitiatedUnclaimPaysNoOwnerRefund() {
        TerritoryLifeService life = stubTerritoryLife();
        plot.recordPurchase(200.0, "VAULT");
        config.set("economy.refund_on_unclaim", true);
        config.set("economy.refund_percent", 50.0);
        UUID staff = UUID.randomUUID();
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            assertTrue(service.delete(plot, DeletionReason.UNCLAIM, staff).removed());
        }
        verify(life, never()).addSettlement(any(), anyDouble(), anyString());
        verify(life, never()).queueNoticeKey(any(), eq("unclaim_refund_paid"), anyString(), any());
    }

    @Test
    void claimBlocksPurchaseNeverRefunds() {
        // The freed land already returns 100% of the blocks — any extra credit mints (#198).
        stubTerritoryLife();
        plot.recordPurchase(200.0, "CLAIM_BLOCKS");
        config.set("economy.refund_on_unclaim", true);
        config.set("economy.refund_percent", 50.0);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            assertTrue(service.delete(plot, DeletionReason.UNCLAIM, owner).removed());
        }
        verify(claimBlocks, never()).adjustAvailableBlocks(any(), anyLong());
        verify(claimBlocks, never()).addBonus(any(), anyLong());
    }

    @Test
    void claimBlocksUnclaimLeavesLedgerExactlyWhereItStarted(@TempDir java.io.File dir) {
        // Real ledger (not a mock): deleting the plot returns the used area —
        // nothing more. Any refund on top would mint blocks (#198).
        when(plugin.cfg().getClaimBlocksStarterAmount()).thenReturn(1_000L);
        when(plugin.getDataFolder()).thenReturn(dir);
        ClaimBlockManager ledger = new ClaimBlockManager(plugin);
        when(plugin.claimBlocks()).thenReturn(ledger);

        List<Plot> live = new ArrayList<>();
        when(store.getPlots(owner)).thenAnswer(inv -> new ArrayList<>(live));
        org.mockito.Mockito.doAnswer(inv -> {
            live.removeIf(pl -> pl.getPlotId().equals(inv.getArgument(1)));
            return null;
        }).when(store).removePlot(any(), any(), any());

        long before = ledger.getAvailableBlocks(owner);
        live.add(plot); // the "claim": available drops by the plot's area
        stubTerritoryLife();
        plot.recordPurchase(200.0, "CLAIM_BLOCKS");
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            assertTrue(service.delete(plot, DeletionReason.UNCLAIM, owner).removed());
        }
        assertEquals(before, ledger.getAvailableBlocks(owner),
                "unclaim must restore exactly the used area, never refund on top");
    }

    @Test
    void refundDisabledOrNoPricePaysNothing() {
        TerritoryLifeService life = stubTerritoryLife();
        plot.recordPurchase(200.0, "VAULT");
        config.set("economy.refund_on_unclaim", false);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            assertTrue(service.delete(plot, DeletionReason.UNCLAIM, owner).removed());
        }
        // Legacy plot with no recorded price — nothing to refund.
        Plot legacy = new Plot(UUID.randomUUID(), owner, "Owner", "world", 32, 32, 48, 48);
        config.set("economy.refund_on_unclaim", true);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            assertTrue(service.delete(legacy, DeletionReason.UNCLAIM, owner).removed());
        }
        verify(life, never()).addSettlement(any(), anyDouble(), anyString());
        verify(claimBlocks, never()).adjustAvailableBlocks(any(), anyLong());
    }

    // ---------------------------------------------------------------
    // #212 — the refund belongs to whoever paid, not whoever owns
    // ---------------------------------------------------------------

    @Test
    void unclaimByANonPayerOwnerRefundsNobody() {
        // Gifted plot: the record stays bound to the giver, so the new owner
        // unclaiming must not collect the giver's refund.
        TerritoryLifeService life = stubTerritoryLife();
        UUID giver = UUID.randomUUID();
        plot.recordPurchase(200.0, "VAULT", giver);
        config.set("economy.refund_on_unclaim", true);
        config.set("economy.refund_percent", 50.0);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            assertTrue(service.delete(plot, DeletionReason.UNCLAIM, owner).removed());
        }
        verify(life, never()).addSettlement(any(), anyDouble(), anyString());
        verify(life, never()).queueNoticeKey(any(), eq("unclaim_refund_paid"), anyString(), any());
    }

    @Test
    void unboundLegacyRecordRefundsNobody() {
        TerritoryLifeService life = stubTerritoryLife();
        plot.restorePurchaseRecord(new Plot.PurchaseRecord(200.0, "VAULT", null));
        config.set("economy.refund_on_unclaim", true);
        config.set("economy.refund_percent", 50.0);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            assertTrue(service.delete(plot, DeletionReason.UNCLAIM, owner).removed());
        }
        verify(life, never()).addSettlement(any(), anyDouble(), anyString());
    }

    @Test
    void refundPercentAboveOneHundredCannotMint() {
        // A misconfigured 500% must clamp at 100 — never pay out more than paid in.
        TerritoryLifeService life = stubTerritoryLife();
        plot.recordPurchase(200.0, "VAULT", owner);
        config.set("economy.refund_on_unclaim", true);
        config.set("economy.refund_percent", 500.0);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            assertTrue(service.delete(plot, DeletionReason.UNCLAIM, owner).removed());
        }
        verify(life).addSettlement(eq(owner), eq(200.0), eq("Unclaim refund"));
    }

    @Test
    void aliceToBobWorkedExample() {
        // Alice buys a claim for 200, sells it to Bob for 500, Bob unclaims:
        // Bob gets 50% of the capped basis (200) = 100; Alice gets nothing.
        TerritoryLifeService life = stubTerritoryLife();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        Plot sold = new Plot(UUID.randomUUID(), bob, "Bob", "world", 0, 0, 16, 16);
        sold.recordPurchase(200.0, "VAULT", alice);            // Alice's original purchase
        com.aegisguard.economy.PurchaseRebase.afterSale(plugin, sold, bob, 500.0,
                new Plot.PurchaseRecord(200.0, "VAULT", alice));
        assertEquals(bob, sold.getPurchasePayer());
        assertEquals(200.0, sold.getPurchasePrice(), "re-sale caps at Alice's original price");

        config.set("economy.refund_on_unclaim", true);
        config.set("economy.refund_percent", 50.0);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            assertTrue(service.delete(sold, DeletionReason.UNCLAIM, bob).removed());
        }
        verify(life).addSettlement(eq(bob), eq(100.0), eq("Unclaim refund"));
        verify(life, never()).addSettlement(eq(alice), anyDouble(), anyString());
    }
}
