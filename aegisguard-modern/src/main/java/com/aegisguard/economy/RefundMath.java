package com.aegisguard.economy;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;

import java.util.UUID;

/**
 * Shared arithmetic for {@code economy.refund_on_unclaim} (#188, payer-bound
 * #212): the clamped percent, the refund a given payer would see on this
 * exact plot state, and the formatted amount for messages. Used by the
 * deletion service, the unclaim confirm prompt, and the transfer notice.
 */
public final class RefundMath {

    private RefundMath() {}

    /** {@code economy.refund_percent} clamped to 0-100 (#212 — above 100 mints). */
    public static double percent(AegisGuard plugin) {
        if (plugin == null || plugin.cfg() == null) return 50.0D;
        double raw = plugin.cfg().raw().getDouble("economy.refund_percent", 50.0D);
        return Math.max(0.0D, Math.min(100.0D, raw));
    }

    /**
     * The amount a voluntary unclaim by {@code actor} would pay out right now,
     * or 0 when ineligible — mirrors {@code refundPurchaseIfUnclaim}'s gates:
     * refunds enabled, not ClaimBlocks land, payer == actor == owner, price
     * positive and finite.
     */
    public static double expectedRefund(AegisGuard plugin, Plot plot, UUID actor) {
        if (plugin == null || plot == null || actor == null) return 0.0D;
        if (plugin.cfg() == null
                || !plugin.cfg().raw().getBoolean("economy.refund_on_unclaim", true)) return 0.0D;
        if ("CLAIM_BLOCKS".equalsIgnoreCase(plot.getPurchaseCurrency())) return 0.0D;
        UUID payer = plot.getPurchasePayer();
        if (payer == null || !payer.equals(actor) || !payer.equals(plot.getOwner())) return 0.0D;
        double price = plot.getPurchasePrice();
        if (!(price > 0.0D) || !Double.isFinite(price)) return 0.0D;
        double amount = price * percent(plugin) / 100.0D;
        return (amount > 0.0D && Double.isFinite(amount)) ? amount : 0.0D;
    }

    /** {@code price * percent / 100} — the payout for a given basis. */
    public static double amount(double price, double percent) {
        return price * percent / 100.0D;
    }

    public static String format(AegisGuard plugin, double amount, String currency) {
        try {
            CurrencyType type = currency == null ? CurrencyType.VAULT
                    : CurrencyType.valueOf(currency);
            return plugin.eco().format(amount, type);
        } catch (RuntimeException e) {
            return EconomyManager.formatPlain(amount);
        }
    }
}
