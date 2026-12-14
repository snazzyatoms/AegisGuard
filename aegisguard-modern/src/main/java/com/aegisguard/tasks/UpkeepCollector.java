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
        /** Cap on missed periods charged in one scan (#243); production bounds it to the grace window. */
        default int maxArrearsPeriods() { return 1; }
        /** Opt-in: charge one period and reset the clock — the pre-#243 forgiveness behaviour. */
        default boolean forgiveArrears() { return false; }
    }

    public interface Ports {
        boolean vaultReady();
        boolean charge(UUID owner, double amount);
        void notifyDue(Plot plot, double amount);
        /** Owner notice when more than one period is outstanding (#243). */
        default void notifyArrears(Plot plot, double totalDue, long periods) {
            notifyDue(plot, totalDue);
        }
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

                // The clock is a paid-through date, not "time of last
                // payment": every missed period is owed, capped per scan so
                // the worst-case charge stays bounded (#243).
                long missed = overdueMs / intervalMs;
                if (settings.forgiveArrears()) {
                    missed = 1;
                } else {
                    missed = Math.min(missed, Math.max(1, settings.maxArrearsPeriods()));
                }

                long paidPeriods = 0;
                while (paidPeriods < missed && ports.charge(plot.getOwner(), upkeep)) {
                    paidPeriods++;
                }
                if (paidPeriods > 0) {
                    plot.setLastUpkeepPayment(settings.forgiveArrears()
                            ? now : lastPaid + paidPeriods * intervalMs);
                    store.savePlot(plot);
                    charged++;
                }
                // Still behind — warn the owner, but only enforce the
                // penalty once payments have been missed longer than the
                // grace window (missed time counts from the due date).
                long remaining = (now - plot.getLastUpkeepPayment()) / intervalMs;
                if (remaining <= 0) continue; // paid through the current period
                if (!lastNoticeAt.isCooling(plot.getId(), intervalMs)) {
                    lastNoticeAt.mark(plot.getId());
                    if (remaining > 1) {
                        ports.notifyArrears(plot, remaining * upkeep, remaining);
                    } else {
                        ports.notifyDue(plot, upkeep);
                    }
                }

                if (unclaim && now - plot.getLastUpkeepPayment() - intervalMs >= graceMs) {
                    ports.warnUnclaim(plot);
                    ports.unclaim(plot);
                }
            } catch (Exception t) {
                ports.warnPlotError(plot, t);
            }
        }

        // Notice entries for plots that no longer exist are dead weight —
        // drop them so the throttle map cannot grow forever.
        lastNoticeAt.entries().keySet().removeIf(id -> !seen.contains(id));
        return charged;
    }
}
