package com.aegisguard.tasks;

import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.util.CooldownMap;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

/**
 * Early ("prepay") upkeep payments from the Plot Status menu, extracted so
 * the money path is unit-testable (#184). Rules:
 *
 * <ul>
 *   <li>Module/zone/cost gates first — no charge when the collector would
 *       never run on this plot.</li>
 *   <li>Only the plot owner pays by default, from the owner's account. When
 *       {@code upkeep.allow_manager_prepay} is enabled, a member with the
 *       {@code MANAGE} permission may prepay from <em>their own</em> account
 *       instead — never silently from the owner's.</li>
 *   <li>Prepayment is capped at {@code upkeep.max_prepaid_periods} periods
 *       ahead so repeat clicks cannot pour money into already-covered time.</li>
 *   <li>A successful payment extends coverage — the payment clock moves to
 *       {@code max(lastPaid, now - interval) + interval}, never backwards.</li>
 *   <li>A per-plot click cooldown absorbs double-click races.</li>
 * </ul>
 */
public final class UpkeepPrepay {

    public enum Result {
        SUCCESS,
        /** Module off, server zone, non-positive cost, or vault unavailable. */
        DISABLED,
        /** Non-owner without the manager-prepay allowance. */
        NOT_OWNER,
        /** Already prepaid to the configured cap. */
        NOT_DUE,
        /** Vault rejected the charge. */
        CHARGE_FAILED,
        /** Same plot clicked again inside the cooldown window. */
        COOLDOWN,
        /** Missed periods must be collected by the upkeep scan first (#243). */
        ARREARS_DUE
    }

    private static final long CLICK_COOLDOWN_MS = 2_000L;

    private final IDataStore store;
    private final UpkeepCollector.Settings settings;
    private final UpkeepCollector.Ports ports;
    private final Plugin plugin;
    private final BooleanSupplier allowManagerPrepay;
    private final IntSupplier maxPrepaidPeriods;
    private final CooldownMap<UUID> recentClicks;

    public UpkeepPrepay(IDataStore store,
                        UpkeepCollector.Settings settings,
                        UpkeepCollector.Ports ports,
                        @Nullable Plugin plugin,
                        BooleanSupplier allowManagerPrepay,
                        IntSupplier maxPrepaidPeriods) {
        this(store, settings, ports, plugin, allowManagerPrepay, maxPrepaidPeriods, new CooldownMap<>());
    }

    /** Test seam — lets tests drive the click cooldown from a virtual clock. */
    UpkeepPrepay(IDataStore store,
                 UpkeepCollector.Settings settings,
                 UpkeepCollector.Ports ports,
                 @Nullable Plugin plugin,
                 BooleanSupplier allowManagerPrepay,
                 IntSupplier maxPrepaidPeriods,
                 CooldownMap<UUID> recentClicks) {
        this.store = store;
        this.settings = settings;
        this.ports = ports;
        this.plugin = plugin;
        this.allowManagerPrepay = allowManagerPrepay;
        this.maxPrepaidPeriods = maxPrepaidPeriods;
        this.recentClicks = recentClicks;
    }

    /**
     * Attempt one early upkeep payment. {@code payer} is the clicking player;
     * the owner is charged unless the manager-prepay allowance applies.
     */
    public Result prepay(@Nullable Plot plot, @Nullable UUID payer, long now) {
        if (plot == null || payer == null) return Result.DISABLED;
        if (!settings.moduleOn() || plot.isServerZone()) return Result.DISABLED;
        double cost = settings.costPerPlot();
        if (cost <= 0.0D || !ports.vaultReady()) return Result.DISABLED;
        UUID charged;
        if (plot.isOwner(payer)) {
            charged = plot.getOwner();
        } else if (allowManagerPrepay.getAsBoolean()
                && plot.hasPermission(payer, "MANAGE", plugin)) {
            // Managers may only ever spend their own money, never the owner's.
            charged = payer;
        } else {
            return Result.NOT_OWNER;
        }
        if (charged == null) return Result.DISABLED;
        long arrears = arrearsPeriods(plot, now);
        if (arrears > 0) return Result.ARREARS_DUE; // the collector settles back-due periods
        if (!canExtend(plot, now)) return Result.NOT_DUE;
        // Reserve the click only once the payer is authorized and the plot can
        // extend — rejected clicks must not consume the owner's cooldown.
        if (!recentClicks.tryAcquire(plot.getPlotId(), CLICK_COOLDOWN_MS)) return Result.COOLDOWN;

        if (!ports.charge(charged, cost)) return Result.CHARGE_FAILED;

        long lastPaid = plot.getLastUpkeepPayment();
        plot.setLastUpkeepPayment(Math.max(lastPaid, now - settings.intervalMs()) + settings.intervalMs());
        store.savePlot(plot);
        return Result.SUCCESS;
    }

    /**
     * Missed upkeep periods outstanding on {@code plot} — 0 when the clock is
     * fresh, the plot is current, or {@code upkeep.forgive_arrears} is on (#243).
     */
    public long arrearsPeriods(@Nullable Plot plot, long now) {
        if (plot == null || settings.forgiveArrears()) return 0L;
        long interval = settings.intervalMs();
        long lastPaid = plot.getLastUpkeepPayment();
        if (interval <= 0L || lastPaid <= 0L) return 0L;
        return Math.max(0L, (now - lastPaid) / interval);
    }

    /**
     * Whether another prepay period may be stacked right now — the same cap
     * {@link #prepay} enforces, exposed so menus can hide the prompt. Paid
     * coverage ends at {@code lastPaid + interval}; prepaying may not push it
     * beyond {@code maxPrepaidPeriods} intervals ahead of now.
     */
    public boolean canExtend(@Nullable Plot plot, long now) {
        if (plot == null) return false;
        long interval = settings.intervalMs();
        if (interval <= 0L) return false;
        long lastPaid = plot.getLastUpkeepPayment();
        if (lastPaid <= 0L) return true;
        long cap = Math.max(1, maxPrepaidPeriods.getAsInt());
        return lastPaid + interval <= now + cap * interval;
    }

    /** Timestamp the plot is covered through (the next due date). */
    public long paidThrough(@Nullable Plot plot) {
        if (plot == null) return 0L;
        long lastPaid = plot.getLastUpkeepPayment();
        return lastPaid <= 0L ? 0L : lastPaid + settings.intervalMs();
    }
}
