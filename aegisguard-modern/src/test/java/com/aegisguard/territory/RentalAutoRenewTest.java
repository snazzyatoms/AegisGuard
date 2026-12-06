package com.aegisguard.territory;

import com.aegisguard.data.Plot;
import com.aegisguard.territory.TerritoryLifeService.RentalContract;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression coverage for #115 on top of {@link RentalAutoRenewPassTest}:
 * an orphan contract (its plot was deleted) must never charge the renter, and
 * {@link RentalRenewal#apply} must keep the plot end time in lock-step with the
 * contract so the same-tick expiry pass cannot evict a renter who just paid.
 */
class RentalAutoRenewTest {

    @Test
    void orphanContractIsSkippedBeforeCharging() {
        UUID ownerId = UUID.randomUUID();
        UUID renterId = UUID.randomUUID();
        UUID missingPlotId = UUID.randomUUID();
        long now = System.currentTimeMillis();
        RentalContract contract = new RentalContract(
                missingPlotId, ownerId, renterId, 40.0D, 10.0D, 7, now - 1_000L, now - 1L, false, true);

        AtomicBoolean charged = new AtomicBoolean();
        RentalRenewal.Ledger ledger = new RentalRenewal.Ledger() {
            @Override public boolean has(UUID playerId, double amount) { return true; }
            @Override public boolean charge(UUID playerId, double amount) { charged.set(true); return true; }
            @Override public boolean deposit(UUID playerId, double amount) { return true; }
        };

        RentalRenewal.Result result = RentalRenewal.autoRenew(
                List.of(contract), List.of(), ledger, now, plot -> { });

        assertFalse(charged.get(), "renter was charged for a contract whose plot is gone");
        assertEquals(0, result.renewed());
        assertEquals(now - 1L, contract.expiresAt(), "orphan contract term must not extend");
    }

    @Test
    void applySyncsPlotEndTimeWithContract() {
        UUID ownerId = UUID.randomUUID();
        UUID renterId = UUID.randomUUID();
        long now = System.currentTimeMillis();
        Plot plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 16, 16);
        plot.setRenter(renterId, now - 1L);
        RentalContract contract = new RentalContract(
                plot.getPlotId(), ownerId, renterId, 40.0D, 10.0D, 7, now - 1_000L, now - 1L, false, true);

        RentalRenewal.apply(contract, plot, now);

        assertTrue(contract.expiresAt() > now);
        assertEquals(contract.expiresAt(), plot.getRentEndTime(),
                "plot end time must mirror the contract so the expiry pass keeps the renter");
        assertTrue(RentalRenewal.stillWithinTerm(plot, now));
    }

    @Test
    void paidAutoRenewSavesThePlotBeforeReturning() {
        UUID ownerId = UUID.randomUUID();
        UUID renterId = UUID.randomUUID();
        long now = System.currentTimeMillis();
        Plot plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 16, 16);
        plot.setRenter(renterId, now - 1L);
        RentalContract contract = new RentalContract(
                plot.getPlotId(), ownerId, renterId, 40.0D, 10.0D, 7, now - 1_000L, now - 1L, false, true);

        AtomicInteger saves = new AtomicInteger();
        RentalRenewal.Ledger ledger = new RentalRenewal.Ledger() {
            @Override public boolean has(UUID playerId, double amount) { return true; }
            @Override public boolean charge(UUID playerId, double amount) { return true; }
            @Override public boolean deposit(UUID playerId, double amount) { return true; }
        };

        RentalRenewal.Result result = RentalRenewal.autoRenew(
                List.of(contract), List.of(plot), ledger, now, p -> saves.incrementAndGet());

        assertEquals(1, result.renewed());
        assertEquals(1, saves.get(), "renewed plot must be persisted before the pass returns");
        assertEquals(List.of(plot), result.plotsToSave());
        assertTrue(RentalRenewal.stillWithinTerm(plot, now));
    }
}
