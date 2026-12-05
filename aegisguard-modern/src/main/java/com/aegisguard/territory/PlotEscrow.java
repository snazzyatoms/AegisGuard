package com.aegisguard.territory;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.market.PlotAuctionService;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * One entry point for settling escrow before a plot changes hands.
 * Auction bids, rental deposits, and zone deposits are still stored where
 * they are today; this facade only unifies the order and the busy lock.
 * It holds no escrow of its own.
 */
public final class PlotEscrow {

    public enum Result {
        /** Auction and tenants were settled, or there was nothing to settle. */
        SETTLED,
        /** The plot lock was busy. Nothing was refunded or cleared. */
        BUSY
    }

    private final AegisGuard plugin;

    public PlotEscrow(AegisGuard plugin) {
        this.plugin = plugin;
    }

    /**
     * Under the plot lock: refund and clear the auction, then refund rental
     * and zone deposits and evict tenants. Returns {@link Result#BUSY} without
     * mutating when the lock is not obtained.
     */
    public Result settleBeforeOwnershipChange(@Nullable Plot plot, @Nullable UUID actor, String reason) {
        if (plot == null) return Result.SETTLED;
        PlotAuctionService auctions = plugin.auctions();
        if (auctions == null) {
            settleTenants(plot, actor);
            return Result.SETTLED;
        }
        if (!auctions.tryLockPlot(plot.getPlotId())) return Result.BUSY;
        try {
            // Re-entrant: clearAuction takes one more hold and releases it.
            if (!auctions.clearAuction(plot, reason)) return Result.BUSY;
            settleTenants(plot, actor);
            return Result.SETTLED;
        } finally {
            auctions.unlockPlot(plot.getPlotId());
        }
    }

    /**
     * Staff restore (#116). The caller already holds the auction lock and
     * keeps it across the snapshot rewrite. Auction bids are cleared only
     * when {@code economy} is set; rental and zone deposits go through
     * {@link TerritoryLifeService#releaseEscrowForRestore}.
     */
    public void releaseUnderHeldLock(@Nullable Plot plot, boolean economy, boolean zones) {
        if (plot == null) return;
        if (economy && plugin.auctions() != null) {
            plugin.auctions().clearAuctionUnderLock(plot, "Auction ended by staff restore");
        }
        if (plugin.territoryLife() != null) {
            plugin.territoryLife().releaseEscrowForRestore(plot, economy, zones);
        }
    }

    /** Auction escrow for a plot that is being removed. Does not save the plot. */
    public void refundAuctionAfterDeletion(@Nullable Plot plot) {
        if (plot == null || plugin.auctions() == null) return;
        plugin.auctions().refundEscrowForDeletion(plot, "Auction escrow after plot deletion");
    }

    private void settleTenants(Plot plot, @Nullable UUID actor) {
        if (plugin.territoryLife() != null) plugin.territoryLife().settleTenants(plot, actor);
    }
}
