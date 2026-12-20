package com.aegisguard.claimblocks;

import com.aegisguard.AegisGuard;
import com.aegisguard.claimblocks.ClaimBlockExchangeService.ExchangeOverview;
import com.aegisguard.claimblocks.ClaimBlockExchangeService.Result;
import com.aegisguard.claimblocks.ClaimBlockExchangeService.ResultType;
import com.aegisguard.claimblocks.ClaimBlockExchangeService.Side;
import com.aegisguard.economy.EconomyManager;
import com.aegisguard.util.Vars;
import org.bukkit.entity.Player;

import java.util.Locale;

/**
 * Player-facing text for the ClaimBlock exchange (#245).
 * {@link ClaimBlockExchangeService} returns typed {@link Result} values;
 * this class is the only place those outcomes become chat.
 */
public final class ExchangeMessages {

    private ExchangeMessages() {}

    /**
     * Vault money text. Uses {@code plugin.eco().formatMoney} when an economy
     * manager is present, and {@link EconomyManager#formatPlain} only when it is not.
     */
    public static String formatMoney(AegisGuard plugin, double amount) {
        if (plugin == null || plugin.eco() == null) return EconomyManager.formatPlain(amount);
        return plugin.eco().formatMoney(amount);
    }

    public static void send(AegisGuard plugin, Player player, Result result) {
        if (plugin == null || player == null || result == null || plugin.msg() == null) return;
        switch (result.type()) {
            case OK -> plugin.msg().send(player, result.side() == Side.SELL
                            ? "claimblocks_exchange_sold"
                            : "claimblocks_exchange_bought",
                    Vars.of(
                            "BLOCKS", Long.toString(result.blocks()),
                            "AMOUNT", formatMoney(plugin, result.total()),
                            "AVAILABLE", Long.toString(result.available())));
            case SHUTTING_DOWN -> plugin.msg().send(player, "claimblocks_exchange_shutting_down");
            case DISABLED -> plugin.msg().send(player, "claimblocks_exchange_disabled");
            case NO_PERMISSION -> plugin.msg().send(player, "claimblocks_exchange_no_permission");
            case VAULT_UNAVAILABLE -> plugin.msg().send(player, "claimblocks_exchange_vault_unavailable");
            case WORLD_BLOCKED -> plugin.msg().send(player, "claimblocks_exchange_world_blocked");
            case COOLDOWN -> plugin.msg().send(player, "claimblocks_exchange_cooldown",
                    Vars.of("SECONDS", Long.toString(result.seconds())));
            case HOURLY_CAP -> plugin.msg().send(player, "claimblocks_exchange_hourly_cap");
            case DAILY_CAP -> plugin.msg().send(player, "claimblocks_exchange_daily_cap",
                    Vars.of("REMAINING", Long.toString(result.available())));
            case INSUFFICIENT_FUNDS -> plugin.msg().send(player, "claimblocks_exchange_insufficient_funds",
                    Vars.of("AMOUNT", formatMoney(plugin, result.total())));
            case INSUFFICIENT_BLOCKS -> plugin.msg().send(player, "claimblocks_exchange_sellable_left",
                    Vars.of("AMOUNT", Long.toString(result.available())));
            case GIFTED_NOT_SELLABLE -> plugin.msg().send(player, "claimblocks_exchange_gifted_not_sellable");
            case SELL_LOCKED -> plugin.msg().send(player, "claimblocks_exchange_sell_locked");
            case BELOW_MINIMUM -> plugin.msg().send(player, result.side() == Side.SELL
                            ? "claimblocks_exchange_min_sell"
                            : "claimblocks_exchange_min_buy",
                    Vars.of("AMOUNT", Long.toString(result.blocks())));
            case ABOVE_MAXIMUM -> plugin.msg().send(player, result.side() == Side.SELL
                            ? "claimblocks_exchange_max_sell"
                            : "claimblocks_exchange_max_buy",
                    Vars.of("AMOUNT", Long.toString(result.blocks())));
            case SYSTEM_UNAVAILABLE -> plugin.msg().send(player, "claimblocks_exchange_unavailable");
            case STORAGE_LIMIT -> plugin.msg().send(player, "claimblocks_exchange_storage_limit");
            case INVALID_TOTAL -> plugin.msg().send(player, "claimblocks_exchange_invalid_total");
            case PAYMENT_FAILED -> plugin.msg().send(player, "claimblocks_exchange_payment_failed");
            case PAYOUT_FAILED -> plugin.msg().send(player, "claimblocks_exchange_payout_failed");
            case ERROR -> plugin.msg().send(player, "claimblocks_exchange_error");
        }
    }

    /** {@code /ag blocks rates} — every line is a language key. */
    public static void sendRates(AegisGuard plugin, Player player) {
        if (plugin == null || player == null || plugin.msg() == null || plugin.exchange() == null) return;
        ExchangeOverview view = plugin.exchange().getOverview(player);
        if (!view.enabled()) {
            plugin.msg().send(player, "claimblocks_rates_disabled");
            return;
        }

        plugin.msg().send(player, "claimblocks_rates_header");
        plugin.msg().send(player, "claimblocks_rates_rule");
        plugin.msg().send(player, "claimblocks_rates_buy",
                Vars.of("PRICE", formatMoney(plugin, view.buyPrice())));
        if (view.buyFeePercent() > 0.0 || view.buyFeeFlat() > 0.0) {
            plugin.msg().send(player, "claimblocks_rates_buy_fee",
                    Vars.of("FEE", feeText(plugin, view.buyFeePercent(), view.buyFeeFlat())));
        }
        plugin.msg().send(player, "claimblocks_rates_sell",
                Vars.of("PRICE", formatMoney(plugin, view.sellPrice())));
        if (view.sellFeePercent() > 0.0 || view.sellFeeFlat() > 0.0) {
            plugin.msg().send(player, "claimblocks_rates_sell_fee",
                    Vars.of("FEE", feeText(plugin, view.sellFeePercent(), view.sellFeeFlat())));
        }

        plugin.msg().send(player, "claimblocks_rates_rule");
        plugin.msg().send(player, "claimblocks_rates_limits");
        if (view.buyMinimum() > 1 || view.sellMinimum() > 1) {
            plugin.msg().send(player, "claimblocks_rates_min", Vars.of(
                    "BUY_MIN", Long.toString(view.buyMinimum()),
                    "SELL_MIN", Long.toString(view.sellMinimum())));
        }
        if (view.buyMaximum() > 0 || view.sellMaximum() > 0) {
            plugin.msg().send(player, "claimblocks_rates_max_trade", Vars.of(
                    "BUY_MAX", capLabel(view.buyMaximum()),
                    "SELL_MAX", capLabel(view.sellMaximum())));
        }
        if (view.buyRemainingToday() >= 0 || view.sellRemainingToday() >= 0) {
            plugin.msg().send(player, "claimblocks_rates_daily", Vars.of(
                    "BUY_CAP", dailyCapLabel(view.buyRemainingToday(), view.boughtToday()),
                    "SELL_CAP", dailyCapLabel(view.sellRemainingToday(), view.soldToday())));
        }

        plugin.msg().send(player, "claimblocks_rates_rule");
        plugin.msg().send(player, "claimblocks_rates_status");
        plugin.msg().send(player, "claimblocks_rates_bought",
                Vars.of("AMOUNT", Long.toString(view.boughtToday())));
        plugin.msg().send(player, "claimblocks_rates_sold",
                Vars.of("AMOUNT", Long.toString(view.soldToday())));
        if (view.buyRemainingToday() >= 0) {
            plugin.msg().send(player, "claimblocks_rates_buy_left",
                    Vars.of("AMOUNT", Long.toString(view.buyRemainingToday())));
        }
        if (view.sellRemainingToday() >= 0) {
            plugin.msg().send(player, "claimblocks_rates_sell_left",
                    Vars.of("AMOUNT", Long.toString(view.sellRemainingToday())));
        }
        if (view.cooldownRemainingSeconds() > 0) {
            plugin.msg().send(player, "claimblocks_rates_cooldown",
                    Vars.of("SECONDS", Long.toString(view.cooldownRemainingSeconds())));
        }
        if (view.sellLockEnabled()) {
            plugin.msg().send(player, "claimblocks_rates_rule");
            plugin.msg().send(player, "claimblocks_rates_sell_lock",
                    Vars.of("MINUTES", Integer.toString(view.sellLockMinutes())));
        }
    }

    private static String feeText(AegisGuard plugin, double percent, double flat) {
        String percentText = percent > 0.0
                ? String.format(Locale.ROOT, "%.1f%%", percent) : "";
        String flatText = flat > 0.0 ? formatMoney(plugin, flat) : "";
        if (!percentText.isEmpty() && !flatText.isEmpty()) return percentText + " + " + flatText;
        return percentText.isEmpty() ? flatText : percentText;
    }

    private static String capLabel(long cap) {
        return cap > 0 ? Long.toString(cap) : "\u221e";
    }

    private static String dailyCapLabel(long remaining, long usedToday) {
        if (remaining < 0) return "\u221e";
        return Long.toString(remaining + usedToday);
    }
}
