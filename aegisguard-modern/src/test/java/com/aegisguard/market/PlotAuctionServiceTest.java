package com.aegisguard.market;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.economy.VaultHook;
import com.aegisguard.territory.TerritoryLifeService;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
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
}
