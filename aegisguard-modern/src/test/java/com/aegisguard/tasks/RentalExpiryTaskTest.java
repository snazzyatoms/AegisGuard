package com.aegisguard.tasks;

import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.territory.TerritoryLifeService.RentalContract;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #128 — the rental expiry pass, tested without a server. Behavior moved
 * verbatim out of {@code AegisGuard.startRentalExpiryTask}; the auto-renew
 * ordering is the #115 contract (renewals move the end time before eviction).
 */
class RentalExpiryTaskTest {

    private static final long NOW = 1_000_000_000L;
    private static final long REMINDER_MS = 86_400_000L; // 24 h

    private static final class FakePorts implements RentalExpiryTask.Ports {
        final Map<UUID, RentalContract> contracts = new HashMap<>();
        final List<String> ops = new ArrayList<>();
        int renewals;
        /** Test hook: auto-renew pushes this plot's end time forward. */
        Plot renewPlot;
        long renewTo;

        @Override public void retrySettlements() { ops.add("retrySettlements"); }
        @Override public int processAutoRenewals(long now) {
            ops.add("processAutoRenewals");
            if (renewPlot != null) {
                renewPlot.setRentEndTime(renewTo);
                com.aegisguard.territory.RentalRenewal.apply(contracts.get(renewPlot.getPlotId()), renewPlot, now);
            }
            return renewals;
        }
        @Override public RentalContract contract(UUID plotId) { return contracts.get(plotId); }
        @Override public void queueNoticeKey(UUID playerId, String key, String fallback, Map<String, String> vars) {
            ops.add("notice:" + key);
        }
        @Override public void markReminderSent(UUID plotId) {
            ops.add("reminded:" + plotId);
            RentalContract c = contracts.get(plotId);
            if (c != null) c.markReminderSent();
        }
        @Override public RentalContract removeContract(UUID plotId) {
            ops.add("removeContract:" + plotId);
            return contracts.remove(plotId);
        }
        @Override public void refundDeposit(RentalContract contract, String reason) {
            ops.add("refund:" + (contract == null ? "none" : contract.renterId()));
        }
        @Override public void logExpired(UUID plotId) { ops.add("log:" + plotId); }
        @Override public void messageRenter(UUID renterId) { ops.add("msgRenter:" + renterId); }
        @Override public void messageOwner(UUID ownerId) { ops.add("msgOwner:" + ownerId); }
    }

    private static Plot rentedPlot(UUID owner, UUID renter, long rentEnd) {
        Plot plot = new Plot(UUID.randomUUID(), owner, "Owner", "world", 0, 0, 16, 16);
        plot.setRenter(renter, rentEnd);
        return plot;
    }

    private static RentalContract contract(Plot plot, UUID owner, UUID renter, long expires, boolean reminded) {
        return new RentalContract(plot.getPlotId(), owner, renter, 10.0D, 5.0D, 7,
                NOW - 86_400_000L, expires, reminded, false);
    }

    private static RentalExpiryTask task(IDataStore store, FakePorts ports, Plot... plots) {
        when(store.getAllPlots()).thenReturn(List.of(plots));
        return new RentalExpiryTask(store, () -> REMINDER_MS, ports);
    }

    @Test
    void reminderSentOnceInsideWindow() {
        IDataStore store = mock(IDataStore.class);
        FakePorts ports = new FakePorts();
        UUID owner = UUID.randomUUID();
        UUID renter = UUID.randomUUID();
        Plot plot = rentedPlot(owner, renter, NOW + 3_600_000L); // ends in 1 h
        ports.contracts.put(plot.getPlotId(), contract(plot, owner, renter, NOW + 3_600_000L, false));
        RentalExpiryTask task = task(store, ports, plot);

        assertEquals(0, task.runOnce(NOW));
        assertTrue(ports.ops.contains("notice:rental_expire_soon_renter"));
        assertTrue(ports.ops.contains("notice:rental_expire_soon_owner"));
        assertTrue(ports.contracts.get(plot.getPlotId()).reminderSent());

        int noticesBefore = (int) ports.ops.stream().filter(o -> o.startsWith("notice:")).count();
        assertEquals(0, task.runOnce(NOW + 1_000L));
        int noticesAfter = (int) ports.ops.stream().filter(o -> o.startsWith("notice:")).count();
        assertEquals(noticesBefore, noticesAfter, "reminder fires once per rental");
    }

    @Test
    void expiredRentalEvictsRenterRefundsDepositAndMessagesBoth() {
        IDataStore store = mock(IDataStore.class);
        FakePorts ports = new FakePorts();
        UUID owner = UUID.randomUUID();
        UUID renter = UUID.randomUUID();
        Plot plot = rentedPlot(owner, renter, NOW - 1_000L); // already ended
        ports.contracts.put(plot.getPlotId(), contract(plot, owner, renter, NOW - 1_000L, true));

        int evicted = task(store, ports, plot).runOnce(NOW);

        assertEquals(1, evicted);
        assertNull(plot.getCurrentRenter());
        verify(store, times(1)).savePlot(plot);
        assertNull(ports.contracts.get(plot.getPlotId()), "contract removed on eviction");
        assertTrue(ports.ops.contains("refund:" + renter));
        assertTrue(ports.ops.contains("log:" + plot.getPlotId()));
        assertTrue(ports.ops.contains("msgRenter:" + renter));
        assertTrue(ports.ops.contains("msgOwner:" + owner));
    }

    @Test
    void unexpiredRentalIsKept() {
        IDataStore store = mock(IDataStore.class);
        FakePorts ports = new FakePorts();
        UUID renter = UUID.randomUUID();
        Plot plot = rentedPlot(UUID.randomUUID(), renter, NOW + 86_400_000L);
        assertEquals(0, task(store, ports, plot).runOnce(NOW));
        assertEquals(renter, plot.getCurrentRenter());
        verify(store, times(0)).savePlot(plot);
        assertTrue(ports.ops.stream().noneMatch(o -> o.startsWith("removeContract")));
    }

    @Test
    void autoRenewedRenterIsNotEvictedInSameTick() {
        IDataStore store = mock(IDataStore.class);
        FakePorts ports = new FakePorts();
        UUID owner = UUID.randomUUID();
        UUID renter = UUID.randomUUID();
        Plot plot = rentedPlot(owner, renter, NOW - 1_000L); // plot field says ended…
        RentalContract contract = contract(plot, owner, renter, NOW - 1_000L, true);
        ports.contracts.put(plot.getPlotId(), contract);
        // …but auto-renew extends both contract and plot before eviction reads them (#115).
        ports.renewPlot = plot;
        ports.renewTo = NOW + 604_800_000L;

        assertEquals(0, task(store, ports, plot).runOnce(NOW));
        assertEquals(renter, plot.getCurrentRenter(), "a renewed renter is never evicted in the same tick");
        assertTrue(ports.ops.stream().noneMatch(o -> o.startsWith("removeContract")));
    }
}
