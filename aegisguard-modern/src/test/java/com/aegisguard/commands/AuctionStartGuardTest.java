package com.aegisguard.commands;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.market.PlotAuctionService;
import com.aegisguard.util.EffectUtil;
import com.aegisguard.util.MessagesUtil;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.lang.reflect.Method;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #222 — {@code /ag auction start} must refund a bid stranded on the plot
 * (from a listing that never persisted) instead of silently overwriting it.
 */
class AuctionStartGuardTest {

    private AegisGuard plugin;
    private IDataStore store;
    private PlotAuctionService auctions;
    private MockedStatic<Bukkit> bukkit;
    private Plot plot;
    private Player owner;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        store = mock(IDataStore.class);
        auctions = mock(PlotAuctionService.class);
        when(plugin.store()).thenReturn(store);
        when(plugin.auctions()).thenReturn(auctions);
        when(plugin.msg()).thenReturn(mock(MessagesUtil.class));
        when(plugin.effects()).thenReturn(mock(EffectUtil.class));
        when(auctions.durationMillis()).thenReturn(86_400_000L);
        when(auctions.tryLockPlot(any())).thenReturn(true);

        bukkit = mockStatic(Bukkit.class);
        bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);

        UUID ownerId = UUID.randomUUID();
        plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 15, 15);

        World world = mock(World.class);
        when(world.getName()).thenReturn("world");
        owner = mock(Player.class);
        when(owner.getUniqueId()).thenReturn(ownerId);
        when(owner.getName()).thenReturn("Owner");
        when(owner.getLocation()).thenReturn(new Location(world, 8, 64, 8));
        when(store.getPlotAt(any(Location.class))).thenReturn(plot);
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    private void auctionStart(String... tail) throws Exception {
        MarketCommands commands = new MarketCommands(plugin);
        Method m = MarketCommands.class.getDeclaredMethod("handleAuctionStart", Player.class, String[].class);
        m.setAccessible(true);
        String[] args = new String[2 + tail.length];
        args[0] = "auction";
        args[1] = "start";
        System.arraycopy(tail, 0, args, 2, tail.length);
        m.invoke(commands, owner, args);
    }

    @Test
    void strandedBidIsRefundedBeforeRelisting() throws Exception {
        UUID stranded = UUID.randomUUID();
        plot.setCurrentBid(300.0, stranded);

        auctionStart("100");

        verify(auctions).refundBidder(eq(stranded), eq(300.0), eq("Recovered auction escrow"));
        assertTrue(plot.isForAuction());
        assertEquals(0.0, plot.getCurrentBid());
        assertNull(plot.getCurrentBidder());
    }

    @Test
    void cleanPlotListsWithoutRefund() throws Exception {
        auctionStart("100");

        verify(auctions, never()).refundBidder(any(), anyDouble(), anyString());
        assertTrue(plot.isForAuction());
        assertEquals(100.0, plot.getAuctionStartPrice());
        assertEquals(0, plot.getAuctionExtensions());
    }

    @Test
    void daysOutsideTheRangeDoNotList() throws Exception {
        clearInvocations(auctions);
        auctionStart("100", "30");

        assertFalse(plot.isForAuction());
        verify(auctions, never()).tryLockPlot(any());
    }

    @Test
    void explicitDaysSetTheEndInsideTheAllowedRange() throws Exception {
        long before = System.currentTimeMillis();
        auctionStart("100", "3");

        assertTrue(plot.isForAuction());
        long span = plot.getAuctionEndTime() - before;
        assertTrue(span >= 3L * 86_400_000L - 5_000L && span <= 3L * 86_400_000L + 5_000L);
    }

    @Test
    void openingBidBelowTheMinimumDoesNotList() throws Exception {
        clearInvocations(auctions);
        auctionStart("0.5");

        assertFalse(plot.isForAuction());
        verify(auctions, never()).tryLockPlot(any());
    }
}
