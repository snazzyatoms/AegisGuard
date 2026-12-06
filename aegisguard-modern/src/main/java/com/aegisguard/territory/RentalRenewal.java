package com.aegisguard.territory;

import com.aegisguard.data.Plot;
import com.aegisguard.territory.TerritoryLifeService.RentalContract;
import com.aegisguard.util.Vars;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * One renew path for manual renewal and Vault auto-renew.
 * Both must extend the contract and copy {@code expiresAt} onto the plot:
 * the rental task evicts from {@link Plot#getRentEndTime()}, so a contract-only
 * extension charges the renter and then removes them in the same tick.
 */
public final class RentalRenewal {

    /** Vault-shaped payments keyed by player id, so the tick can run without a server. */
    public interface Ledger {
        boolean has(UUID playerId, double amount);
        boolean charge(UUID playerId, double amount);
        boolean deposit(UUID playerId, double amount);
    }

    public record Notice(UUID playerId, String key, String fallback, Map<String, String> placeholders) {
        public Notice {
            placeholders = placeholders == null || placeholders.isEmpty() ? Map.of() : Map.copyOf(placeholders);
        }
    }

    public record QueuedSettlement(UUID playerId, double amount, String reason) {}

    public record Result(int renewed, List<Notice> notices, List<QueuedSettlement> settlements, List<Plot> plotsToSave) {
        public Result {
            notices = notices == null ? List.of() : List.copyOf(notices);
            settlements = settlements == null ? List.of() : List.copyOf(settlements);
            plotsToSave = plotsToSave == null ? List.of() : List.copyOf(plotsToSave);
        }

        static Result empty() {
            return new Result(0, List.of(), List.of(), List.of());
        }
    }

    /** Auto-renew outcome plus the plots the same tick should still evict. */
    public record Pass(Result renewals, List<Plot> expired) {
        public Pass {
            renewals = renewals == null ? Result.empty() : renewals;
            expired = expired == null ? List.of() : List.copyOf(expired);
        }
    }

    private RentalRenewal() {}

    /**
     * Extends {@code contract} from {@code now} and mirrors the new end onto {@code plot}
     * when the plot is still loaded. Callers persist the plot.
     */
    public static void apply(RentalContract contract, Plot plot, long now) {
        if (contract == null) return;
        contract.extendFrom(now);
        if (plot != null) plot.setRentEndTime(contract.expiresAt());
    }

    /** Same predicate the rental task uses after auto-renew: a future plot end keeps the renter. */
    public static boolean stillWithinTerm(Plot plot, long now) {
        return plot != null && plot.getRentEndTime() > now;
    }

    /**
     * Charges due auto-renew contracts, pays the owner, then {@link #apply} so the plot
     * end time matches the contract before the expiry pass runs.
     * {@code savePlot} is invoked for each plot whose end time moved, before this returns.
     */
    public static Result autoRenew(Collection<RentalContract> contracts, Collection<Plot> plots,
                                   Ledger ledger, long now, Consumer<Plot> savePlot) {
        if (ledger == null || contracts == null || contracts.isEmpty()) return Result.empty();
        Map<UUID, Plot> byId = index(plots);
        int renewed = 0;
        List<Notice> notices = new ArrayList<>();
        List<QueuedSettlement> settlements = new ArrayList<>();
        List<Plot> toSave = new ArrayList<>();
        for (RentalContract contract : List.copyOf(contracts)) {
            if (contract == null || !contract.autoRenew() || contract.expiresAt() > now) continue;
            Plot plot = byId.get(contract.plotId());
            // Orphan contract — the plot is gone; never charge the renter (#115).
            if (plot == null) continue;
            UUID renterId = contract.renterId();
            UUID ownerId = contract.ownerId();
            if (!ledger.has(renterId, contract.rent()) || !ledger.charge(renterId, contract.rent())) {
                notices.add(new Notice(renterId, "rental_auto_renew_insufficient",
                        "&cAuto-renew failed: insufficient funds. Your rental expires soon.", Vars.of()));
                continue;
            }
            if (!ledger.deposit(ownerId, contract.rent())) {
                if (!ledger.deposit(renterId, contract.rent())) {
                    settlements.add(new QueuedSettlement(renterId, contract.rent(), "Failed auto-renew refund"));
                }
                notices.add(new Notice(renterId, "rental_auto_renew_payment_failed",
                        "&cAuto-renew payment failed. No time was added.", Vars.of()));
                continue;
            }
            apply(contract, plot, now);
            toSave.add(plot);
            if (savePlot != null) savePlot.accept(plot);
            renewed++;
            Map<String, String> days = Vars.of("DAYS", String.valueOf(contract.termDays()));
            notices.add(new Notice(renterId, "rental_auto_renewed_renter",
                    "&aRental auto-renewed for &e{DAYS} day(s)&a.", days));
            notices.add(new Notice(ownerId, "rental_auto_renewed_owner",
                    "&aA rental contract auto-renewed for &e{DAYS} day(s)&a.", days));
        }
        return new Result(renewed, notices, settlements, toSave);
    }

    /**
     * One rental tick: auto-renew due contracts, then list plots whose end time is still past
     * {@code now}. The scheduler evicts only the returned plots.
     */
    public static Pass run(Collection<RentalContract> contracts, Collection<Plot> plots,
                           Ledger ledger, long now, Consumer<Plot> savePlot) {
        Result renewals = autoRenew(contracts, plots, ledger, now, savePlot);
        List<Plot> expired = new ArrayList<>();
        if (plots != null) {
            for (Plot plot : plots) {
                if (plot == null || plot.getCurrentRenter() == null) continue;
                if (stillWithinTerm(plot, now)) continue;
                expired.add(plot);
            }
        }
        return new Pass(renewals, expired);
    }

    private static Map<UUID, Plot> index(Collection<Plot> plots) {
        Map<UUID, Plot> byId = new LinkedHashMap<>();
        if (plots == null) return byId;
        for (Plot plot : plots) {
            if (plot != null && plot.getPlotId() != null) byId.put(plot.getPlotId(), plot);
        }
        return byId;
    }
}
