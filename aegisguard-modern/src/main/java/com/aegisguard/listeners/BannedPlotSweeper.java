package com.aegisguard.listeners;

import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Removes plots owned by banned players. The lookup may run on any thread.
 * {@code removePlot} fires the synchronous {@code PlotDeleteEvent}, so the
 * actual removals are handed to {@code onGlobalRegion} and must not run on
 * the calling thread (#105, #126).
 */
public final class BannedPlotSweeper {

    private BannedPlotSweeper() {}

    /**
     * @param bannedOwnerIds owners whose plots should be removed
     * @param store          plot store; only {@code getPlots} is used
     * @param deleter        removes one plot — routes through
     *                       {@link com.aegisguard.territory.PlotDeletionService} so the
     *                       escrow teardown in {@code PlotDeleteEvent} always runs (#127)
     * @param onGlobalRegion receives one task that performs every removal; the task
     *                       is not run by this method
     * @return how many plots the scheduled task will remove; {@code 0} schedules nothing
     */
    public static int sweep(Collection<UUID> bannedOwnerIds, IDataStore store,
                            Consumer<Plot> deleter, Consumer<Runnable> onGlobalRegion) {
        if (bannedOwnerIds == null || bannedOwnerIds.isEmpty() || store == null
                || deleter == null || onGlobalRegion == null) {
            return 0;
        }

        List<Plot> doomed = new ArrayList<>();
        Set<UUID> seenOwners = new HashSet<>();
        Set<UUID> seenPlots = new HashSet<>();
        for (UUID owner : bannedOwnerIds) {
            if (owner == null || !seenOwners.add(owner)) continue;
            List<Plot> plots;
            try {
                plots = store.getPlots(owner);
            } catch (RuntimeException ignored) {
                continue;
            }
            if (plots == null || plots.isEmpty()) continue;
            for (Plot plot : plots) {
                if (plot == null || plot.getPlotId() == null || plot.getOwner() == null) continue;
                if (!seenPlots.add(plot.getPlotId())) continue;
                doomed.add(plot);
            }
        }
        if (doomed.isEmpty()) return 0;

        List<Plot> snapshot = List.copyOf(doomed);
        onGlobalRegion.accept(() -> {
            for (Plot plot : snapshot) {
                deleter.accept(plot);
            }
        });
        return snapshot.size();
    }
}
