package com.aegisguard.economy;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;

import java.util.UUID;

/**
 * Re-bases a plot's purchase record after a real sale (#212): the buyer
 * becomes the payer and the refundable basis becomes
 * {@code min(paidPrice, previousBasis)} — never more than the original
 * claimant paid, so reselling a free claim cannot mint a refund. Governed by
 * {@code economy.refund_after_sale}: REBASE (default) or NONE (a sale clears
 * the record outright).
 */
public final class PurchaseRebase {

    private PurchaseRebase() {}

    public static void afterSale(AegisGuard plugin, Plot plot, UUID buyerId,
                                 double paidPrice, Plot.PurchaseRecord previous) {
        if (plot == null) return;
        String mode = plugin == null || plugin.cfg() == null || plugin.cfg().raw() == null
                ? "REBASE"
                : plugin.cfg().raw().getString("economy.refund_after_sale", "REBASE");
        if (!"REBASE".equalsIgnoreCase(mode)) {
            plot.restorePurchaseRecord(null);
            return;
        }
        double base = previous == null ? 0.0D : previous.price();
        if (!(base > 0.0D) || !Double.isFinite(base)
                || "CLAIM_BLOCKS".equalsIgnoreCase(previous.currency())) {
            plot.restorePurchaseRecord(null);
            return;
        }
        double price = Math.min(Math.max(0.0D, paidPrice), base);
        if (!(price > 0.0D)) {
            plot.restorePurchaseRecord(null);
            return;
        }
        plot.recordPurchase(price, "VAULT", buyerId);
    }

    /**
     * Merge basis (#212): the survivor inherits the sum of what the merging
     * owner actually paid for both plots. A component paid by someone else
     * contributes nothing, and the merge fee never adds. A zero sum clears
     * the record outright so a stale payer cannot inherit the refund.
     */
    public static void afterMerge(Plot survivor, Plot absorbed, UUID mergingOwner) {
        if (survivor == null || mergingOwner == null) return;
        double basis = mergingBasis(survivor, mergingOwner)
                + mergingBasis(absorbed, mergingOwner);
        if (basis > 0.0D) {
            survivor.recordPurchase(basis, "VAULT", mergingOwner);
        } else {
            survivor.restorePurchaseRecord(null);
        }
    }

    private static double mergingBasis(Plot plot, UUID owner) {
        if (plot == null || !owner.equals(plot.getPurchasePayer())
                || "CLAIM_BLOCKS".equalsIgnoreCase(plot.getPurchaseCurrency())) {
            return 0.0D;
        }
        double price = plot.getPurchasePrice();
        return (price > 0.0D && Double.isFinite(price)) ? price : 0.0D;
    }
}
