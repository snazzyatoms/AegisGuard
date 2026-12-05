package com.aegisguard.territory;

import com.aegisguard.data.Plot;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rental tick auto-renews, then evicts whatever is still past its plot end time.
 * A paid auto-renew has to survive that second step.
 */
class RentalAutoRenewPassTest {

    private static final long DAY = 86_400_000L;

    @Test
    void paidAutoRenewKeepsTheRenterWhenExpiryRunsInTheSameTick() {
        long now = 1_700_000_000_000L;
        UUID ownerId = UUID.randomUUID();
        UUID renterId = UUID.randomUUID();
        UUID otherRenter = UUID.randomUUID();
        UUID futureRenter = UUID.randomUUID();

        Plot renewed = rentedPlot(ownerId, renterId, now - 5_000L);
        Plot lapsed = rentedPlot(ownerId, otherRenter, now - 5_000L);
        Plot future = rentedPlot(ownerId, futureRenter, now + 3 * DAY);

        TerritoryLifeService.RentalContract renewedContract = contract(
                renewed, ownerId, renterId, 40.0D, 15.0D, 1, now - DAY, now - 5_000L, true, true);
        TerritoryLifeService.RentalContract lapsedContract = contract(
                lapsed, ownerId, otherRenter, 40.0D, 15.0D, 1, now - DAY, now - 5_000L, true, false);
        TerritoryLifeService.RentalContract futureContract = contract(
                future, ownerId, futureRenter, 40.0D, 15.0D, 7, now, now + 3 * DAY, true, true);

        Books books = new Books();
        books.set(renterId, 100.0D);
        books.set(otherRenter, 100.0D);
        books.set(futureRenter, 100.0D);
        List<Plot> saved = new ArrayList<>();

        RentalRenewal.Pass pass = RentalRenewal.run(
                List.of(renewedContract, lapsedContract, futureContract),
                List.of(renewed, lapsed, future),
                books, now, saved::add);

        for (Plot expired : pass.expired()) expired.clearRenter();

        assertEquals(1, pass.renewals().renewed());
        assertEquals(renterId, renewed.getCurrentRenter());
        assertEquals(now + DAY, renewed.getRentEndTime());
        assertEquals(renewed.getRentEndTime(), renewedContract.expiresAt());
        assertFalse(renewedContract.reminderSent());
        assertTrue(renewedContract.autoRenew());
        assertEquals(15.0D, renewedContract.deposit(), 0.0D);
        assertEquals(60.0D, books.balance(renterId), 0.0D);
        assertEquals(40.0D, books.balance(ownerId), 0.0D);
        assertEquals(1, books.charges(renterId));
        assertEquals(1, books.deposits(ownerId));
        assertEquals(List.of(renewed), saved);
        assertEquals(List.of(renewed), pass.renewals().plotsToSave());
        assertTrue(pass.renewals().settlements().isEmpty());
        assertEquals(List.of("rental_auto_renewed_renter", "rental_auto_renewed_owner"),
                pass.renewals().notices().stream().map(RentalRenewal.Notice::key).toList());
        assertEquals("1", pass.renewals().notices().get(0).placeholders().get("DAYS"));

        assertNull(lapsed.getCurrentRenter());
        assertEquals(0L, lapsed.getRentEndTime());
        assertEquals(100.0D, books.balance(otherRenter), 0.0D);
        assertEquals(now - 5_000L, lapsedContract.expiresAt());

        assertEquals(futureRenter, future.getCurrentRenter());
        assertEquals(now + 3 * DAY, future.getRentEndTime());
        assertEquals(now + 3 * DAY, futureContract.expiresAt());
        assertEquals(0, books.charges(futureRenter));
        assertTrue(futureContract.reminderSent());
    }

    @Test
    void manualRenewWritesTheSamePlotEndAsAutoRenew() {
        long now = 1_700_000_000_000L;
        UUID ownerId = UUID.randomUUID();
        UUID renterId = UUID.randomUUID();
        Plot manualPlot = rentedPlot(ownerId, renterId, now - 1_000L);
        Plot autoPlot = rentedPlot(ownerId, renterId, now - 1_000L);
        TerritoryLifeService.RentalContract manual = contract(
                manualPlot, ownerId, renterId, 25.0D, 5.0D, 7, now - DAY, now - 1_000L, true, true);
        TerritoryLifeService.RentalContract auto = contract(
                autoPlot, ownerId, renterId, 25.0D, 5.0D, 7, now - DAY, now - 1_000L, true, true);

        RentalRenewal.apply(manual, manualPlot, now);
        Books books = new Books();
        books.set(renterId, 25.0D);
        RentalRenewal.Pass pass = RentalRenewal.run(
                List.of(auto), List.of(autoPlot), books, now, plot -> {});

        assertTrue(pass.expired().isEmpty());
        assertEquals(manual.expiresAt(), auto.expiresAt());
        assertEquals(manualPlot.getRentEndTime(), autoPlot.getRentEndTime());
        assertEquals(now + 7 * DAY, manualPlot.getRentEndTime());
        assertEquals(renterId, manualPlot.getCurrentRenter());
        assertEquals(renterId, autoPlot.getCurrentRenter());
    }

    @Test
    void earlyManualRenewStacksOnTheExistingEnd() {
        long now = 1_700_000_000_000L;
        UUID ownerId = UUID.randomUUID();
        UUID renterId = UUID.randomUUID();
        long currentEnd = now + 3 * DAY;
        Plot plot = rentedPlot(ownerId, renterId, currentEnd);
        TerritoryLifeService.RentalContract contract = contract(
                plot, ownerId, renterId, 10.0D, 2.0D, 7, now - DAY, currentEnd, true, false);

        RentalRenewal.apply(contract, plot, now);

        assertEquals(currentEnd + 7 * DAY, contract.expiresAt());
        assertEquals(contract.expiresAt(), plot.getRentEndTime());
        assertEquals(renterId, plot.getCurrentRenter());
        assertFalse(contract.reminderSent());
        assertTrue(RentalRenewal.stillWithinTerm(plot, now));
    }

    @Test
    void insufficientFundsLeavesTheRentalForEvictionAndDoesNotCharge() {
        long now = 1_700_000_000_000L;
        UUID ownerId = UUID.randomUUID();
        UUID renterId = UUID.randomUUID();
        Plot plot = rentedPlot(ownerId, renterId, now - 1_000L);
        TerritoryLifeService.RentalContract contract = contract(
                plot, ownerId, renterId, 40.0D, 15.0D, 1, now - DAY, now - 1_000L, false, true);
        Books books = new Books();
        books.set(renterId, 1.0D);

        RentalRenewal.Pass pass = RentalRenewal.run(List.of(contract), List.of(plot), books, now, plotSaved -> {
            throw new AssertionError("a failed auto-renew must not persist a new end time");
        });

        assertEquals(0, pass.renewals().renewed());
        assertEquals(List.of(plot), pass.expired());
        assertEquals(renterId, plot.getCurrentRenter());
        assertEquals(now - 1_000L, plot.getRentEndTime());
        assertEquals(now - 1_000L, contract.expiresAt());
        assertEquals(1.0D, books.balance(renterId), 0.0D);
        assertEquals(0.0D, books.balance(ownerId), 0.0D);
        assertEquals(0, books.charges(renterId));
        assertEquals(List.of("rental_auto_renew_insufficient"),
                pass.renewals().notices().stream().map(RentalRenewal.Notice::key).toList());
    }

    @Test
    void ownerPayoutFailureRefundsRentAndStillExpires() {
        long now = 1_700_000_000_000L;
        UUID ownerId = UUID.randomUUID();
        UUID renterId = UUID.randomUUID();
        Plot plot = rentedPlot(ownerId, renterId, now - 1_000L);
        TerritoryLifeService.RentalContract contract = contract(
                plot, ownerId, renterId, 40.0D, 15.0D, 1, now - DAY, now - 1_000L, false, true);
        Books books = new Books();
        books.failDepositsTo = ownerId;
        books.set(renterId, 40.0D);

        RentalRenewal.Pass pass = RentalRenewal.run(List.of(contract), List.of(plot), books, now, plotSaved -> {
            throw new AssertionError("time must not be added when the owner is not paid");
        });

        assertEquals(List.of(plot), pass.expired());
        assertEquals(now - 1_000L, contract.expiresAt());
        assertEquals(now - 1_000L, plot.getRentEndTime());
        assertEquals(40.0D, books.balance(renterId), 0.0D);
        assertEquals(0.0D, books.balance(ownerId), 0.0D);
        assertTrue(pass.renewals().settlements().isEmpty());
        assertEquals(List.of("rental_auto_renew_payment_failed"),
                pass.renewals().notices().stream().map(RentalRenewal.Notice::key).toList());
    }

    @Test
    void ownerPayoutFailureQueuesTheRentWhenTheRefundAlsoFails() {
        long now = 1_700_000_000_000L;
        UUID ownerId = UUID.randomUUID();
        UUID renterId = UUID.randomUUID();
        Plot plot = rentedPlot(ownerId, renterId, now - 1_000L);
        TerritoryLifeService.RentalContract contract = contract(
                plot, ownerId, renterId, 40.0D, 15.0D, 1, now - DAY, now - 1_000L, false, true);
        Books books = new Books();
        books.failDepositsTo = ownerId;
        books.failDepositsToRenter = renterId;
        books.set(renterId, 40.0D);

        RentalRenewal.Pass pass = RentalRenewal.run(List.of(contract), List.of(plot), books, now, ignored -> {});

        assertEquals(List.of(plot), pass.expired());
        assertEquals(now - 1_000L, contract.expiresAt());
        assertEquals(0.0D, books.balance(renterId), 0.0D);
        assertEquals(1, pass.renewals().settlements().size());
        RentalRenewal.QueuedSettlement settlement = pass.renewals().settlements().get(0);
        assertEquals(renterId, settlement.playerId());
        assertEquals(40.0D, settlement.amount(), 0.0D);
        assertEquals("Failed auto-renew refund", settlement.reason());
    }

    private static Plot rentedPlot(UUID ownerId, UUID renterId, long end) {
        Plot plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 16, 16);
        plot.setRenter(renterId, end);
        return plot;
    }

    private static TerritoryLifeService.RentalContract contract(Plot plot, UUID ownerId, UUID renterId,
                                                                double rent, double deposit, int days,
                                                                long started, long expires, boolean reminded,
                                                                boolean autoRenew) {
        return new TerritoryLifeService.RentalContract(
                plot.getPlotId(), ownerId, renterId, rent, deposit, days, started, expires, reminded, autoRenew);
    }

    private static final class Books implements RentalRenewal.Ledger {
        private final Map<UUID, Double> balances = new HashMap<>();
        private final List<String> ops = new ArrayList<>();
        private UUID failDepositsTo;
        private UUID failDepositsToRenter;

        void set(UUID playerId, double amount) {
            balances.put(playerId, amount);
        }

        double balance(UUID playerId) {
            return balances.getOrDefault(playerId, 0.0D);
        }

        int charges(UUID playerId) {
            return count("charge:" + playerId);
        }

        int deposits(UUID playerId) {
            return count("deposit:" + playerId);
        }

        private int count(String op) {
            int n = 0;
            for (String seen : ops) if (op.equals(seen)) n++;
            return n;
        }

        @Override
        public boolean has(UUID playerId, double amount) {
            return balance(playerId) + 1.0e-9D >= amount;
        }

        @Override
        public boolean charge(UUID playerId, double amount) {
            ops.add("charge:" + playerId);
            if (!has(playerId, amount)) return false;
            balances.put(playerId, balance(playerId) - amount);
            return true;
        }

        @Override
        public boolean deposit(UUID playerId, double amount) {
            ops.add("deposit:" + playerId);
            if (playerId != null && (playerId.equals(failDepositsTo) || playerId.equals(failDepositsToRenter))) {
                return false;
            }
            balances.merge(playerId, amount, Double::sum);
            return true;
        }
    }
}
