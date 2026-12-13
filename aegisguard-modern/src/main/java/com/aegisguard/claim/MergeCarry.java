package com.aegisguard.claim;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.MarketStall;
import com.aegisguard.data.Plot;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Physical-asset carry for claim merges (#112 / #209): TradeStalls and travel
 * beacons on the absorbed plot must move to the surviving plot instead of
 * being deleted with it, and must be put back if the merge rolls back.
 * Shared by the player merge GUI and the staff server-zone merge so the two
 * paths cannot drift.
 */
public final class MergeCarry {

    private final AegisGuard plugin;
    private final Plot from;
    private final Plot to;
    private final List<MarketStall> stalls;
    private List<UUID> movedBeacons = List.of();
    private Plot.PurchaseRecord previousRecord;
    private boolean previousRecordCaptured;

    private MergeCarry(AegisGuard plugin, Plot from, Plot to) {
        this.plugin = plugin;
        this.from = from;
        this.to = to;
        this.stalls = new ArrayList<>(from.getStalls());
    }

    /** Captures the absorbed plot's stalls before {@link #apply()} moves them. */
    public static MergeCarry capture(AegisGuard plugin, Plot from, Plot to) {
        return new MergeCarry(plugin, from, to);
    }

    public List<MarketStall> stalls() {
        return stalls;
    }

    public List<UUID> movedBeacons() {
        return movedBeacons;
    }

    /** The survivor's purchase record before the merge re-based it (#212). */
    public void setPreviousRecord(Plot.PurchaseRecord record) {
        this.previousRecord = record;
        this.previousRecordCaptured = true;
    }

    /**
     * Moves the captured stalls and every beacon on {@code from} to {@code to}.
     * Call on the same thread the merge mutation runs on, before the delete.
     */
    public void apply() {
        for (MarketStall stall : stalls) to.addStall(stall);
        from.getStalls().clear();
        if (plugin.beacons() != null) {
            movedBeacons = plugin.beacons().reassignPlot(from.getPlotId(), to.getPlotId());
        }
    }

    /** Reverses {@link #apply()}: stalls, moved beacons, and the survivor's purchase record return. */
    public void rollback() {
        to.getStalls().removeAll(stalls);
        for (MarketStall stall : stalls) from.addStall(stall);
        if (plugin.beacons() != null && !movedBeacons.isEmpty()) {
            plugin.beacons().moveBeacons(movedBeacons, from.getPlotId());
        }
        if (previousRecordCaptured) {
            to.restorePurchaseRecord(previousRecord);
        }
    }
}
