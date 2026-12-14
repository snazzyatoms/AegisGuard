package com.aegisguard.market;

import com.aegisguard.AegisGuard;
import com.aegisguard.config.AGConfig;
import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.economy.VaultHook;
import com.aegisguard.scheduler.AegisScheduler;
import com.aegisguard.territory.TerritoryLifeService;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.mockito.ArgumentMatchers.anyLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Outbid and cancel refunds pay the bidder, or land in Settlements when the
 * provider rejects the deposit (#111). Replaces the source-text
 * auctionOfflineRefundFixed contract.
 */
class PlotAuctionServiceTest {

    private AegisGuard plugin;
    private VaultHook vault;
    private TerritoryLifeService life;
    private PlotAuctionService auctions;
    private UUID bidderId;
    private OfflinePlayer bidder;
    private MockedStatic<Bukkit> bukkit;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        vault = mock(VaultHook.class);
        life = mock(TerritoryLifeService.class);
        bidderId = UUID.randomUUID();
        bidder = mock(OfflinePlayer.class);
        when(plugin.vault()).thenReturn(vault);
        when(plugin.territoryLife()).thenReturn(life);
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(() -> Bukkit.getOfflinePlayer(bidderId)).thenReturn(bidder);
        auctions = new PlotAuctionService(plugin);
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    @Test
    void outbidRefundPaidDirectlyDoesNotQueue() {
        when(vault.deposit(eq(bidder), eq(40.0))).thenReturn(true);

        assertTrue(auctions.refundBidder(bidderId, 40.0, "Outbid refund"));

        verify(vault, times(1)).deposit(bidder, 40.0);
        verify(life, never()).addSettlement(any(), anyDouble(), any());
        verify(life).queueNoticeKey(eq(bidderId), eq("auction_escrow_refunded"), any(), any());
    }

    @Test
    void outbidRefundRejectedByTheProviderIsQueuedOnce() {
        when(vault.deposit(any(OfflinePlayer.class), eq(40.0))).thenReturn(false);

        assertFalse(auctions.refundBidder(bidderId, 40.0, "Outbid refund"));

        verify(life, times(1)).addSettlement(bidderId, 40.0, "Outbid refund");
        verify(life).queueNoticeKey(eq(bidderId), eq("auction_escrow_queued"), any(), any());
        verify(life, never()).queueNoticeKey(eq(bidderId), eq("auction_escrow_refunded"), any(), any());
    }

    @Test
    void outbidRefundWithNoVaultIsQueued() {
        when(plugin.vault()).thenReturn(null);

        assertFalse(auctions.refundBidder(bidderId, 15.0, "Outbid refund"));

        verify(vault, never()).deposit(any(), anyDouble());
        verify(life, times(1)).addSettlement(bidderId, 15.0, "Outbid refund");
    }

    @Test
    void cancellingEscrowRefundsTheCurrentBidderOnce() {
        Plot plot = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Seller", "world", 0, 0, 16, 16);
        plot.setCurrentBid(25.0, bidderId);
        when(vault.deposit(eq(bidder), eq(25.0))).thenReturn(true);

        auctions.refundEscrow(plot, "Auction cancelled");

        verify(vault, times(1)).deposit(bidder, 25.0);
        verify(life, never()).addSettlement(any(), anyDouble(), any());
    }

    @Test
    void cancellingEscrowWhoseRefundIsRejectedQueuesOnce() {
        Plot plot = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Seller", "world", 0, 0, 16, 16);
        plot.setCurrentBid(25.0, bidderId);
        when(vault.deposit(any(OfflinePlayer.class), eq(25.0))).thenReturn(false);

        auctions.refundEscrow(plot, "Auction cancelled");

        verify(life, times(1)).addSettlement(bidderId, 25.0, "Auction cancelled");
    }

    @Test
    void tryLockIsReentrantForTheOwnerAndExclusiveAcrossThreads() throws Exception {
        UUID plotId = UUID.randomUUID();

        assertTrue(auctions.tryLockPlot(plotId));
        assertTrue(auctions.tryLockPlot(plotId), "the owning thread must re-enter the plot lock");

        auctions.unlockPlot(plotId);
        assertFalse(otherThreadAcquires(plotId), "one unlock must not drop a re-entrant hold");
        auctions.unlockPlot(plotId);
        assertTrue(otherThreadAcquires(plotId));
    }

    @Test
    void unlockFromAThreadThatDoesNotHoldTheLockDoesNotReleaseIt() throws Exception {
        UUID plotId = UUID.randomUUID();
        assertTrue(auctions.tryLockPlot(plotId));

        Thread stranger = new Thread(() -> auctions.unlockPlot(plotId));
        stranger.start();
        stranger.join();

        assertFalse(otherThreadAcquires(plotId), "a non-owner unlock must leave the lock held");
        auctions.unlockPlot(plotId);
        assertTrue(otherThreadAcquires(plotId));
    }

    @Test
    void clearAuctionReturnsImmediatelyWhenAnotherThreadHoldsTheLock() throws Exception {
        Plot plot = listedPlot(40.0);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            assertTrue(auctions.tryLockPlot(plot.getPlotId()));
            held.countDown();
            await(release);
            auctions.unlockPlot(plot.getPlotId());
        });
        holder.start();
        held.await();
        try {
            assertTimeoutPreemptively(Duration.ofMillis(50), () ->
                    assertFalse(auctions.clearAuction(plot, "Auction ended by plot transfer")));
        } finally {
            release.countDown();
            holder.join();
        }

        assertTrue(plot.isForAuction());
        assertEquals(40.0, plot.getCurrentBid());
        verify(vault, never()).deposit(any(), anyDouble());
    }

    @Test
    void cancellingAnAuctionRefundsTheBidderOnce() {
        Plot plot = listedPlot(30.0);
        when(vault.deposit(eq(bidder), eq(30.0))).thenReturn(true);

        assertTrue(auctions.cancelAuction(plot, true));
        assertTrue(auctions.cancelAuction(plot, true));

        verify(vault, times(1)).deposit(bidder, 30.0);
        assertFalse(plot.isForAuction());
        assertEquals(0.0, plot.getCurrentBid());
        assertNull(plot.getCurrentBidder());
    }

    @Test
    void deletingAPlotRefundsTheBidOnce() {
        Plot plot = listedPlot(30.0);
        when(vault.deposit(eq(bidder), eq(30.0))).thenReturn(true);

        auctions.refundEscrowForDeletion(plot, "Auction escrow after plot deletion");
        auctions.refundEscrowForDeletion(plot, "Auction escrow after plot deletion");

        verify(vault, times(1)).deposit(bidder, 30.0);
        assertEquals(0.0, plot.getCurrentBid());
        assertNull(plot.getCurrentBidder());
    }

    @Test
    void bidCommittedDuringDeletionIsRefundedViaDeletedPlots() throws Exception {
        Plot plot = listedPlot(10.0);
        UUID newBidder = UUID.randomUUID();
        OfflinePlayer newPlayer = mock(OfflinePlayer.class);
        bukkit.when(() -> Bukkit.getOfflinePlayer(newBidder)).thenReturn(newPlayer);
        when(vault.deposit(eq(newPlayer), eq(50.0))).thenReturn(true);
        IDataStore store = mock(IDataStore.class);
        when(plugin.store()).thenReturn(store);
        when(store.getPlotById(plot.getPlotId())).thenReturn(plot);
        AegisScheduler scheduler = mock(AegisScheduler.class);
        when(plugin.scheduler()).thenReturn(scheduler);
        when(scheduler.runGlobalLater(any(Runnable.class), anyLong()))
                .thenReturn(AegisScheduler.DispatchResult.ACCEPTED);

        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            assertTrue(auctions.tryLockPlot(plot.getPlotId()));
            held.countDown();
            await(release);
            auctions.unlockPlot(plot.getPlotId());
        });
        holder.start();
        held.await();
        try {
            assertTimeoutPreemptively(Duration.ofMillis(50), () ->
                    auctions.refundEscrowForDeletion(plot, "Auction escrow after plot deletion"));
            assertTrue(auctions.abortBidIfPlotDeleted(plot, newBidder, 50.0));
        } finally {
            release.countDown();
            holder.join();
        }

        verify(vault, times(1)).deposit(newPlayer, 50.0);
        verify(vault, never()).deposit(eq(bidder), anyDouble());
        assertEquals(10.0, plot.getCurrentBid());
        assertEquals(bidderId, plot.getCurrentBidder());
        verify(life).queueNoticeKey(eq(newBidder), eq("auction_escrow_refunded"), any(), any());
    }

    @Test
    void deletionRefundsOnTheFifthBusyAttemptWithoutSleeping() throws Exception {
        Plot plot = listedPlot(22.0);
        when(vault.deposit(eq(bidder), eq(22.0))).thenReturn(true);
        Logger logger = Logger.getLogger("auction-delete-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        List<String> warnings = new ArrayList<>();
        logger.addHandler(new Handler() {
            @Override public void publish(LogRecord record) { warnings.add(record.getMessage()); }
            @Override public void flush() {}
            @Override public void close() {}
        });
        when(plugin.getLogger()).thenReturn(logger);
        AegisScheduler scheduler = mock(AegisScheduler.class);
        when(plugin.scheduler()).thenReturn(scheduler);
        List<Runnable> retries = new ArrayList<>();
        when(scheduler.runGlobalLater(any(Runnable.class), anyLong())).thenAnswer(invocation -> {
            if (Long.valueOf(2L).equals(invocation.getArgument(1))) retries.add(invocation.getArgument(0));
            return AegisScheduler.DispatchResult.ACCEPTED;
        });

        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            assertTrue(auctions.tryLockPlot(plot.getPlotId()));
            held.countDown();
            await(release);
            auctions.unlockPlot(plot.getPlotId());
        });
        holder.start();
        held.await();
        try {
            long start = System.nanoTime();
            auctions.refundEscrowForDeletion(plot, "Auction escrow after plot deletion");
            for (int i = 0; i < 4; i++) retries.get(i).run();
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
            assertTrue(elapsedMs < 80, "deletion retries slept on the caller: " + elapsedMs + "ms");
        } finally {
            release.countDown();
            holder.join();
        }

        verify(vault, times(1)).deposit(bidder, 22.0);
        assertEquals(0.0, plot.getCurrentBid());
        assertTrue(warnings.stream().anyMatch(message -> message.contains("without the lock")));
    }

    @Test
    void settleRefundsAWinnerOverTheClaimLimitAndKeepsTheSeller() {
        Plot plot = listedPlot(80.0);
        plot.setAuctionEndTime(System.currentTimeMillis() - 1_000L);
        UUID seller = plot.getOwner();
        IDataStore store = mock(IDataStore.class);
        when(plugin.store()).thenReturn(store);
        when(store.getAllPlots()).thenReturn(List.of(plot));
        when(store.getPlots(bidderId)).thenReturn(List.of(
                new Plot(UUID.randomUUID(), bidderId, "Bidder", "world", 20, 20, 28, 28)));
        AGConfig cfg = mock(AGConfig.class);
        when(plugin.cfg()).thenReturn(cfg);
        World world = mock(World.class);
        bukkit.when(() -> Bukkit.getWorld("world")).thenReturn(world);
        when(cfg.getWorldMaxClaims(world)).thenReturn(1);
        when(vault.deposit(eq(bidder), eq(80.0))).thenReturn(true);

        assertEquals(1, auctions.settleExpired());

        verify(vault, times(1)).deposit(bidder, 80.0);
        verify(store, never()).changePlotOwner(any(), any(), any());
        assertEquals(seller, plot.getOwner());
        assertFalse(plot.isForAuction());
        assertEquals(0.0, plot.getCurrentBid());
        verify(life).queueNoticeKey(eq(bidderId), eq("max_claims_reached"), any(), any());
    }

    @Test
    void settleRebasesTheRefundRecordOntoTheWinner() {
        // #212 — an auction win is a purchase: the winner becomes the payer and
        // the basis caps at the seller's original claim price (200), not the bid.
        Plot plot = listedPlot(500.0);
        plot.setAuctionEndTime(System.currentTimeMillis() - 1_000L);
        UUID seller = plot.getOwner();
        plot.recordPurchase(200.0, "VAULT", seller);
        IDataStore store = mock(IDataStore.class);
        when(plugin.store()).thenReturn(store);
        when(store.getAllPlots()).thenReturn(List.of(plot));
        when(store.getPlots(bidderId)).thenReturn(List.of());
        AGConfig cfg = mock(AGConfig.class);
        when(plugin.cfg()).thenReturn(cfg);
        when(cfg.getWorldMaxClaims(any())).thenReturn(0);
        World world = mock(World.class);
        bukkit.when(() -> Bukkit.getWorld("world")).thenReturn(world);
        org.bukkit.configuration.file.YamlConfiguration raw =
                new org.bukkit.configuration.file.YamlConfiguration();
        raw.set("auction.owner_cut_percent", 0.0);
        raw.set("economy.refund_after_sale", "REBASE");
        when(plugin.getConfig()).thenReturn(raw);
        when(cfg.raw()).thenReturn(raw);

        assertEquals(1, auctions.settleExpired());

        verify(store).changePlotOwner(eq(plot), eq(bidderId), any());
        assertEquals(bidderId, plot.getPurchasePayer());
        assertEquals(200.0, plot.getPurchasePrice(), "basis caps at the seller's original price");
        assertEquals("VAULT", plot.getPurchaseCurrency());
    }

    @Test
    void settleWithNoPriorRecordLeavesNothingToRefund() {
        Plot plot = listedPlot(500.0);
        plot.setAuctionEndTime(System.currentTimeMillis() - 1_000L);
        IDataStore store = mock(IDataStore.class);
        when(plugin.store()).thenReturn(store);
        when(store.getAllPlots()).thenReturn(List.of(plot));
        when(store.getPlots(bidderId)).thenReturn(List.of());
        AGConfig cfg = mock(AGConfig.class);
        when(plugin.cfg()).thenReturn(cfg);
        when(cfg.getWorldMaxClaims(any())).thenReturn(0);
        World world = mock(World.class);
        bukkit.when(() -> Bukkit.getWorld("world")).thenReturn(world);
        org.bukkit.configuration.file.YamlConfiguration raw =
                new org.bukkit.configuration.file.YamlConfiguration();
        raw.set("auction.owner_cut_percent", 0.0);
        raw.set("economy.refund_after_sale", "REBASE");
        when(plugin.getConfig()).thenReturn(raw);
        when(cfg.raw()).thenReturn(raw);

        assertEquals(1, auctions.settleExpired());

        assertEquals(0.0, plot.getPurchasePrice());
        assertNull(plot.getPurchasePayer());
    }

    private Plot listedPlot(double bid) {
        Plot plot = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Seller", "world", 0, 0, 16, 16);
        plot.setForAuction(true);
        plot.setCurrentBid(bid, bidderId);
        plot.setAuctionEndTime(System.currentTimeMillis() + 86_400_000L);
        return plot;
    }

    private boolean otherThreadAcquires(UUID plotId) throws Exception {
        AtomicBoolean acquired = new AtomicBoolean(false);
        Thread other = new Thread(() -> {
            acquired.set(auctions.tryLockPlot(plotId));
            if (acquired.get()) auctions.unlockPlot(plotId);
        });
        other.start();
        other.join();
        return acquired.get();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }
}
