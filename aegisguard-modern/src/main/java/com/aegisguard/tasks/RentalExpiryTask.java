package com.aegisguard.tasks;

import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.territory.RentalRenewal;
import com.aegisguard.territory.TerritoryLifeService;
import com.aegisguard.territory.TerritoryLifeService.RentalContract;
import com.aegisguard.util.Vars;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.UUID;

/**
 * The recurring rental expiry pass, extracted from {@code AegisGuard} so the
 * eviction path is unit-testable (#128). The plugin class only schedules
 * {@link #runOnce(long)}; every dependency arrives through the ports.
 *
 * <p>Each cycle, in order: settlement retries, auto-renewals (#115 — they must
 * move the plot end time before this loop reads it), the expiry-soon reminder,
 * then eviction for plots past term: renter cleared, contract removed, deposit
 * refunded, activity logged, both parties messaged.
 */
public final class RentalExpiryTask {

    /** Values re-read by the caller each cycle so a config reload applies without restart. */
    public interface Settings {
        long reminderWindowMs();
    }

    public interface Ports {
        void retrySettlements();
        int processAutoRenewals(long now);
        @Nullable RentalContract contract(UUID plotId);
        void queueNoticeKey(UUID playerId, String key, String fallback, Map<String, String> vars);
        void markReminderSent(UUID plotId);
        @Nullable RentalContract removeContract(UUID plotId);
        void refundDeposit(@Nullable RentalContract contract, String reason);
        void logExpired(UUID plotId);
        void messageRenter(UUID renterId);
        void messageOwner(UUID ownerId);
    }

    private final IDataStore store;
    private final Settings settings;
    private final Ports ports;

    public RentalExpiryTask(IDataStore store, Settings settings, Ports ports) {
        this.store = store;
        this.settings = settings;
        this.ports = ports;
    }

    /** One scan. Returns the number of renters evicted. */
    public int runOnce(long now) {
        ports.retrySettlements();
        // Auto-renew must move the plot end time before this loop. Eviction reads that field.
        ports.processAutoRenewals(now);

        long reminderWindow = settings.reminderWindowMs();
        int evicted = 0;
        for (Plot plot : store.getAllPlots()) {
            if (plot == null || plot.getCurrentRenter() == null) continue;

            RentalContract contract = ports.contract(plot.getPlotId());
            if (contract != null && !contract.reminderSent() && contract.expiresAt() > now
                    && contract.expiresAt() - now <= reminderWindow) {
                ports.queueNoticeKey(contract.renterId(), "rental_expire_soon_renter",
                        "&eYour rental expires in less than {HOURS} hour(s). Use &b/ag rental renew&e.",
                        Vars.of("HOURS", String.valueOf(Math.max(1L, (contract.expiresAt() - now) / 3_600_000L))));
                ports.queueNoticeKey(contract.ownerId(), "rental_expire_soon_owner",
                        "&eA plot rental expires soon. Plot: &f{PLOT}",
                        Vars.of("PLOT", String.valueOf(plot.getPlotId())));
                ports.markReminderSent(plot.getPlotId());
            }
            // The contract is the source of truth for the end time — the
            // plot field is only a fallback so a missed sync can never
            // evict a renter who just paid (#115).
            if (RentalRenewal.stillWithinTerm(plot, now)
                    || (contract != null && contract.expiresAt() > now)) continue;

            UUID renterId = plot.getCurrentRenter();
            UUID ownerId = plot.getOwner();
            plot.clearRenter();
            store.savePlot(plot);
            evicted++;

            RentalContract expired = ports.removeContract(plot.getPlotId());
            ports.refundDeposit(expired, "Rental deposit refund after expiry");
            ports.logExpired(plot.getPlotId());

            ports.messageRenter(renterId);
            ports.messageOwner(ownerId);
        }
        return evicted;
    }
}
