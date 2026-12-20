package com.aegisguard.territory;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.scheduler.AegisScheduler;
import com.aegisguard.util.Log;
import com.aegisguard.util.Safe;
import com.aegisguard.util.Vars;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * The only entry point allowed to delete a plot. Escrow, renters, beacons,
 * caravans, expansions and the audit log all hang off {@code PlotDeleteEvent},
 * so every deletion comes through here: the right thread, one logged failure
 * path, and the per-reason post-steps in one table (#127).
 */
public final class PlotDeletionService {

    /**
     * Why a plot is being deleted. The single place a reason opts into extra
     * work — today only {@link #UNCLAIM} recalculates the owner's claim blocks,
     * matching the post-step {@code SelectionService} used to carry inline.
     */
    public enum DeletionReason {
        UNCLAIM(true),
        STAFF(false),
        UPKEEP(false),
        BAN_WIPE(false),
        MERGE(false),
        ARENA_STAGING(false);

        private final boolean invalidateOwnerClaimBlocks;

        DeletionReason(boolean invalidateOwnerClaimBlocks) {
            this.invalidateOwnerClaimBlocks = invalidateOwnerClaimBlocks;
        }

        public boolean invalidateOwnerClaimBlocks() {
            return invalidateOwnerClaimBlocks;
        }
    }

    /** Outcome of a delete attempt; {@code error} carries the store failure when {@code removed} is false. */
    public record Result(boolean removed, @Nullable Throwable error) {
        static final Result OK = new Result(true, null);
        static final Result SKIPPED = new Result(false, null);
    }

    private final AegisGuard plugin;
    private final Log log;

    public PlotDeletionService(AegisGuard plugin) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "Deletion");
    }

    /**
     * Deletes {@code plot} for {@code reason}. Callers already on a legal tick
     * thread (every current call site) run inline; anything else hops to the
     * global region because {@code removePlot} fires {@code PlotDeleteEvent}
     * synchronously, and the hop reports {@link Result#OK} optimistically —
     * its failure is logged where it runs. Callers that transact on the
     * outcome (merges) must use {@link #delete(Plot, DeletionReason, UUID, java.util.function.Consumer)}
     * instead so a deferred failure still reaches them.
     *
     * @param actor who initiated the deletion, for future audit wiring; may be null
     */
    public Result delete(@Nullable Plot plot, @Nullable DeletionReason reason, @Nullable UUID actor) {
        if (plot == null || reason == null) return Result.SKIPPED;
        if (!onLegalThread(plot)) {
            AegisScheduler scheduler = plugin.scheduler();
            if (scheduler != null && scheduler.isAccepting()) {
                scheduler.runGlobal(() -> deleteNow(plot, reason, actor));
                return Result.OK;
            }
            // No scheduler to hop with (shutdown, unit tests) — attempt inline
            // exactly as the old call sites did.
        }
        return deleteNow(plot, reason, actor);
    }

    /**
     * Same deletion, but {@code onDone} always observes the real outcome —
     * inline on the calling thread when it is already legal, otherwise inside
     * the global-region task. Transaction callers (claim merges, server-zone
     * merges) continue or roll back there; player-facing follow-up must be
     * bounced back to the actor's thread with {@code plugin.runMain}.
     */
    public void delete(@Nullable Plot plot, @Nullable DeletionReason reason, @Nullable UUID actor,
                       java.util.function.Consumer<Result> onDone) {
        if (onDone == null) {
            delete(plot, reason, actor);
            return;
        }
        if (plot == null || reason == null) {
            onDone.accept(Result.SKIPPED);
            return;
        }
        if (!onLegalThread(plot)) {
            AegisScheduler scheduler = plugin.scheduler();
            if (scheduler != null && scheduler.isAccepting()) {
                scheduler.runGlobal(() -> onDone.accept(deleteNow(plot, reason, actor)));
                return;
            }
        }
        onDone.accept(deleteNow(plot, reason, actor));
    }

    /** Deletes every plot owned by {@code owner} (ban wipe). Returns the count removed. */
    public int deleteAllOwnedBy(@Nullable UUID owner, DeletionReason reason, @Nullable UUID actor) {
        if (owner == null || plugin.store() == null) return 0;
        int removed = 0;
        for (Plot plot : List.copyOf(plugin.store().getAllPlots())) {
            if (plot != null && owner.equals(plot.getOwner()) && delete(plot, reason, actor).removed()) {
                removed++;
            }
        }
        return removed;
    }

    private Result deleteNow(Plot plot, DeletionReason reason, UUID actor) {
        if (plugin.store() == null) return Result.SKIPPED;
        // Group treasury is real Vault money — settle it before the row goes
        // away so it is paid back or moved, never dropped (#183).
        if (plot.isGroupPlot() && plot.getTreasuryBalance() > 0.0D && plugin.groupTreasury() != null) {
            Safe.run(() -> plugin.groupTreasury().settleOnPlotDeletion(plot, reason),
                    "PlotDeletionService.settleTreasury");
        }
        // Free the group's link once the deletion is durable — the queued
        // DELETE committed (SQL) or the flush carrying it landed (YML) — so a
        // failed write can't strand the group unlinked while the plot row
        // still exists (#199). detachPlot is a no-op unless this plot is the
        // linked one.
        try {
            plugin.store().removePlot(plot.getOwner(), plot.getPlotId(), () -> {
                if (plot.isGroupPlot() && plot.getGroupId() != null && plugin.groups() != null) {
                    Safe.run(() -> plugin.groups().detachPlot(plot.getGroupId(), plot.getPlotId()),
                            "PlotDeletionService.detachGroupPlot");
                }
            });
        } catch (Exception t) {
            String error = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            log.warn("log_plot_delete_failed",
                    "Plot deletion failed for {PLOT} ({REASON}): {ERROR}",
                    "PLOT", String.valueOf(plot.getPlotId()),
                    "REASON", reason.name(),
                    "ERROR", error);
            return new Result(false, t);
        }
        // Visit/like rows are keyed by plot id and otherwise live until cooldown
        // expiry. Drop them with the plot so a deleted id cannot keep growing
        // the ledger (#247).
        if (plugin.horizons() != null) {
            Safe.run(() -> plugin.horizons().removePlot(plot.getPlotId()),
                    "PlotDeletionService.horizonLedger");
        }
        if (reason.invalidateOwnerClaimBlocks()
                && !plot.isServerZone()
                && plugin.cfg() != null
                && plugin.cfg().raw().getBoolean("claim_blocks.enabled", true)
                && plugin.claimBlocks() != null) {
            plugin.claimBlocks().invalidateOwnerCache(plot.getOwner());
        }
        refundPurchaseIfUnclaim(plot, reason, actor);
        return Result.OK;
    }

    /**
     * {@code economy.refund_on_unclaim} / {@code economy.refund_percent}: an owner
     * voluntarily unclaiming gets back a share of the recorded purchase price
     * (#188). Only {@link DeletionReason#UNCLAIM} pays — staff deletes, upkeep
     * failure, ban wipes and merges never refund. Plots with no recorded price
     * (free, admin-created, or pre-1.4.5 claims) refund nothing.
     */
    private void refundPurchaseIfUnclaim(Plot plot, DeletionReason reason, UUID actor) {
        if (reason != DeletionReason.UNCLAIM) return;
        // The refund belongs to a voluntary owner unclaim only — a staff
        // member can delete through canDelete() but must not trigger a payout.
        if (actor == null || !actor.equals(plot.getOwner())) return;
        // ClaimBlocks land is live used area, never spent — deleting the plot
        // already returns 100% of it, so a refund on top would mint blocks (#198).
        if ("CLAIM_BLOCKS".equalsIgnoreCase(plot.getPurchaseCurrency())) return;
        // The refund belongs to whoever actually paid for the claim (#212):
        // after a gift, staff transfer, heir takeover, or server-zone convert
        // the owner no longer equals the payer and nothing is paid.
        double amount = com.aegisguard.economy.RefundMath.expectedRefund(plugin, plot, actor);
        if (amount <= 0.0D) return;
        double percent = com.aegisguard.economy.RefundMath.percent(plugin);
        double price = plot.getPurchasePrice();

        String currency = plot.getPurchaseCurrency();
        com.aegisguard.economy.Payouts.payOrQueue(plugin, plot.getOwner(), amount,
                "Unclaim refund");
        log.fine("log_unclaim_refund_paid",
                "Unclaim refund paid: {AMOUNT} to owner of {PLOT} ({PERCENT}% of {PRICE})",
                "AMOUNT", formatRefund(amount, currency), "PLOT", String.valueOf(plot.getPlotId()),
                "PERCENT", String.valueOf(percent), "PRICE", formatRefund(price, currency));

        if (actor != null && plugin.territoryLife() != null) {
            plugin.territoryLife().queueNoticeKey(actor, "unclaim_refund_paid",
                    "&aUnclaim refund: &f{AMOUNT}&a returned.",
                    Vars.of("AMOUNT", formatRefund(amount, currency)));
        }
    }

    private String formatRefund(double amount, String currency) {
        return com.aegisguard.economy.RefundMath.format(plugin, amount, currency);
    }

    private boolean onLegalThread(Plot plot) {
        try {
            if (Bukkit.isPrimaryThread()) return true;
        } catch (RuntimeException e) {
            // No server registered (unit tests) — treat as off the tick thread.
            Safe.note("PlotDeletionService.legalThread", e);
        }
        AegisScheduler scheduler = plugin.scheduler();
        if (scheduler == null || !scheduler.isFolia()) return false;
        World world = Safe.get(() -> plot.getWorldName() == null ? null : Bukkit.getWorld(plot.getWorldName()),
                null, "PlotDeletionService.world");
        if (world == null) return false;
        return scheduler.owns(new Location(world, plot.getX1(), 64, plot.getZ1()));
    }
}
