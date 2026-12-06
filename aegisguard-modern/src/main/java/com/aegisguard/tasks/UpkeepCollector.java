package com.aegisguard.tasks;

import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.util.CooldownMap;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * The recurring upkeep collection pass, extracted from {@code AegisGuard}
 * so the money path is unit-testable (#128). The plugin class only schedules
 * {@link #runOnce(long)}; every dependency arrives through the ports.
 *
 * <p>Each cycle, in order: module/vault/cost gates, then per plot — legacy
 * timestamp initialization (#114), due check, charge, throttled owner notice,
 * and the grace-period unclaim. One failing plot never stops the scan.
 */
public final class UpkeepCollector {

    /** Values re-read by the caller each cycle so a config reload applies without restart (#113). */
    public interface Settings {
        boolean moduleOn();
        double costPerPlot();
        long intervalMs();
        long graceMs();
        boolean unclaimOnFail();
    }

    public interface Ports {
        boolean vaultReady();
        boolean charge(UUID owner, double amount);
        void notifyDue(Plot plot, double amount);
        void unclaim(Plot plot);
        void warnUnclaim(Plot plot);
        void warnPlotError(@Nullable Plot plot, Throwable t);
    }

    private final IDataStore store;
    private final Settings settings;
    private final Ports ports;
    /** Per-plot throttle on the unpaid notice, moved from {@code AegisGuard.lastUpkeepNoticeAt}. */
    private final CooldownMap<UUID> lastNoticeAt = new CooldownMap<>();

    public UpkeepCollector(IDataStore store, Settings settings, Ports ports) {
        this.store = store;
        this.settings = settings;
        this.ports = ports;
    }

    /** One scan. Returns the number of plots charged successfully. */
    public int runOnce(long now) {
        if (!settings.moduleOn()) return 0;
        if (!ports.vaultReady()) return 0;
        double upkeep = settings.costPerPlot();
        if (upkeep <= 0) return 0;

        long intervalMs = settings.intervalMs();
        long graceMs = settings.graceMs();
        boolean unclaim = settings.unclaimOnFail();
        int charged = 0;
        Set<UUID> seen = new HashSet<>();

        for (Plot plot : store.getAllPlots()) {
            try {
                if (plot == null || plot.getOwner() == null) continue;
                seen.add(plot.getId());
                // Server zones are admin-managed land — never taxed or unclaimed.
                if (plot.isServerZone()) continue;

                long lastPaid = plot.getLastUpkeepPayment();
                if (lastPaid <= 0L) {
                    // Legacy/restored rows have no payment clock —
                    // persist the start time once or every scan would
                    // reset it and the plot could never become due
                    // (#114). No charge on this first check.
                    plot.setLastUpkeepPayment(now);
                    store.savePlot(plot);
                    continue;
                }
                long overdueMs = now - lastPaid;
                if (overdueMs < intervalMs) continue; // not due yet

                boolean paid = ports.charge(plot.getOwner(), upkeep);

                if (paid) {
                    plot.setLastUpkeepPayment(now);
                    store.savePlot(plot);
                    charged++;
                    continue;
                }

                // Failed charge — warn the owner, but only enforce the
                // penalty once payments have been missed longer than the
                // grace window (missed time counts from the due date).
                if (!lastNoticeAt.isCooling(plot.getId(), intervalMs)) {
                    lastNoticeAt.mark(plot.getId());
                    ports.notifyDue(plot, upkeep);
                }

                if (unclaim && overdueMs - intervalMs >= graceMs) {
                    ports.warnUnclaim(plot);
                    ports.unclaim(plot);
                }
            } catch (Throwable t) {
                ports.warnPlotError(plot, t);
            }
        }

        // Notice entries for plots that no longer exist are dead weight —
        // drop them so the throttle map cannot grow forever.
        lastNoticeAt.entries().keySet().removeIf(id -> !seen.contains(id));
        return charged;
    }
}
