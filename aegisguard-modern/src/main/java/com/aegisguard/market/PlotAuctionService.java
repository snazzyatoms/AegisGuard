package com.aegisguard.market;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.economy.EconomyManager;
import com.aegisguard.economy.Payouts;
import com.aegisguard.economy.RefundMath;
import com.aegisguard.scheduler.AegisScheduler;
import com.aegisguard.territory.TerritoryLifeService;
import com.aegisguard.util.Log;
import com.aegisguard.util.Vars;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.ConfigurationSection;
import org.jetbrains.annotations.Nullable;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Plot auction lifecycle: listing, escrow protection, and end-of-auction
 * settlement. Bids are escrowed at bid time by {@code PlotAuctionGUI}; this
 * service owns every path that ends an auction so escrowed money always goes
 * somewhere — the bidder on cancel/failed settlement, or the seller's cut on
 * a win (with the rest as the configured house fee).
 */
public final class PlotAuctionService {

    private final AegisGuard plugin;
    private final Log log;

    /** How many non-blocking tries a deletion gets before it refunds anyway. */
    private static final int DELETION_ATTEMPTS = 5;
    /** Ticks between deletion retries. Never a sleep on the calling thread. */
    private static final long DELETION_RETRY_TICKS = 2L;
    /** How long a deleted plot stays marked so an in-flight bid can see it. */
    private static final long DELETION_MARK_TICKS = DELETION_ATTEMPTS * DELETION_RETRY_TICKS + 10L;
    private static final int MAX_DELETED_PLOTS = 256;

    /**
     * Per-plot mutation guard shared by bidding, settlement, cancels, and every
     * path that refunds escrow + clears auction state. On Folia each of those
     * can run on a different region thread; the check-then-charge sequence in
     * {@code bidOnPlot} must never interleave with a state clear, or an
     * in-flight bid's escrow is written onto a plot that already sold (#104).
     * The lock is reentrant and {@link #tryLockPlot} never sleeps (#122).
     */
    private final ConcurrentHashMap<UUID, ReentrantLock> plotLocks = new ConcurrentHashMap<>();

    /**
     * Plots whose deletion refund is in progress. Bounded, and each id is
     * dropped after the retry window. A bid that already charged the player
     * checks this set before it writes escrow (#122).
     */
    private final Set<UUID> deletedPlots = ConcurrentHashMap.newKeySet();

    public PlotAuctionService(AegisGuard plugin) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "Auctions");
    }

    /**
     * Non-blocking attempt to own the plot's auction state for a mutation.
     * Reentrant for the thread that already holds it.
     */
    public boolean tryLockPlot(UUID plotId) {
        if (plotId == null) return false;
        // A lock can be removed from the map just after we fetch it. Drop that
        // hold and try the current mapping instead of sharing a detached lock.
        for (int attempt = 0; attempt < 4; attempt++) {
            ReentrantLock lock = plotLocks.computeIfAbsent(plotId, id -> new ReentrantLock());
            if (!lock.tryLock()) return false;
            if (plotLocks.get(plotId) == lock) return true;
            lock.unlock();
        }
        return false;
    }

    /** Releases one hold. A thread that does not own the lock changes nothing (#110). */
    public void unlockPlot(UUID plotId) {
        if (plotId == null) return;
        ReentrantLock lock = plotLocks.get(plotId);
        if (lock == null || !lock.isHeldByCurrentThread()) return;
        boolean drop = lock.getHoldCount() == 1 && !lock.hasQueuedThreads();
        lock.unlock();
        if (drop) plotLocks.remove(plotId, lock);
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
        return cutPercent(config());
    }

    /** Minimum raise a new bid must add over the current bid. */
    public double minBidIncrease() {
        ConfigurationSection config = config();
        return Math.max(0.0D, config == null ? 50.0D : config.getDouble("auction.min_bid_increase", 50.0D));
    }

    /** Seller's share of {@code hammer}, using the configured cut. */
    public double sellerProceeds(double hammer) {
        return sellerCut(hammer, ownerCutPercent());
    }

    /** House fee on {@code hammer}: the part of the winning bid the seller does not receive. */
    public double houseFee(double hammer) {
        return houseFee(hammer, ownerCutPercent());
    }

    public boolean requireConfirm() {
        ConfigurationSection config = config();
        return config == null || config.getBoolean("auction.require_confirm", true);
    }

    public boolean antiSnipeEnabled() {
        ConfigurationSection config = config();
        return config == null || config.getBoolean("auction.anti_snipe.enabled", true);
    }

    public int antiSnipeWindowSeconds() {
        return configInt("auction.anti_snipe.window_seconds", 120, 0, 86_400);
    }

    public int antiSnipeExtendSeconds() {
        return configInt("auction.anti_snipe.extend_seconds", 120, 0, 86_400);
    }

    public int antiSnipeMaxExtensions() {
        return configInt("auction.anti_snipe.max_extensions", 10, 0, 10_000);
    }

    /** Owners may cancel after a bid exists. Admins ignore this. Default false. */
    public boolean cancelAllowedWithBids() {
        ConfigurationSection config = config();
        return config != null && config.getBoolean("auction.cancel.allow_with_bids", false);
    }

    /**
     * Owners cannot cancel when fewer than this many seconds remain.
     * {@code 0} turns the clock check off. Admins ignore it.
     */
    public int cancelMinRemainingSeconds() {
        return configInt("auction.cancel.min_remaining_seconds", 0, 0, 86_400 * 30);
    }

    /**
     * One anti-snipe step. Call under the plot lock, before the durable save.
     * A bid inside the window extends the end by {@code extend_seconds} and
     * counts once, until {@code max_extensions}. Returns false when the clock
     * did not move.
     */
    public boolean applyAntiSnipe(@Nullable Plot plot, long nowMillis) {
        if (plot == null || !antiSnipeEnabled()) return false;
        int windowSeconds = antiSnipeWindowSeconds();
        int extendSeconds = antiSnipeExtendSeconds();
        int max = antiSnipeMaxExtensions();
        if (windowSeconds <= 0 || extendSeconds <= 0 || max <= 0) return false;
        long end = plot.getAuctionEndTime();
        if (end <= 0L) return false;
        long remaining = end - nowMillis;
        if (remaining <= 0L || remaining >= windowSeconds * 1000L) return false;
        if (plot.getAuctionExtensions() >= max) return false;
        plot.setAuctionEndTime(end + extendSeconds * 1000L);
        plot.setAuctionExtensions(plot.getAuctionExtensions() + 1);
        return true;
    }

    /** The amount the next bidder must pay. First bid clears the start price and the raise. */
    public static double nextBidAmount(@Nullable Plot plot, double minIncrease) {
        if (plot == null) return 0.0D;
        double raise = Math.max(0.0D, minIncrease);
        if (!Double.isFinite(raise)) raise = 0.0D;
        if (plot.getCurrentBidder() == null) {
            return Math.max(plot.getAuctionStartPrice(), raise);
        }
        return plot.getCurrentBid() + raise;
    }

    public double nextBidAmount(@Nullable Plot plot) {
        return nextBidAmount(plot, minBidIncrease());
    }

    public static int minDays(@Nullable ConfigurationSection config) {
        return clampInt(config, "auction.min_days", 1, 1, 365);
    }

    public static int maxDays(@Nullable ConfigurationSection config) {
        return Math.max(minDays(config), clampInt(config, "auction.max_days", 14, 1, 365));
    }

    /**
     * Days a listing should run. {@code null} requested days uses
     * {@code durationMillis} clamped into min..max. An explicit length outside
     * that range returns {@code -1}.
     */
    public static int resolveDays(@Nullable ConfigurationSection config,
                                  @Nullable Integer requested, long durationMillis) {
        int min = minDays(config);
        int max = maxDays(config);
        if (requested == null) {
            long raw = durationMillis / 86_400_000L;
            int days = (int) Math.max(1L, Math.min(365L, raw));
            if (days < min) return min;
            if (days > max) return max;
            return days;
        }
        if (requested < min || requested > max) return -1;
        return requested;
    }

    public static double minStartPrice(@Nullable ConfigurationSection config) {
        double value = config == null ? 1.0D : config.getDouble("auction.min_start_price", 1.0D);
        if (!Double.isFinite(value) || value < 0.0D) return 0.0D;
        return value;
    }

    /** {@code auction.owner_cut_percent} clamped to 0-100. Null config uses 50. */
    public static double cutPercent(@Nullable ConfigurationSection config) {
        double value = config == null ? 50.0D : config.getDouble("auction.owner_cut_percent", 50.0D);
        if (!Double.isFinite(value)) return 50.0D;
        return Math.max(0.0D, Math.min(100.0D, value));
    }

    /** Seller's share of a hammer price at {@code percent} (already 0-100), in whole cents. */
    public static double sellerCut(double hammer, double percent) {
        if (!(hammer > 0.0D) || !Double.isFinite(hammer)) return 0.0D;
        double pct = Math.max(0.0D, Math.min(100.0D, percent));
        double pay = Math.round(hammer * (pct / 100.0D) * 100.0D) / 100.0D;
        return (pay > 0.0D && Double.isFinite(pay)) ? pay : 0.0D;
    }

    /** House fee: hammer minus {@link #sellerCut(double, double)}. */
    public static double houseFee(double hammer, double percent) {
        if (!(hammer > 0.0D) || !Double.isFinite(hammer)) return 0.0D;
        double fee = hammer - sellerCut(hammer, percent);
        return (fee > 0.0D && Double.isFinite(fee)) ? fee : 0.0D;
    }

    /**
     * One money formatter for auction text. {@link RefundMath#format} is the
     * swap point for #231; a blank result falls back to the raw number.
     */
    public static String money(@Nullable AegisGuard plugin, double amount) {
        String formatted = RefundMath.format(plugin, amount, "VAULT");
        if (formatted == null || formatted.isBlank()) return EconomyManager.formatPlain(amount);
        return formatted;
    }

    /** Whole percents print without a fraction so lore stays short. */
    public static String percentText(double percent) {
        double clamped = Math.max(0.0D, Math.min(100.0D, percent));
        if (Math.abs(clamped - Math.rint(clamped)) < 1.0e-9D) {
            return String.valueOf((long) Math.rint(clamped));
        }
        return String.valueOf(clamped);
    }

    public enum CancelStatus {
        CLEARED, NOT_LISTED, BUSY, HAS_BIDS, TOO_LATE
    }

    /** Why a cancel did or did not run, plus the fee figures for the message. */
    public static final class CancelOutcome {
        public final CancelStatus status;
        public final double refunded;
        public final double sellerCut;
        public final double houseFee;
        public final String percent;

        public CancelOutcome(CancelStatus status, double refunded, double sellerCut,
                             double houseFee, String percent) {
            this.status = status;
            this.refunded = refunded;
            this.sellerCut = sellerCut;
            this.houseFee = houseFee;
            this.percent = percent == null ? "" : percent;
        }
    }

    /**
     * True when the auction timer has run out and the sweep may settle it.
     * A listing with no end time (e.g. restored from an old snapshot) counts
     * as ended — otherwise it would sit listed forever, still taking bids
     * that can never pay out.
     */
    public boolean isEnded(Plot plot) {
        if (plot == null || !plot.isForAuction()) return false;
        long end = plot.getAuctionEndTime();
        return end <= 0L || end <= System.currentTimeMillis();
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
        if (!tryLockPlot(plot.getPlotId())) return false;
        try {
            clearAuctionUnderLock(plot, reason);
            return true;
        } finally {
            unlockPlot(plot.getPlotId());
        }
    }

    /**
     * Refund the escrowed bid and clear auction state. Callers that already
     * hold the plot lock and must keep holding it (a staff restore rewrites
     * plot fields next) use this instead of {@link #clearAuction}, which
     * releases one hold. The lock is reentrant, so {@link #clearAuction} is
     * safe to call while the same thread still holds a remaining hold (#116).
     */
    public void clearAuctionUnderLock(@Nullable Plot plot, String reason) {
        if (plot == null || !plot.isForAuction()) return;
        UUID bidder = plot.getCurrentBidder();
        double bid = plot.getCurrentBid();
        double startPrice = plot.getAuctionStartPrice();
        long endTime = plot.getAuctionEndTime();
        int extensions = plot.getAuctionExtensions();
        // Clear + persist BEFORE refunding: an async save can land after a
        // crash window and let the stranded-escrow sweep replay the refund
        // on the next boot (#223).
        plot.setForAuction(false);
        if (plugin.store() != null) {
            try {
                plugin.store().savePlotSync(plot);
                plugin.store().setDirty(true);
            } catch (RuntimeException writeFailed) {
                plot.setForAuction(true);
                plot.setAuctionStartPrice(startPrice);
                plot.setCurrentBid(bid, bidder);
                plot.setAuctionEndTime(endTime);
                plot.setAuctionExtensions(extensions);
                throw writeFailed;
            }
        }
        refundBidder(bidder, bid, reason);
    }

    /**
     * Refund the escrowed high bid because the plot itself is being deleted.
     * Tries the plot lock without sleeping. A busy lock is retried on the
     * global scheduler, up to {@link #DELETION_ATTEMPTS}. The last attempt
     * refunds without the lock: a theoretical race is better than destroying
     * escrow with certainty. Never saves the plot (#109, #122).
     */
    public void refundEscrowForDeletion(@Nullable Plot plot, String reason) {
        refundEscrowForDeletion(plot, reason, 1);
    }

    private void refundEscrowForDeletion(@Nullable Plot plot, String reason, int attempt) {
        if (plot == null || plot.getPlotId() == null) return;
        UUID plotId = plot.getPlotId();
        markDeleted(plotId);
        if (tryLockPlot(plotId)) {
            try {
                payLiveDeletionEscrow(plot, reason);
            } finally {
                unlockPlot(plotId);
                forgetDeletedLater(plotId);
            }
            return;
        }
        if (attempt >= DELETION_ATTEMPTS || !schedule(retryDeletion(plot, reason, attempt + 1), DELETION_RETRY_TICKS)) {
            warnUnlockedDeletion(plotId);
            payLiveDeletionEscrow(plot, reason);
            forgetDeletedLater(plotId);
        }
    }

    private Runnable retryDeletion(Plot plot, String reason, int nextAttempt) {
        return () -> refundEscrowForDeletion(plot, reason, nextAttempt);
    }

    /**
     * Clears the live escrow before paying so a retry of the same deletion
     * cannot pay the bidder twice. A bid that changed the escrow under the
     * lock is the one that gets paid; a stale snapshot is not paid as well.
     */
    private void payLiveDeletionEscrow(Plot plot, String reason) {
        UUID bidder = plot.getCurrentBidder();
        double amount = plot.getCurrentBid();
        if (bidder == null || amount <= 0.0D) return;
        plot.setCurrentBid(0.0D, null);
        refundBidder(bidder, amount, reason);
    }

    /**
     * Call after the bidder has been charged, while this thread holds the plot
     * lock. When a deletion won the race, the charge is returned and the bid
     * must not be written.
     *
     * @return {@code true} when the bid was aborted and the charge refunded or queued
     */
    public boolean abortBidIfPlotDeleted(@Nullable Plot plot, @Nullable UUID bidder, double amount) {
        if (plot == null || plot.getPlotId() == null) return false;
        UUID plotId = plot.getPlotId();
        IDataStore store = plugin.store();
        boolean missing = store != null && store.getPlotById(plotId) == null;
        if (!deletedPlots.contains(plotId) && !missing) return false;
        refundBidder(bidder, amount, "Auction bid refunded: plot deleted");
        return true;
    }

    private void markDeleted(UUID plotId) {
        deletedPlots.add(plotId);
        if (deletedPlots.size() <= MAX_DELETED_PLOTS) return;
        for (UUID extra : deletedPlots) {
            if (deletedPlots.size() <= MAX_DELETED_PLOTS) return;
            if (!plotId.equals(extra)) deletedPlots.remove(extra);
        }
    }

    private void forgetDeletedLater(UUID plotId) {
        if (!schedule(() -> deletedPlots.remove(plotId), DELETION_MARK_TICKS)
                && deletedPlots.size() > MAX_DELETED_PLOTS) {
            deletedPlots.remove(plotId);
        }
    }

    private boolean schedule(Runnable task, long delayTicks) {
        AegisScheduler scheduler = plugin.scheduler();
        if (scheduler == null || task == null) return false;
        AegisScheduler.DispatchResult result = scheduler.runGlobalLater(task, delayTicks);
        return result != null && result.accepted();
    }

    private void warnUnlockedDeletion(UUID plotId) {
        log.warn("log_auction_unlocked_deletion",
                "Plot {PLOT} deleted while its auction lock stayed held; refunding escrow without the lock.",
                "PLOT", String.valueOf(plotId));
    }

    /**
     * One-shot post-load sweep (#222): files written before the auction
     * listing state was persisted can carry a bid with no active auction —
     * escrow that would otherwise sit stranded forever. Refund it once,
     * clear the bid, and save. Runs on the global thread after enable.
     */
    public int recoverStrandedEscrow() {
        int recovered = 0;
        for (Plot plot : plugin.store().getAllPlots()) {
            if (plot == null || plot.isForAuction()) continue;
            UUID bidder = plot.getCurrentBidder();
            double bid = plot.getCurrentBid();
            if (bidder == null || bid <= 0.0D) continue;
            // Clear + persist BEFORE paying out: a crash between the refund
            // and the durable write would replay the refund on the next boot
            // and pay the escrow twice (#223).
            plot.setCurrentBid(0, null);
            try {
                plugin.store().savePlotSync(plot);
                plugin.store().setDirty(true);
            } catch (RuntimeException writeFailed) {
                plot.setCurrentBid(bid, bidder);
                log.warn("log_auction_escrow_recover_failed",
                        "Stranded-escrow recovery failed: {ERROR}",
                        "ERROR", String.valueOf(writeFailed));
                continue;
            }
            refundBidder(bidder, bid, "Recovered auction escrow");
            recovered++;
            log.warn("log_auction_escrow_recovered",
                    "Recovered stranded auction escrow: {AMOUNT} returned to {BIDDER} on plot {PLOT}.",
                    "AMOUNT", money(plugin, bid),
                    "BIDDER", String.valueOf(bidder),
                    "PLOT", String.valueOf(plot.getPlotId()));
        }
        return recovered;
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
        boolean paid = Payouts.payOrQueue(plugin, bidder, amount, reason);
        if (plugin.territoryLife() != null) {
            if (paid) {
                plugin.territoryLife().queueNoticeKey(bidder, "auction_escrow_refunded",
                        "&aYour auction bid of &6{AMOUNT}&a was refunded.",
                        Vars.of("AMOUNT", money(plugin, amount)));
            } else {
                plugin.territoryLife().queueNoticeKey(bidder, "auction_escrow_queued",
                        "&eYour auction bid of &6{AMOUNT}&e could not be returned right now; it was added to your Settlements inbox.",
                        Vars.of("AMOUNT", money(plugin, amount)));
            }
        }
        return paid;
    }

    /**
     * Owner cancel. Refuses when the listing has a bid and
     * {@code auction.cancel.allow_with_bids} is false, when the auction has
     * already ended (settlement owns that outcome), and when the clock is
     * inside {@code auction.cancel.min_remaining_seconds}. A second call after
     * a successful cancel is a no-op (the escrow was already returned).
     */
    public boolean cancelAuction(@Nullable Plot plot) {
        return cancelAuction(plot, false);
    }

    /**
     * @param admin staff bypass the bid and clock rules; the escrow is still
     *              refunded exactly once
     */
    public boolean cancelAuction(@Nullable Plot plot, boolean admin) {
        CancelStatus status = cancel(plot, admin, System.currentTimeMillis()).status;
        return status == CancelStatus.CLEARED || status == CancelStatus.NOT_LISTED;
    }

    /** Rule-checked cancel under the plot lock. Nothing is refunded on a refusal. */
    public CancelOutcome cancel(@Nullable Plot plot, boolean admin, long nowMillis) {
        if (plot == null || !plot.isForAuction()) {
            return new CancelOutcome(CancelStatus.NOT_LISTED, 0, 0, 0, percentText(ownerCutPercent()));
        }
        if (!tryLockPlot(plot.getPlotId())) {
            return new CancelOutcome(CancelStatus.BUSY, 0, 0, 0, percentText(ownerCutPercent()));
        }
        try {
            if (!plot.isForAuction()) {
                return new CancelOutcome(CancelStatus.NOT_LISTED, 0, 0, 0, percentText(ownerCutPercent()));
            }
            String percent = percentText(ownerCutPercent());
            // Once the timer has hit, settlement owns the outcome. An owner
            // must not refund the high bid in the gap before the sweep, even
            // when the closing-window check is turned off.
            if (!admin && auctionEnded(plot, nowMillis)) {
                return new CancelOutcome(CancelStatus.TOO_LATE, plot.getCurrentBid(),
                        sellerProceeds(plot.getCurrentBid()), houseFee(plot.getCurrentBid()), percent);
            }
            boolean hasBid = plot.getCurrentBidder() != null && plot.getCurrentBid() > 0.0D;
            if (!admin && hasBid && !cancelAllowedWithBids()) {
                return new CancelOutcome(CancelStatus.HAS_BIDS, plot.getCurrentBid(),
                        sellerProceeds(plot.getCurrentBid()), houseFee(plot.getCurrentBid()), percent);
            }
            int minSeconds = cancelMinRemainingSeconds();
            if (!admin && minSeconds > 0) {
                long remaining = plot.getAuctionEndTime() - nowMillis;
                if (remaining < minSeconds * 1000L) {
                    return new CancelOutcome(CancelStatus.TOO_LATE, plot.getCurrentBid(),
                            sellerProceeds(plot.getCurrentBid()), houseFee(plot.getCurrentBid()), percent);
                }
            }
            double bid = plot.getCurrentBid();
            double cut = sellerProceeds(bid);
            double fee = houseFee(bid);
            clearAuctionUnderLock(plot, "Auction cancelled");
            return new CancelOutcome(CancelStatus.CLEARED, bid, cut, fee, percent);
        } finally {
            unlockPlot(plot.getPlotId());
        }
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
            if (end > now) continue;
            // A locked plot has a bid in flight — leave it for the next pass
            // rather than settling underneath the bidder (#104).
            if (!tryLockPlot(plot.getPlotId())) continue;
            try {
                // Re-check under the lock: an anti-snipe extension landing in
                // the gap between the sweep check and the lock must keep its
                // extra time, and a cleared listing must not settle twice.
                if (!plot.isForAuction()) continue;
                long recheckedEnd = plot.getAuctionEndTime();
                if (recheckedEnd > System.currentTimeMillis()) continue;
                try {
                    if (settlePlot(plot)) settled++;
                } catch (RuntimeException settleFailed) {
                    // A failed durable write must not stall the rest of the
                    // sweep — the auction stays listed and retries next pass.
                    log.warn("log_auction_sweep_failed",
                            "Settlement sweep failed: {ERROR}",
                            "ERROR", String.valueOf(settleFailed));
                }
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
            double startPrice = plot.getAuctionStartPrice();
            long endTime = plot.getAuctionEndTime();
            plot.setForAuction(false);
            try {
                plugin.store().savePlotSync(plot);
                plugin.store().setDirty(true);
            } catch (RuntimeException writeFailed) {
                plot.setForAuction(true);
                plot.setAuctionStartPrice(startPrice);
                plot.setAuctionEndTime(endTime);
                throw writeFailed;
            }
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
            // Clear + persist BEFORE refunding: refunding first and saving
            // async lets a crash replay the refund on the next boot (#223).
            double startPrice = plot.getAuctionStartPrice();
            long endTime = plot.getAuctionEndTime();
            plot.setForAuction(false);
            try {
                plugin.store().savePlotSync(plot);
                plugin.store().setDirty(true);
            } catch (RuntimeException writeFailed) {
                plot.setForAuction(true);
                plot.setAuctionStartPrice(startPrice);
                plot.setCurrentBid(bid, bidderId);
                plot.setAuctionEndTime(endTime);
                throw writeFailed;
            }
            refundBidder(bidderId, bid, "Auction closed: winner over claim limit");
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

        double ownerPay = sellerProceeds(bid);

        plot.setForSale(false, 0);
        plot.setForRent(false, 0);
        OfflinePlayer winner = Bukkit.getOfflinePlayer(bidderId);
        String winnerName = winner.getName() == null ? bidderId.toString() : winner.getName();
        plot.setForAuction(false);
        // No succession rollback record: an auction is a sale, not a transfer —
        // the seller must not be able to claw the plot back after being paid.
        Plot.PurchaseRecord previous = plot.purchaseRecord();
        plugin.store().changePlotOwner(plot, bidderId, winnerName);
        // An auction win is a real purchase: re-base the refund record onto
        // the winner, capped by the original claim price (#212).
        com.aegisguard.economy.PurchaseRebase.afterSale(plugin, plot, bidderId, bid, previous);
        // The sale is durable BEFORE any money moves — paying first and
        // saving async let a crash replay the whole settle on the next boot,
        // paying the seller a second time (#223).
        plugin.store().savePlotSync(plot);
        plugin.store().setDirty(true);
        // Tenants and listings are settled after the hand-off is durable —
        // the same discipline player transfers use, or a rented plot changes
        // hands mid-contract and the renter's deposit is orphaned.
        if (life != null) life.settleTenants(plot, null);
        if (ownerPay > 0.0D) {
            Payouts.payOrQueue(plugin, sellerId, ownerPay, "Auction sale proceeds");
        }
        if (plugin.getMapHooks() != null) plugin.getMapHooks().reload();

        if (life != null) {
            String amountText = money(plugin, bid);
            String feeText = money(plugin, houseFee(bid));
            String cutText = money(plugin, ownerPay);
            String percent = percentText(ownerCutPercent());
            life.queueNoticeKey(bidderId, "auction-won",
                    "&a✔ You won the auction for {PLOT_OWNER}'s claim for &6{AMOUNT}&a. House fee: &6{FEE}&a ({PERCENT}%).",
                    Vars.of("PLOT_OWNER", sellerName, "AMOUNT", amountText,
                            "FEE", feeText, "PERCENT", percent));
            if (plot.getPurchasePrice() > 0.0) {
                double basis = com.aegisguard.economy.RefundMath.expectedRefund(plugin, plot, bidderId);
                life.queueNoticeKey(bidderId, "market-buy-refund-basis",
                        "&7Unclaim refund for this claim: &f{AMOUNT}&7 ({PERCENT}% of what you paid).",
                        Vars.of("AMOUNT", com.aegisguard.economy.RefundMath.format(plugin, basis, "VAULT"),
                                "PERCENT", String.valueOf((int) com.aegisguard.economy.RefundMath.percent(plugin))));
            }
            life.queueNoticeKey(sellerId, "auction-sold",
                    "&a✔ Your claim was sold to {PLAYER} for &6{AMOUNT}&a. You receive &6{CUT}&a. House fee: &6{FEE}&a ({PERCENT}%).",
                    Vars.of("PLAYER", winnerName, "AMOUNT", amountText,
                            "CUT", cutText, "FEE", feeText, "PERCENT", percent));
            life.logKey(plot.getPlotId(), bidderId, "AUCTION_SETTLED",
                    "activity_detail_auction_settled",
                    "Auction settled: bid " + bid + " won by " + winnerName + ".", Vars.of());
        }
        return true;
    }

    /** True when the listing's timer has run out, matching {@link #isEnded(Plot)}. */
    private static boolean auctionEnded(Plot plot, long nowMillis) {
        long end = plot.getAuctionEndTime();
        return end <= 0L || end <= nowMillis;
    }

    private ConfigurationSection config() {
        if (plugin == null) return null;
        return plugin.getConfig();
    }

    private int configInt(String path, int def, int min, int max) {
        return clampInt(config(), path, def, min, max);
    }

    private static int clampInt(@Nullable ConfigurationSection config, String path,
                                int def, int min, int max) {
        int value = config == null ? def : config.getInt(path, def);
        if (value < min) return min;
        if (value > max) return max;
        return value;
    }
}
