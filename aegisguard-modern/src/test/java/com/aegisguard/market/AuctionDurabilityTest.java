package com.aegisguard.market;

import com.aegisguard.AegisGuard;
import com.aegisguard.config.AGConfig;
import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.economy.ChargeMode;
import com.aegisguard.economy.CurrencyType;
import com.aegisguard.economy.EconomyManager;
import com.aegisguard.gui.PlotAuctionGUI;
import com.aegisguard.gui.PlotAuctionGUI.BidResult;
import com.aegisguard.market.PinnedQuote;
import com.aegisguard.territory.TerritoryLifeService;
import com.aegisguard.util.EffectUtil;
import com.aegisguard.util.MessagesUtil;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #222/#223 — auction durability: a plot that is no longer an auction must not
 * keep escrowed bids (the post-load recovery refunds them once), and a placed
 * bid must be persisted before the outbid refund runs so a crash cannot
 * double-pay the old bidder.
 */
class AuctionDurabilityTest {

    private AegisGuard plugin;
    private IDataStore store;
    private TerritoryLifeService life;
    private EconomyManager eco;
    private MockedStatic<Bukkit> bukkit;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        store = mock(IDataStore.class);
        life = mock(TerritoryLifeService.class);
        eco = mock(EconomyManager.class);
        when(plugin.store()).thenReturn(store);
        when(plugin.eco()).thenReturn(eco);
        when(plugin.territoryLife()).thenReturn(life);
        when(plugin.msg()).thenReturn(mock(MessagesUtil.class));
        when(plugin.effects()).thenReturn(mock(EffectUtil.class));
        when(plugin.getLogger()).thenReturn(java.util.logging.Logger.getAnonymousLogger());
        AGConfig cfg = mock(AGConfig.class);
        when(cfg.getWorldMaxClaims(any())).thenReturn(0);
        when(plugin.cfg()).thenReturn(cfg);

        bukkit = mockStatic(Bukkit.class);
        OfflinePlayer offline = mock(OfflinePlayer.class);
        when(offline.getName()).thenReturn("Someone");
        bukkit.when(() -> Bukkit.getOfflinePlayer(any(UUID.class))).thenReturn(offline);
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    private static Plot auctionPlot(UUID owner) {
        Plot plot = new Plot(UUID.randomUUID(), owner, "Owner", "world", 0, 0, 15, 15);
        plot.setAuctionStartPrice(100.0);
        plot.setAuctionEndTime(System.currentTimeMillis() + 86_400_000L);
        plot.setForAuction(true);
        return plot;
    }

    // ---------------------------------------------------------------
    // #222 — stranded escrow recovery
    // ---------------------------------------------------------------

    @Test
    void strandedBidIsRefundedClearedAndSavedOnce() {
        UUID bidder = UUID.randomUUID();
        Plot stranded = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 15, 15);
        stranded.setCurrentBid(250.0, bidder); // bid with no live listing
        Plot live = auctionPlot(UUID.randomUUID());
        live.setCurrentBid(90.0, UUID.randomUUID());
        Plot clean = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 64, 0, 79, 15);
        when(store.getAllPlots()).thenReturn(List.of(stranded, live, clean));

        PlotAuctionService real = new PlotAuctionService(plugin);
        int recovered = real.recoverStrandedEscrow();

        assertEquals(1, recovered, "only the non-auction plot holding a bid recovers");
        // Vault is absent, so the refund lands in the bidder's Settlements inbox.
        verify(life).addSettlement(eq(bidder), eq(250.0), anyString());
        assertEquals(0.0, stranded.getCurrentBid());
        assertNull(stranded.getCurrentBidder());
        // The cleared bid must hit disk before the payout — a crash in between
        // must not let the sweep replay the refund on the next boot (#223).
        InOrder order = inOrder(store, life);
        order.verify(store).savePlotSync(stranded);
        order.verify(life).addSettlement(eq(bidder), eq(250.0), anyString());
        // The live auction's bid is untouched.
        assertEquals(90.0, live.getCurrentBid());
    }

    @Test
    void noStrandedBidsRecoversNothing() {
        Plot live = auctionPlot(UUID.randomUUID());
        when(store.getAllPlots()).thenReturn(List.of(live));
        assertEquals(0, new PlotAuctionService(plugin).recoverStrandedEscrow());
    }

    // ---------------------------------------------------------------
    // #223 — the bid write lands before the outbid refund
    // ---------------------------------------------------------------

    @Test
    void outbidPersistsBeforeRefundingTheOldBidder() throws Exception {
        PlotAuctionService auctions = mock(PlotAuctionService.class);
        when(plugin.auctions()).thenReturn(auctions);

        Plot plot = auctionPlot(UUID.randomUUID());
        UUID oldBidder = UUID.randomUUID();
        plot.setCurrentBid(150.0, oldBidder);

        Player bidder = mock(Player.class);
        UUID bidderId = UUID.randomUUID();
        when(bidder.getUniqueId()).thenReturn(bidderId);
        when(bidder.getName()).thenReturn("Bidder");
        when(bidder.getWorld()).thenReturn(mock(org.bukkit.World.class));

        when(store.getAllPlots()).thenReturn(List.of(plot));
        when(auctions.tryLockPlot(plot.getPlotId())).thenReturn(true);
        when(auctions.isEnded(plot)).thenReturn(false);
        when(auctions.minBidIncrease()).thenReturn(50.0);
        when(auctions.abortBidIfPlotDeleted(any(), any(), anyDouble())).thenReturn(false);
        when(eco.has(any(org.bukkit.entity.Player.class), anyDouble(), any(CurrencyType.class), any(ChargeMode.class)))
                .thenReturn(true);
        when(eco.withdraw(eq(bidder), eq(200.0), any(), any())).thenReturn(true);

        PlotAuctionGUI gui = new PlotAuctionGUI(plugin);
        BidResult result = gui.confirmBid(bidder, plot,
                PinnedQuote.live(plot.getPlotId(), bidderId),
                plot.getCurrentBid(), plot.getCurrentBidder(), false, System.currentTimeMillis());

        assertEquals(BidResult.ACCEPTED, result, () -> "bid stayed " + plot.getCurrentBid());
        assertEquals(200.0, plot.getCurrentBid());
        assertEquals(bidderId, plot.getCurrentBidder());

        InOrder order = inOrder(store, auctions);
        order.verify(store).savePlotSync(plot);
        order.verify(auctions).refundBidder(eq(oldBidder), eq(150.0), eq("Outbid refund"));
    }

    // ---------------------------------------------------------------
    // #223 — the settled sale is durable before the seller is paid
    // ---------------------------------------------------------------

    @Test
    void settleWritesTheSaleBeforePayingTheSeller() {
        UUID seller = UUID.randomUUID();
        UUID bidder = UUID.randomUUID();
        Plot plot = auctionPlot(seller);
        plot.setCurrentBid(200.0, bidder);
        plot.setAuctionEndTime(System.currentTimeMillis() - 1_000L);
        when(store.getAllPlots()).thenReturn(List.of(plot));
        when(store.getPlots(any(UUID.class))).thenReturn(List.of());

        PlotAuctionService real = new PlotAuctionService(plugin);
        assertEquals(1, real.settleExpired());

        // Vault is absent, so the seller's cut lands in the Settlements
        // inbox — and it must queue only after the transfer hit disk.
        InOrder order = inOrder(store, life);
        order.verify(store).changePlotOwner(eq(plot), eq(bidder), anyString());
        order.verify(store).savePlotSync(plot);
        order.verify(life).addSettlement(eq(seller), anyDouble(), eq("Auction sale proceeds"));
    }
}
