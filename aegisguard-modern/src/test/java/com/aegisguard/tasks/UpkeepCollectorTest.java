package com.aegisguard.tasks;

import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.territory.TerritoryLifeService;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #128 — the upkeep collection pass, tested without a server. Behavior moved
 * verbatim out of {@code AegisGuard.startUpkeepTask}; the cases cover the bugs
 * that shipped untested there (#40, #113, #114).
 */
class UpkeepCollectorTest {

    private static final long NOW = 1_000_000_000L;
    private static final long INTERVAL_MS = 86_400_000L; // 24 h
    private static final long GRACE_MS = 604_800_000L;   // 7 d

    private static final class FakeSettings implements UpkeepCollector.Settings {
        boolean moduleOn = true;
        double cost = 5.0D;
        long intervalMs = INTERVAL_MS;
        long graceMs = GRACE_MS;
        boolean unclaim = false;

        @Override public boolean moduleOn() { return moduleOn; }
        @Override public double costPerPlot() { return cost; }
        @Override public long intervalMs() { return intervalMs; }
        @Override public long graceMs() { return graceMs; }
        @Override public boolean unclaimOnFail() { return unclaim; }
    }

    private static final class FakePorts implements UpkeepCollector.Ports {
        boolean vaultReady = true;
        boolean chargeOk = true;
        int charges;
        final List<UUID> chargedOwners = new ArrayList<>();
        int notices;
        int unclaims;
        int warnUnclaims;
        int warnErrors;

        @Override public boolean vaultReady() { return vaultReady; }
        @Override public boolean charge(UUID owner, double amount) {
            charges++;
            chargedOwners.add(owner);
            return chargeOk;
        }
        @Override public void notifyDue(Plot plot, double amount) { notices++; }
        @Override public void unclaim(Plot plot) { unclaims++; }
        @Override public void warnUnclaim(Plot plot) { warnUnclaims++; }
        @Override public void warnPlotError(Plot plot, Throwable t) { warnErrors++; }
    }

    private static Plot plot(UUID owner, long lastPaid) {
        Plot plot = new Plot(UUID.randomUUID(), owner, "Owner", "world", 0, 0, 16, 16);
        plot.setLastUpkeepPayment(lastPaid);
        return plot;
    }

    private static UpkeepCollector collector(IDataStore store, FakeSettings s, FakePorts p, Plot... plots) {
        when(store.getAllPlots()).thenReturn(List.of(plots));
        return new UpkeepCollector(store, s, p);
    }

    @Test
    void moduleOffDoesNothing() {
        IDataStore store = mock(IDataStore.class);
        FakeSettings s = new FakeSettings();
        FakePorts p = new FakePorts();
        s.moduleOn = false;
        collector(store, s, p, plot(UUID.randomUUID(), NOW - INTERVAL_MS * 10)).runOnce(NOW);
        assertEquals(0, p.charges);
    }

    @Test
    void vaultNotReadyDoesNothing() {
        IDataStore store = mock(IDataStore.class);
        FakeSettings s = new FakeSettings();
        FakePorts p = new FakePorts();
        p.vaultReady = false;
        collector(store, s, p, plot(UUID.randomUUID(), NOW - INTERVAL_MS * 10)).runOnce(NOW);
        assertEquals(0, p.charges);
    }

    @Test
    void zeroCostDoesNothing() {
        IDataStore store = mock(IDataStore.class);
        FakeSettings s = new FakeSettings();
        FakePorts p = new FakePorts();
        s.cost = 0.0D;
        collector(store, s, p, plot(UUID.randomUUID(), NOW - INTERVAL_MS * 10)).runOnce(NOW);
        assertEquals(0, p.charges);
    }

    @Test
    void zeroTimestampIsInitializedNotCharged() {
        IDataStore store = mock(IDataStore.class);
        FakeSettings s = new FakeSettings();
        FakePorts p = new FakePorts();
        Plot plot = plot(UUID.randomUUID(), 0L);
        int charged = collector(store, s, p, plot).runOnce(NOW);
        assertEquals(0, charged);
        assertEquals(0, p.charges, "first check initializes the clock, never charges (#114)");
        assertEquals(NOW, plot.getLastUpkeepPayment());
        verify(store, times(1)).savePlot(plot);
    }

    @Test
    void notDueIsSkipped() {
        IDataStore store = mock(IDataStore.class);
        FakeSettings s = new FakeSettings();
        FakePorts p = new FakePorts();
        collector(store, s, p, plot(UUID.randomUUID(), NOW - 1_000L)).runOnce(NOW);
        assertEquals(0, p.charges);
    }

    @Test
    void dueAndPaidUpdatesTimestampAndSaves() {
        IDataStore store = mock(IDataStore.class);
        FakeSettings s = new FakeSettings();
        FakePorts p = new FakePorts();
        UUID owner = UUID.randomUUID();
        Plot plot = plot(owner, NOW - INTERVAL_MS - 1_000L);
        int charged = collector(store, s, p, plot).runOnce(NOW);
        assertEquals(1, charged);
        assertEquals(1, p.charges);
        assertEquals(List.of(owner), p.chargedOwners);
        assertEquals(NOW, plot.getLastUpkeepPayment());
        verify(store).savePlot(plot);
    }

    @Test
    void dueAndUnpaidWithinGraceNotifiesOnceAndKeepsPlot() {
        IDataStore store = mock(IDataStore.class);
        FakeSettings s = new FakeSettings();
        FakePorts p = new FakePorts();
        p.chargeOk = false;
        Plot plot = plot(UUID.randomUUID(), NOW - INTERVAL_MS - 1_000L);
        UpkeepCollector collector = collector(store, s, p, plot);

        collector.runOnce(NOW);
        collector.runOnce(NOW + 1_000L); // still inside the same interval

        assertEquals(1, p.notices, "the notice is throttled to once per interval");
        assertEquals(0, p.unclaims);
    }

    @Test
    void pastGraceWithUnclaimOnFailRemovesPlot() {
        IDataStore store = mock(IDataStore.class);
        FakeSettings s = new FakeSettings();
        FakePorts p = new FakePorts();
        s.unclaim = true;
        p.chargeOk = false;
        Plot plot = plot(UUID.randomUUID(), NOW - INTERVAL_MS - GRACE_MS - 1_000L);
        collector(store, s, p, plot).runOnce(NOW);
        assertEquals(1, p.warnUnclaims);
        assertEquals(1, p.unclaims);
    }

    @Test
    void pastGraceWithUnclaimOffKeepsPlot() {
        IDataStore store = mock(IDataStore.class);
        FakeSettings s = new FakeSettings();
        FakePorts p = new FakePorts();
        s.unclaim = false;
        p.chargeOk = false;
        collector(store, s, p, plot(UUID.randomUUID(), NOW - INTERVAL_MS - GRACE_MS - 1_000L)).runOnce(NOW);
        assertEquals(0, p.unclaims);
        assertEquals(1, p.notices);
    }

    @Test
    void dueWithinGraceIsNotYetUnclaimed() {
        IDataStore store = mock(IDataStore.class);
        FakeSettings s = new FakeSettings();
        FakePorts p = new FakePorts();
        s.unclaim = true;
        p.chargeOk = false;
        // One interval + one ms past due — inside grace.
        collector(store, s, p, plot(UUID.randomUUID(), NOW - INTERVAL_MS - 1_000L)).runOnce(NOW);
        assertEquals(0, p.unclaims);
    }

    @Test
    void serverZoneIsNeverChargedOrUnclaimed() {
        IDataStore store = mock(IDataStore.class);
        FakeSettings s = new FakeSettings();
        FakePorts p = new FakePorts();
        s.unclaim = true;
        Plot zone = new Plot(UUID.randomUUID(), Plot.SERVER_OWNER_UUID, "Server", "world", 0, 0, 16, 16);
        zone.setLastUpkeepPayment(NOW - INTERVAL_MS - GRACE_MS - 1_000L);
        collector(store, s, p, zone).runOnce(NOW);
        assertEquals(0, p.charges);
        assertEquals(0, p.unclaims);
        assertEquals(0, p.notices);
    }

    @Test
    void onePlotThrowingDoesNotStopTheScan() {
        IDataStore store = mock(IDataStore.class);
        FakeSettings s = new FakeSettings();
        FakePorts p = new FakePorts();
        Plot bad = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 16, 16) {
            @Override public long getLastUpkeepPayment() { throw new IllegalStateException("boom"); }
        };
        Plot good = plot(UUID.randomUUID(), NOW - INTERVAL_MS - 1_000L);
        int charged = collector(store, s, p, bad, good).runOnce(NOW);
        assertEquals(1, p.warnErrors);
        assertEquals(1, charged, "the healthy plot is still charged");
    }

    @Test
    void noticeMapIsPrunedForDeletedPlots() {
        IDataStore store = mock(IDataStore.class);
        FakeSettings s = new FakeSettings();
        FakePorts p = new FakePorts();
        p.chargeOk = false;
        Plot gone = plot(UUID.randomUUID(), NOW - INTERVAL_MS - 1_000L);
        UpkeepCollector collector = collector(store, s, p, gone);
        collector.runOnce(NOW); // stamps a notice for `gone`

        // Next scan: the plot is gone from the store — its throttle entry must go too.
        when(store.getAllPlots()).thenReturn(List.of());
        Plot fresh = plot(UUID.randomUUID(), NOW - INTERVAL_MS - 1_000L);
        when(store.getAllPlots()).thenReturn(List.of(fresh));
        collector.runOnce(NOW + 1_000L);
        assertEquals(2, p.notices);
        // `gone` reappearing later must not inherit a stale throttle entry.
        when(store.getAllPlots()).thenReturn(List.of(gone));
        collector.runOnce(NOW + 2_000L);
        assertEquals(3, p.notices, "a deleted plot's throttle entry is pruned, not kept");
    }
}
