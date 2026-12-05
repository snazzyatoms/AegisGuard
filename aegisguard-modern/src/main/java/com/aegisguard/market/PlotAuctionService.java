package com.aegisguard.market;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.territory.TerritoryLifeService;
import com.aegisguard.util.Vars;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.Nullable;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Plot auction lifecycle: listing, escrow protection, and end-of-auction
 * settlement. Bids are escrowed at bid time by {@code PlotAuctionGUI}; this
 * service owns every path that ends an auction so escrowed money always goes
 * somewhere — the bidder on cancel/failed settlement, or the seller's cut on
 * a win (with the rest as the configured house fee).
 */
public final class PlotAuctionService {

    private final AegisGuard plugin;

    /**
     * Per-plot mutation guard shared by bidding, settlement, cancels, and every
     * path that refunds escrow + clears auction state. On Folia each of those
     * can run on a different region thread; the check-then-charge sequence in
     * {@code bidOnPlot} must never interleave with a state clear, or an
     * in-flight bid's escrow is written onto a plot that already sold (#104).
     */
    private final Set<UUID> plotLocks = ConcurrentHashMap.newKeySet();

    public PlotAuctionService(AegisGuard plugin) {
        this.plugin = plugin;
    }

    /** Non-blocking attempt to own the plot's auction state for a mutation. */
    public boolean tryLockPlot(UUID plotId) {
        return plotId != null && plotLocks.add(plotId);
    }

    public void unlockPlot(UUID plotId) {
        if (plotId != null) plotLocks.remove(plotId);
    }

    /**
     * Bounded wait for the plot lock — for must-proceed paths (transfers,
     * conversions, staff deletes) that cannot simply skip a contested plot.
     * A bid holds the lock for milliseconds; ~1s of spinning only happens
     * when the economy plugin itself is stalling.
     *
     * @return {@code true} only when THIS thread owns the guard — callers
     *         must not mutate or release it otherwise (#110).
     */
    private boolean lockPlot(UUID plotId) {
        return lockPlot(plotId, 100);
    }

    private boolean lockPlot(UUID plotId, int maxAttempts) {
        for (int i = 0; i < maxAttempts; i++) {
            if (tryLockPlot(plotId)) return true;
            try {
                Thread.sleep(10L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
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
     * Atomically refund the escrowed high bid AND clear auction state under the
     * per-plot lock — the only safe way to end an auction from outside the
     * sweep (transfers, convert-to-server, doctor repairs, staff deletes).
     * Refunding without the lock would let an in-flight bid re-write escrow
     * onto the cleared plot.
     */
    /**
     * @return {@code true} when the auction state is cleared (or there was
     *         nothing to clear); {@code false} when the plot lock could not be
     *         acquired — nothing was mutated or released, so the caller must
     *         abort its own mutation and retry later (#110).
     */
    public boolean clearAuction(@Nullable Plot plot, String reason) {
        if (plot == null) return true;
        if (!lockPlot(plot.getPlotId())) return false;
        try {
            clearAuctionUnderLock(plot, reason);
            return true;
        } finally {
            unlockPlot(plot.getPlotId());
        }
    }

    /**
     * Refund the escrowed bid and clear auction state. The caller already owns
     * the plot lock from {@link #tryLockPlot} and unlocks it afterwards.
     * {@link #clearAuction} cannot be used while that lock is held: it would
     * fail to acquire the lock again and leave the bid in place (#116).
     */
    public void clearAuctionUnderLock(@Nullable Plot plot, String reason) {
        if (plot == null || !plot.isForAuction()) return;
        refundEscrow(plot, reason);
        plot.setForAuction(false);
        if (plugin.store() != null) {
            plugin.store().savePlot(plot);
            plugin.store().setDirty(true);
        }
    }

    /**
     * Refund the escrowed high bid because the plot itself is being deleted.
     * Waits longer than {@link #clearAuction} — deletion is not latency
     * critical — but if the lock never frees (a stalled economy provider)
     * the refund still runs unlocked: a theoretical race is better than
     * destroying escrow with certainty. Never saves the plot (#109).
     */
    public void refundEscrowForDeletion(@Nullable Plot plot, String reason) {
        if (plot == null) return;
        if (lockPlot(plot.getPlotId(), 500)) {
            try {
                refundEscrow(plot, reason);
            } finally {
                unlockPlot(plot.getPlotId());
            }
            return;
        }
        plugin.getLogger().warning("[Auctions] Plot " + plot.getPlotId()
                + " deleted while its auction lock stayed held; refunding escrow without the lock.");
        refundEscrow(plot, reason);
    }

    /**
     * Refund the escrowed high bid to its bidder. Callers clearing auction
     * state should use {@link #clearAuction} instead so the refund and the
     * clear happen under the same lock.
     */
    public void refundEscrow(@Nullable Plot plot, String reason) {
        if (plot == null) return;
        refundBidder(plot.getCurrentBidder(), plot.getCurrentBid(), reason);
    }

    /**
     * Deposit a refund, falling back to the bidder's Settlements inbox when the
     * economy provider rejects it — the money is never silently dropped (#111).
     *
     * @return {@code true} when the deposit succeeded immediately.
     */
    public boolean refundBidder(@Nullable UUID bidder, double amount, String reason) {
        if (bidder == null || amount <= 0.0D) return true;
        if (plugin.vault() != null && plugin.vault().deposit(Bukkit.getOfflinePlayer(bidder), amount)) {
            if (plugin.territoryLife() != null) {
                plugin.territoryLife().queueNoticeKey(bidder, "auction_escrow_refunded",
                        "&aYour auction bid of &6{AMOUNT}&a was refunded.",
                        Vars.of("AMOUNT", String.valueOf(amount)));
            }
            return true;
        }
        if (plugin.territoryLife() != null) {
            plugin.territoryLife().addSettlement(bidder, amount, reason);
            plugin.territoryLife().queueNoticeKey(bidder, "auction_escrow_queued",
                    "&eYour auction bid of &6{AMOUNT}&e could not be returned right now; it was added to your Settlements inbox.",
                    Vars.of("AMOUNT", String.valueOf(amount)));
        }
        return false;
    }

    /** Owner/staff cancel: refund escrow, then clear auction state. */
    public boolean cancelAuction(@Nullable Plot plot) {
        return clearAuction(plot, "Auction cancelled");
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
            // A locked plot has a bid in flight — leave it for the next pass
            // rather than settling underneath the bidder (#104).
            if (!tryLockPlot(plot.getPlotId())) continue;
            try {
                if (settlePlot(plot)) settled++;
            } finally {
                unlockPlot(plot.getPlotId());
            }
        }
        return settled;
    }

    private boolean settlePlot(Plot plot) {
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
            return true;
        }

        // #107: the winner may have reached their claim limit since bidding —
        // apply the same rule the market purchase enforces: refund the escrow
        // and close the auction unsold rather than handing over the plot.
        OfflinePlayer winnerPre = Bukkit.getOfflinePlayer(bidderId);
        org.bukkit.entity.Player winnerOnline = winnerPre.getPlayer();
        boolean winnerBypasses = winnerOnline != null && plugin.isAdmin(winnerOnline);
        org.bukkit.World limitWorld = winnerOnline != null ? winnerOnline.getWorld()
                : Bukkit.getWorld(plot.getWorld());
        int claimMax = plugin.cfg().getWorldMaxClaims(limitWorld);
        if (claimMax > 0 && !winnerBypasses
                && plugin.store().getPlots(bidderId).size() >= claimMax) {
            refundEscrow(plot, "Auction closed: winner over claim limit");
            plot.setForAuction(false);
            plugin.store().savePlot(plot);
            plugin.store().setDirty(true);
            if (life != null) {
                life.queueNoticeKey(bidderId, "max_claims_reached",
                        "&cYou have reached the maximum number of claims ({AMOUNT}).",
                        Vars.of("AMOUNT", String.valueOf(claimMax)));
                life.queueNoticeKey(sellerId, "auction_ended_no_bids",
                        "&eYour plot auction ended with no sale.", Vars.of());
                life.logKey(plot.getPlotId(), bidderId, "AUCTION_CLOSED_LIMIT",
                        "activity_detail_auction_settled",
                        "Auction closed: winner over the claim limit.", Vars.of());
            }
            return true;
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
        return true;
    }
}
