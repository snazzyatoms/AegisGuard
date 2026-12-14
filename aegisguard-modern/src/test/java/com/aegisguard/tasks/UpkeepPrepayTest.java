package com.aegisguard.tasks;

import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #184 — the Plot Status "pay upkeep early" path. Covers the bugs that
 * shipped in {@code PlotStatusGUI}: non-owners spending the owner's money,
 * uncapped repeat clicks, and payments that reset instead of extending
 * coverage.
 */
class UpkeepPrepayTest {

    private static final long NOW = 1_000_000_000L;
    private static final long INTERVAL_MS = 86_400_000L; // 24 h

    private static final class FakeSettings implements UpkeepCollector.Settings {
        boolean moduleOn = true;
        double cost = 5.0D;
        long intervalMs = INTERVAL_MS;

        @Override public boolean moduleOn() { return moduleOn; }
        @Override public double costPerPlot() { return cost; }
        @Override public long intervalMs() { return intervalMs; }
        @Override public long graceMs() { return 0L; }
        @Override public boolean unclaimOnFail() { return false; }
    }

    private static final class FakePorts implements UpkeepCollector.Ports {
        boolean vaultReady = true;
        boolean chargeOk = true;
        int charges;
        final List<UUID> chargedAccounts = new ArrayList<>();

        @Override public boolean vaultReady() { return vaultReady; }
        @Override public boolean charge(UUID owner, double amount) {
            charges++;
            chargedAccounts.add(owner);
            return chargeOk;
        }
        @Override public void notifyDue(Plot plot, double amount) { }
        @Override public void unclaim(Plot plot) { }
        @Override public void warnUnclaim(Plot plot) { }
        @Override public void warnPlotError(Plot plot, Throwable t) { }
    }

    private final IDataStore store = mock(IDataStore.class);
    private final FakeSettings settings = new FakeSettings();
    private final FakePorts ports = new FakePorts();
    private final AtomicBoolean allowManager = new AtomicBoolean(false);
    private final AtomicInteger maxPeriods = new AtomicInteger(1);
    private final java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong(NOW);
    private final UpkeepPrepay prepay = new UpkeepPrepay(store, settings, ports, null,
            allowManager::get, maxPeriods::get,
            new com.aegisguard.util.CooldownMap<>(256, 3_600_000L, clock::get));

    private static Plot plot(UUID owner, long lastPaid) {
        Plot plot = new Plot(UUID.randomUUID(), owner, "Owner", "world", 0, 0, 16, 16);
        plot.setLastUpkeepPayment(lastPaid);
        return plot;
    }

    @Test
    void nonOwnerIsRefusedAndNeverCharged() {
        Plot plot = plot(UUID.randomUUID(), NOW - INTERVAL_MS / 2);
        assertEquals(UpkeepPrepay.Result.NOT_OWNER,
                prepay.prepay(plot, UUID.randomUUID(), NOW));
        assertEquals(0, ports.charges);
        verify(store, never()).savePlot(plot);
    }

    @Test
    void nonOwnerRefusedEvenWhenManagerPrepayEnabledWithoutPermission() {
        allowManager.set(true);
        Plot plot = plot(UUID.randomUUID(), NOW - INTERVAL_MS / 2);
        // hasPermission resolves false without a live plugin — no MANAGE grant.
        assertEquals(UpkeepPrepay.Result.NOT_OWNER,
                prepay.prepay(plot, UUID.randomUUID(), NOW));
        assertEquals(0, ports.charges);
    }

    @Test
    void ownerPrepayExtendsCoverageByOneInterval() {
        UUID owner = UUID.randomUUID();
        Plot plot = plot(owner, NOW - INTERVAL_MS / 2); // mid-period
        assertEquals(UpkeepPrepay.Result.SUCCESS, prepay.prepay(plot, owner, NOW));
        assertEquals(1, ports.charges);
        assertEquals(List.of(owner), ports.chargedAccounts);
        // Extends from the previous payment date, not reset to now.
        assertEquals(NOW - INTERVAL_MS / 2 + INTERVAL_MS, plot.getLastUpkeepPayment());
        verify(store).savePlot(plot);
    }

    @Test
    void overduePrepayIsRefusedUntilTheCollectorSettlesArrears() {
        UUID owner = UUID.randomUUID();
        Plot plot = plot(owner, NOW - INTERVAL_MS * 5); // long overdue
        // #243 — prepay can no longer skip back-due periods; the collector
        // charges them on its scan instead.
        assertEquals(UpkeepPrepay.Result.ARREARS_DUE, prepay.prepay(plot, owner, NOW));
        assertEquals(0, ports.charges);
        assertEquals(NOW - INTERVAL_MS * 5, plot.getLastUpkeepPayment());
    }

    @Test
    void secondImmediateClickHitsCooldown() {
        UUID owner = UUID.randomUUID();
        Plot plot = plot(owner, NOW - INTERVAL_MS / 2);
        // Cap high enough that the click-cooldown is what refuses the repeat.
        maxPeriods.set(5);
        assertEquals(UpkeepPrepay.Result.SUCCESS, prepay.prepay(plot, owner, clock.get()));
        assertEquals(UpkeepPrepay.Result.COOLDOWN, prepay.prepay(plot, owner, clock.addAndGet(500L)));
        assertEquals(1, ports.charges);
    }

    @Test
    void repeatPrepayBeyondCapIsRefused() {
        UUID owner = UUID.randomUUID();
        Plot plot = plot(owner, NOW - INTERVAL_MS / 2);
        assertEquals(UpkeepPrepay.Result.SUCCESS, prepay.prepay(plot, owner, clock.get()));
        // Outside the click cooldown but already one period ahead — cap is 1.
        assertEquals(UpkeepPrepay.Result.NOT_DUE,
                prepay.prepay(plot, owner, clock.addAndGet(3_000L)));
        assertEquals(1, ports.charges, "the capped click must not charge again");
    }

    @Test
    void higherCapPermitsDeeperPrepayment() {
        maxPeriods.set(2);
        UUID owner = UUID.randomUUID();
        Plot plot = plot(owner, NOW - INTERVAL_MS / 2);
        assertEquals(UpkeepPrepay.Result.SUCCESS, prepay.prepay(plot, owner, clock.get()));
        assertEquals(UpkeepPrepay.Result.SUCCESS, prepay.prepay(plot, owner, clock.addAndGet(3_000L)));
        assertEquals(2, ports.charges);
        // Third click exceeds two periods ahead.
        assertEquals(UpkeepPrepay.Result.NOT_DUE,
                prepay.prepay(plot, owner, clock.addAndGet(3_000L)));
        assertEquals(2, ports.charges);
    }

    @Test
    void moduleOffServerZoneAndZeroCostAreRefused() {
        UUID owner = UUID.randomUUID();
        Plot plot = plot(owner, NOW - INTERVAL_MS / 2);

        settings.moduleOn = false;
        assertEquals(UpkeepPrepay.Result.DISABLED, prepay.prepay(plot, owner, NOW));
        settings.moduleOn = true;

        Plot zone = new Plot(UUID.randomUUID(), Plot.SERVER_OWNER_UUID, "Server", "world", 0, 0, 16, 16);
        zone.setLastUpkeepPayment(NOW - INTERVAL_MS / 2);
        assertEquals(UpkeepPrepay.Result.DISABLED, prepay.prepay(zone, Plot.SERVER_OWNER_UUID, NOW));

        settings.cost = 0.0D;
        assertEquals(UpkeepPrepay.Result.DISABLED, prepay.prepay(plot, owner, clock.addAndGet(3_000L)));

        assertEquals(0, ports.charges);
    }

    @Test
    void vaultNotReadyOrFailedChargeKeepsClock() {
        UUID owner = UUID.randomUUID();
        Plot plot = plot(owner, NOW - INTERVAL_MS / 2);

        ports.vaultReady = false;
        assertEquals(UpkeepPrepay.Result.DISABLED, prepay.prepay(plot, owner, NOW));
        ports.vaultReady = true;

        ports.chargeOk = false;
        assertEquals(UpkeepPrepay.Result.CHARGE_FAILED, prepay.prepay(plot, owner, clock.addAndGet(3_000L)));
        assertEquals(NOW - INTERVAL_MS / 2, plot.getLastUpkeepPayment(),
                "a failed charge must not move the payment clock");
        verify(store, never()).savePlot(plot);
    }

    @Test
    void rejectedClicksDoNotConsumeTheOwnerCooldown() {
        UUID owner = UUID.randomUUID();
        Plot plot = plot(owner, NOW - INTERVAL_MS / 2);
        UUID visitor = UUID.randomUUID();
        // A visitor spam-clicking Plot Status must not burn the plot's
        // prepay cooldown — only an authorized payer's real attempt may.
        for (int i = 0; i < 5; i++) {
            assertEquals(UpkeepPrepay.Result.NOT_OWNER, prepay.prepay(plot, visitor, NOW));
        }
        assertEquals(UpkeepPrepay.Result.SUCCESS, prepay.prepay(plot, owner, NOW));
    }

    @Test
    void collectorDoesNotRechargeUntilExtendedDate() {
        UUID owner = UUID.randomUUID();
        Plot plot = plot(owner, NOW - INTERVAL_MS / 2);
        long extendedDue = plot.getLastUpkeepPayment() + INTERVAL_MS;
        assertEquals(UpkeepPrepay.Result.SUCCESS, prepay.prepay(plot, owner, NOW));
        long newDue = plot.getLastUpkeepPayment() + INTERVAL_MS;
        assertEquals(extendedDue + INTERVAL_MS, newDue);

        // The shared clock means the collector sees the plot as paid
        // through the extended date — no second charge inside it.
        when(store.getAllPlots()).thenReturn(List.of(plot));
        UpkeepCollector collector = new UpkeepCollector(store, settings, ports);
        ports.charges = 0;
        collector.runOnce(newDue - 1L);
        assertEquals(0, ports.charges);
        collector.runOnce(newDue + 1L);
        assertEquals(1, ports.charges, "collector charges once the extended coverage lapses");
    }
}
