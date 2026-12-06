package com.aegisguard.territory;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.data.Zone;
import com.aegisguard.economy.VaultHook;
import com.aegisguard.market.PlotAuctionService;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.nio.file.Files;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * One call settles the auction bid, the rental deposit, and zone renters.
 * A lock held elsewhere returns BUSY and leaves every one of those alone.
 */
class PlotEscrowTest {

    private AegisGuard plugin;
    private VaultHook vault;
    private PlotAuctionService auctions;
    private TerritoryLifeService life;
    private PlotEscrow escrow;
    private MockedStatic<Bukkit> bukkit;

    @BeforeEach
    void setUp() throws Exception {
        plugin = mock(AegisGuard.class);
        vault = mock(VaultHook.class);
        when(plugin.vault()).thenReturn(vault);
        when(plugin.getDataFolder()).thenReturn(Files.createTempDirectory("ag-escrow").toFile());
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getPluginManager).thenReturn(mock(PluginManager.class));
        bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
        bukkit.when(() -> Bukkit.getOfflinePlayer(any(UUID.class))).thenAnswer(invocation -> {
            OfflinePlayer player = mock(OfflinePlayer.class);
            when(player.getUniqueId()).thenReturn(invocation.getArgument(0));
            return player;
        });
        auctions = new PlotAuctionService(plugin);
        when(plugin.auctions()).thenReturn(auctions);
        life = spy(new TerritoryLifeService(plugin));
        when(plugin.territoryLife()).thenReturn(life);
        when(vault.deposit(any(OfflinePlayer.class), anyDouble())).thenReturn(true);
        escrow = new PlotEscrow(plugin);
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    @Test
    void settleClearsTheAuctionRefundsTheRenterAndEvictsZoneRenters() throws Exception {
        Plot plot = plotWithEscrow();
        UUID bidder = plot.getCurrentBidder();
        Zone zone = plot.getZones().get(0);
        doAnswer(invocation -> {
            AtomicBoolean acquired = new AtomicBoolean(true);
            Thread other = new Thread(() -> {
                acquired.set(auctions.tryLockPlot(plot.getPlotId()));
                if (acquired.get()) auctions.unlockPlot(plot.getPlotId());
            });
            other.start();
            other.join();
            assertFalse(acquired.get(), "tenant settlement must run while the plot lock is held");
            return invocation.callRealMethod();
        }).when(life).settleTenants(any(), any());

        PlotEscrow.Result result = escrow.settleBeforeOwnershipChange(
                plot, plot.getOwner(), "Auction ended by plot transfer");

        assertEquals(PlotEscrow.Result.SETTLED, result);
        assertFalse(plot.isForAuction());
        assertEquals(0.0, plot.getCurrentBid());
        assertNull(plot.getCurrentBidder());
        assertNull(plot.getCurrentRenter());
        assertNull(life.contract(plot.getPlotId()));
        assertFalse(zone.isRented());
        assertEquals(0.0, zone.getHeldDeposit());
        verify(vault, times(1)).deposit(any(OfflinePlayer.class), eq(40.0));
        verify(vault, times(1)).deposit(any(OfflinePlayer.class), eq(25.0));
        verify(vault, times(1)).deposit(any(OfflinePlayer.class), eq(15.0));
        assertTrue(life.settlementsFor(bidder).isEmpty());
    }

    @Test
    void settleReturnsBusyAndMutatesNothingWhenThePlotLockIsHeld() throws Exception {
        Plot plot = plotWithEscrow();
        UUID bidder = plot.getCurrentBidder();
        UUID renter = plot.getCurrentRenter();
        Zone zone = plot.getZones().get(0);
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
        PlotEscrow.Result result;
        try {
            result = escrow.settleBeforeOwnershipChange(
                    plot, plot.getOwner(), "Auction ended by plot transfer");
        } finally {
            release.countDown();
            holder.join();
        }

        assertEquals(PlotEscrow.Result.BUSY, result);
        assertTrue(plot.isForAuction());
        assertEquals(40.0, plot.getCurrentBid());
        assertEquals(bidder, plot.getCurrentBidder());
        assertEquals(renter, plot.getCurrentRenter());
        assertEquals(renter, life.contract(plot.getPlotId()).renterId());
        assertEquals(25.0, life.contract(plot.getPlotId()).deposit());
        assertTrue(zone.isRented());
        assertEquals(15.0, zone.getHeldDeposit());
        verify(vault, never()).deposit(any(), anyDouble());
        verify(life, never()).settleTenants(any(), any());
    }

    private Plot plotWithEscrow() {
        UUID owner = UUID.randomUUID();
        UUID bidder = UUID.randomUUID();
        UUID renter = UUID.randomUUID();
        UUID zoneRenter = UUID.randomUUID();
        Plot plot = new Plot(UUID.randomUUID(), owner, "Seller", "world", 0, 0, 16, 16);
        plot.setForAuction(true);
        plot.setCurrentBid(40.0, bidder);
        plot.setAuctionEndTime(System.currentTimeMillis() + 86_400_000L);
        plot.setRenter(renter, System.currentTimeMillis() + 86_400_000L);
        life.activateContract(plot.getPlotId(), owner, renter,
                new TerritoryLifeService.RentalOffer(10.0, 25.0, 7),
                System.currentTimeMillis() + 86_400_000L);
        Zone zone = new Zone(plot, "Shop", 0, 0, 0, 4, 4, 4);
        zone.rentTo(zoneRenter, 86_400_000L, 15.0);
        plot.addZone(zone);
        return plot;
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }
}
