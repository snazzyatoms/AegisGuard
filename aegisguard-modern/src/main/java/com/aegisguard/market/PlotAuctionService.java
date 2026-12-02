package com.aegisguard.market;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.territory.TerritoryLifeService;
import com.aegisguard.util.Vars;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Plot auction lifecycle: listing, escrow protection, and end-of-auction
 * settlement. Bids are escrowed at bid time by {@code PlotAuctionGUI}; this
 * service owns every path that ends an auction so escrowed money always goes
 * somewhere — the bidder on cancel/failed settlement, or the seller's cut on
 * a win (with the rest as the configured house fee).
 */
public final class PlotAuctionService {

    private final AegisGuard plugin;

    public PlotAuctionService(AegisGuard plugin) {
        this.plugin = plugin;
    }

    public boolean isEnabled() {
        return plugin.getConfig().getBoolean("auction.enabled", true);
    }

    /** Duration a new listing runs for. */
    public long durationMillis() {
        long days = Math.max(1L, plugin.getConfig().getLong("auction.duration_days", 3L));
        return days * 86_400_000L;
    }

    /** Seller's share of the winning bid; the remainder is the house fee. */
    public double ownerCutPercent() {
        return Math.max(0.0D, Math.min(100.0D,
                plugin.getConfig().getDouble("auction.owner_cut_percent", 50.0D)));
    }

    /** Minimum raise a new bid must add over the current bid. */
    public double minBidIncrease() {
        return Math.max(0.0D, plugin.getConfig().getDouble("auction.min_bid_increase", 50.0D));
    }

    /** True when the auction timer has run out and the sweep may settle it. */
    public boolean isEnded(Plot plot) {
        if (plot == null || !plot.isForAuction()) return false;
        long end = plot.getAuctionEndTime();
        return end > 0L && end <= System.currentTimeMillis();
    }

    /**
     * Refund the escrowed high bid to its bidder. Call this BEFORE any path that
     * clears auction state ({@code setForAuction(false)} zeroes the fields) —
     * transfers, convert-to-server, doctor repairs, and cancels.
     */
    public void refundEscrow(@Nullable Plot plot, String reason) {
        if (plot == null) return;
        UUID bidder = plot.getCurrentBidder();
        double bid = plot.getCurrentBid();
        if (bidder == null || bid <= 0.0D) return;
        if (plugin.vault() == null || !plugin.vault().deposit(Bukkit.getOfflinePlayer(bidder), bid)) {
            if (plugin.territoryLife() != null) {
                plugin.territoryLife().addSettlement(bidder, bid, reason);
            }
        }
        if (plugin.territoryLife() != null) {
            plugin.territoryLife().queueNoticeKey(bidder, "auction_escrow_refunded",
                    "&aYour auction bid of &6{AMOUNT}&a was refunded.",
                    Vars.of("AMOUNT", String.valueOf(bid)));
        }
    }

    /** Owner/staff cancel: refund escrow, then clear auction state. */
    public void cancelAuction(@Nullable Plot plot) {
        if (plot == null || !plot.isForAuction()) return;
        refundEscrow(plot, "Auction cancelled");
        plot.setForAuction(false);
        plugin.store().savePlot(plot);
        plugin.store().setDirty(true);
    }

    /**
     * End-of-auction settlement: pay the seller their cut, hand the plot to the
     * winning bidder (wiping the seller's roles/heir through changePlotOwner),
     * or close out a bid-less auction. Returns the number of auctions settled.
     */
    public int settleExpired() {
        long now = System.currentTimeMillis();
        int settled = 0;
        for (Plot plot : plugin.store().getAllPlots()) {
            if (plot == null || !plot.isForAuction()) continue;
            long end = plot.getAuctionEndTime();
            if (end <= 0L || end > now) continue;
            settlePlot(plot);
            settled++;
        }
        return settled;
    }

    private void settlePlot(Plot plot) {
        TerritoryLifeService life = plugin.territoryLife();
        UUID bidderId = plot.getCurrentBidder();
        double bid = plot.getCurrentBid();
        UUID sellerId = plot.getOwner();
        String sellerName = plot.getOwnerName() == null ? String.valueOf(sellerId) : plot.getOwnerName();

        if (bidderId == null || bid <= 0.0D) {
            plot.setForAuction(false);
            plugin.store().savePlot(plot);
            if (life != null) {
                life.queueNoticeKey(sellerId, "auction_ended_no_bids",
                        "&eYour plot auction ended with no bids.", Vars.of());
            }
            return;
        }

        double ownerPay = bid * (ownerCutPercent() / 100.0D);
        if (ownerPay > 0.0D
                && (plugin.vault() == null
                || !plugin.vault().deposit(Bukkit.getOfflinePlayer(sellerId), ownerPay))) {
            if (life != null) {
                life.addSettlement(sellerId, ownerPay, "Auction sale proceeds");
            }
        }

        // Tenants and listings must be settled before the hand-off — the same
        // discipline player transfers use, or a rented plot changes hands
        // mid-contract and the renter's deposit is orphaned.
        if (life != null) life.settleTenants(plot, null);
        plot.setForSale(false, 0);
        plot.setForRent(false, 0);
        OfflinePlayer winner = Bukkit.getOfflinePlayer(bidderId);
        String winnerName = winner.getName() == null ? bidderId.toString() : winner.getName();
        plot.setForAuction(false);
        // No succession rollback record: an auction is a sale, not a transfer —
        // the seller must not be able to claw the plot back after being paid.
        plugin.store().changePlotOwner(plot, bidderId, winnerName);
        plugin.store().savePlot(plot);
        if (plugin.getMapHooks() != null) plugin.getMapHooks().reload();

        if (life != null) {
            life.queueNoticeKey(bidderId, "auction-won",
                    "&a✔ You won the auction for {PLOT_OWNER}'s claim for &6{AMOUNT}&a!",
                    Vars.of("PLOT_OWNER", sellerName, "AMOUNT", String.valueOf(bid)));
            life.queueNoticeKey(sellerId, "auction-sold",
                    "&a✔ Your claim was sold to {PLAYER} for &6{AMOUNT}&a.",
                    Vars.of("PLAYER", winnerName, "AMOUNT", String.valueOf(bid)));
            life.logKey(plot.getPlotId(), bidderId, "AUCTION_SETTLED",
                    "activity_detail_auction_settled",
                    "Auction settled: bid " + bid + " won by " + winnerName + ".", Vars.of());
        }
    }
}
