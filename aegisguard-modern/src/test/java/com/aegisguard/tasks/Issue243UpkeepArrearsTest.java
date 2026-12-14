package com.aegisguard.tasks;

import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.tasks.UpkeepPrepay.Result;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #243 — the payment clock is a paid-through date: every missed upkeep period
 * is charged (bounded per scan), partial funds advance only what was paid, and
 * prepay cannot skip arrears.
 */
class Issue243UpkeepArrearsTest {

    private static final long NOW = 10_000_000_000L;
    private static final long INTERVAL_MS = 86_400_000L;
    private static final double COST = 5.0D;

    private static final class FakeSettings implements UpkeepCollector.Settings {
        boolean forgive = false;
        int maxArrears = Integer.MAX_VALUE;

        @Override public boolean moduleOn() { return true; }
        @Override public double costPerPlot() { return COST; }
        @Override public long intervalMs() { return INTERVAL_MS; }
        @Override public long graceMs() { return 7 * INTERVAL_MS; }
        @Override public boolean unclaimOnFail() { return false; }
        @Override public int maxArrearsPeriods() { return maxArrears; }
        @Override public boolean forgiveArrears() { return forgive; }
    }

    private static final class FakePorts implements UpkeepCollector.Ports {
        int funds = Integer.MAX_VALUE;   // charges succeed while funds remain
        int attempts;
        int collected;
        int arrearsNotices;
        int notices;
        double lastNoticeAmount;
        long lastNoticePeriods;

        @Override public boolean vaultReady() { return true; }
        @Override public boolean charge(UUID owner, double amount) {
            attempts++;
            if (funds <= 0) return false;
            funds--;
            collected++;
            return true;
        }
        @Override public void notifyDue(Plot plot, double amount) {
            notices++;
            lastNoticeAmount = amount;
        }
        @Override public void notifyArrears(Plot plot, double totalDue, long periods) {
            arrearsNotices++;
            lastNoticeAmount = totalDue;
            lastNoticePeriods = periods;
        }
        @Override public void unclaim(Plot plot) { }
        @Override public void warnUnclaim(Plot plot) { }
        @Override public void warnPlotError(Plot plot, Throwable t) { }
    }

    private static Plot plot(UUID owner, long lastPaid) {
        Plot plot = new Plot(UUID.randomUUID(), owner, "Owner", "world", 0, 0, 16, 16);
        plot.setLastUpkeepPayment(lastPaid);
        return plot;
    }

    private static UpkeepCollector collector(FakeSettings s, FakePorts p, Plot plot) {
        IDataStore store = mock(IDataStore.class);
        when(store.getAllPlots()).thenReturn(List.of(plot));
        return new UpkeepCollector(store, s, p);
    }

    private static UpkeepPrepay prepay(FakeSettings s, FakePorts p, Plot plot) {
        IDataStore store = mock(IDataStore.class);
        when(store.getAllPlots()).thenReturn(List.of(plot));
        return new UpkeepPrepay(store, s, p, null, () -> false, () -> 3);
    }

    @Test
    void everyMissedPeriodIsChargedWhenFundsAllow() {
        FakeSettings s = new FakeSettings();
        FakePorts p = new FakePorts();
        long base = NOW - 8 * INTERVAL_MS;
        Plot plot = plot(UUID.randomUUID(), base);

        int charged = collector(s, p, plot).runOnce(NOW);

        assertEquals(1, charged);
        assertEquals(8, p.collected, "8 missed periods = 8 charges, not 1");
        assertEquals(base + 8 * INTERVAL_MS, plot.getLastUpkeepPayment(),
                "the clock is a paid-through date, not the charge time");
        assertEquals(0, p.arrearsNotices + p.notices, "fully caught up - no warning");
    }

    @Test
    void arrearsCapBoundsASingleScan() {
        FakeSettings s = new FakeSettings();
        s.maxArrears = 3;
        FakePorts p = new FakePorts();
        long base = NOW - 8 * INTERVAL_MS;
        Plot plot = plot(UUID.randomUUID(), base);

        collector(s, p, plot).runOnce(NOW);

        assertEquals(3, p.collected, "the per-scan cap bounds total exposure");
        assertEquals(base + 3 * INTERVAL_MS, plot.getLastUpkeepPayment());
        assertEquals(1, p.arrearsNotices, "still-behind owners get the arrears notice");
        assertEquals(5 * COST, p.lastNoticeAmount);
        assertEquals(5, p.lastNoticePeriods);
    }

    @Test
    void partialFundsAdvanceOnlyPaidPeriods() {
        FakeSettings s = new FakeSettings();
        FakePorts p = new FakePorts();
        p.funds = 3;
        long base = NOW - 8 * INTERVAL_MS;
        Plot plot = plot(UUID.randomUUID(), base);

        int charged = collector(s, p, plot).runOnce(NOW);

        assertEquals(1, charged);
        assertEquals(3, p.collected);
        assertEquals(4, p.attempts, "charging stops at the first failure");
        assertEquals(base + 3 * INTERVAL_MS, plot.getLastUpkeepPayment());
        assertEquals(1, p.arrearsNotices);
        assertEquals(5, p.lastNoticePeriods);
    }

    @Test
    void forgiveArrearsRestoresTheOldClockReset() {
        FakeSettings s = new FakeSettings();
        s.forgive = true;
        FakePorts p = new FakePorts();
        Plot plot = plot(UUID.randomUUID(), NOW - 8 * INTERVAL_MS);

        collector(s, p, plot).runOnce(NOW);

        assertEquals(1, p.collected, "forgiveness charges a single period");
        assertEquals(NOW, plot.getLastUpkeepPayment());
    }

    @Test
    void prepayRefusesWhileArrearsAreOutstanding() {
        FakeSettings s = new FakeSettings();
        FakePorts p = new FakePorts();
        UUID owner = UUID.randomUUID();
        Plot plot = plot(owner, NOW - 3 * INTERVAL_MS);

        assertEquals(Result.ARREARS_DUE, prepay(s, p, plot).prepay(plot, owner, NOW));
        assertEquals(0, p.attempts, "a refused prepay charges nothing");
        assertEquals(3, prepay(s, p, plot).arrearsPeriods(plot, NOW));
    }

    @Test
    void prepayOnACurrentPlotStillWorks() {
        FakeSettings s = new FakeSettings();
        FakePorts p = new FakePorts();
        UUID owner = UUID.randomUUID();
        Plot plot = plot(owner, NOW - INTERVAL_MS / 2);

        assertEquals(Result.SUCCESS, prepay(s, p, plot).prepay(plot, owner, NOW));
        assertEquals(NOW + INTERVAL_MS / 2, plot.getLastUpkeepPayment());
    }

    @Test
    void prepayForgivenessKeepsTheOldRebase() {
        FakeSettings s = new FakeSettings();
        s.forgive = true;
        FakePorts p = new FakePorts();
        UUID owner = UUID.randomUUID();
        Plot plot = plot(owner, NOW - 3 * INTERVAL_MS);

        assertEquals(Result.SUCCESS, prepay(s, p, plot).prepay(plot, owner, NOW));
        assertEquals(1, p.collected);
        assertEquals(NOW, plot.getLastUpkeepPayment());
    }

    /** Recurrence: randomized (overdue, funds) pairs — charged == advanced x cost. */
    @Test
    void chargedAmountAlwaysMatchesPeriodsAdvanced() {
        long seed = 0x243L;
        for (int i = 0; i < 200; i++) {
            seed = seed * 6364136223846793005L + 1442695040888963407L;
            int missedHint = (int) (Math.abs(seed >> 33) % 12) + 1;
            seed = seed * 6364136223846793005L + 1442695040888963407L;
            int funds = (int) (Math.abs(seed >> 33) % (missedHint + 2));
            seed = seed * 6364136223846793005L + 1442695040888963407L;
            int cap = (int) (Math.abs(seed >> 33) % (missedHint + 1)) + 1;

            FakeSettings s = new FakeSettings();
            s.maxArrears = cap;
            FakePorts p = new FakePorts();
            p.funds = funds;
            long base = NOW - missedHint * INTERVAL_MS;
            Plot plot = plot(UUID.randomUUID(), base);

            collector(s, p, plot).runOnce(NOW);

            long advanced = (plot.getLastUpkeepPayment() - base) / INTERVAL_MS;
            long expected = Math.min(Math.min(missedHint, cap), funds);
            assertEquals(expected, advanced,
                    "missed=" + missedHint + " cap=" + cap + " funds=" + funds);
            assertEquals(expected * COST, p.collected * COST,
                    "every charge bought exactly one period");
            assertTrue(plot.getLastUpkeepPayment() <= NOW + INTERVAL_MS,
                    "never paid beyond the current period");
        }
    }
}
