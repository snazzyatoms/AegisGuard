package com.aegisguard.economy;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.territory.TerritoryLifeService;

/**
 * One-shot binding for purchase records written before payers existed (#212):
 * a record with a price but no payer binds to the current owner — unless the
 * territory activity log shows the plot was already sold or auctioned, in
 * which case the record stays unbound and can never refund. Runs from the
 * async boot block (store + activity log already loaded); idempotent, since
 * bound payers persist and unbound records simply re-evaluate.
 */
public final class RefundPayerMigration {

    private RefundPayerMigration() {}

    public static void run(AegisGuard plugin) {
        if (plugin == null || plugin.store() == null) return;
        int bound = 0;
        int denied = 0;
        for (Plot plot : plugin.store().getAllPlots()) {
            if (plot == null || plot.getPurchasePrice() <= 0.0
                    || plot.getPurchasePayer() != null) continue;
            if (hasSaleEvidence(plugin, plot)) {
                denied++;
                continue;
            }
            plot.recordPurchase(plot.getPurchasePrice(), plot.getPurchaseCurrency(),
                    plot.getOwner());
            plugin.store().savePlot(plot);
            bound++;
        }
        if ((bound > 0 || denied > 0) && plugin.console() != null) {
            plugin.console().info("log_refund_legacy_bound",
                    "Bound {COUNT} legacy purchase record(s) to their current owner; {DENIED} left unbound after recorded sales.",
                    "COUNT", String.valueOf(bound), "DENIED", String.valueOf(denied));
        }
    }

    /**
     * Any ownership handoff recorded in the territory log proves the current
     * owner did not pay the recorded price — binding it to them would mint
     * the seller's refund for the recipient (#212 review).
     */
    private static final java.util.Set<String> HANDOFF_TYPES = java.util.Set.of(
            "PLOT_SOLD", "AUCTION_SETTLED", "OWNERSHIP_TRANSFER_SETTLE",
            "SERVER_ZONE_CONVERT", "CLAIM_MERGE");

    private static boolean hasSaleEvidence(AegisGuard plugin, Plot plot) {
        TerritoryLifeService life = plugin.territoryLife();
        if (life == null) return false;
        for (TerritoryLifeService.ActivityEntry entry : life.activity(plot.getPlotId(), 200)) {
            if (entry == null) continue;
            if (HANDOFF_TYPES.contains(entry.type())) {
                return true;
            }
        }
        return false;
    }
}
