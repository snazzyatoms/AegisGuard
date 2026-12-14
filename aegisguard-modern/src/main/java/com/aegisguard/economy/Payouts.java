package com.aegisguard.economy;

import com.aegisguard.AegisGuard;
import com.aegisguard.util.Log;
import org.bukkit.Bukkit;

import java.util.UUID;

/**
 * Single pay-or-inbox path for Vault refunds and payouts.
 * A deposit the provider rejects is queued as a settlement so the money is
 * never dropped on the floor.
 */
public final class Payouts {

    private Payouts() {}

    /**
     * Pays {@code amount} from Vault, or queues it in Settlements when the
     * provider rejects the deposit or Vault is not hooked.
     *
     * @return {@code true} when the player was paid directly, {@code false}
     *         when the amount was queued (or could not be queued).
     */
    public static boolean payOrQueue(AegisGuard plugin, UUID playerId, double amount, String reason) {
        if (plugin == null || playerId == null || !(amount > 0.0D) || !Double.isFinite(amount)) {
            return false;
        }
        if (plugin.vault() != null
                && plugin.vault().deposit(Bukkit.getOfflinePlayer(playerId), amount)) {
            return true;
        }
        if (plugin.territoryLife() != null) {
            plugin.territoryLife().addSettlement(playerId, amount, reason);
        } else {
            Log.of(plugin, "Economy").warn("log_economy_pay_unqueued",
                    "Could not pay {AMOUNT} to {PLAYER} and Settlements is unavailable{REASON}",
                    "AMOUNT", EconomyManager.formatPlain(amount), "PLAYER", String.valueOf(playerId),
                    "REASON", reason == null || reason.isBlank() ? "" : " (" + reason + ")");
        }
        return false;
    }

    /**
     * Pays {@code amount} in any currency, or queues it in Settlements when the
     * deposit cannot be applied (provider rejects it, or the player is offline
     * for a currency that only applies online). The queue retries until the
     * refund lands — the money is never dropped on the floor.
     *
     * @return {@code true} when the player was paid directly, {@code false}
     *         when the amount was queued (or could not be queued).
     */
    public static boolean payOrQueue(AegisGuard plugin, UUID playerId, double amount,
                                     CurrencyType type, String reason) {
        if (type == null || type == CurrencyType.VAULT) {
            return payOrQueue(plugin, playerId, amount, reason);
        }
        if (plugin == null || playerId == null || !(amount > 0.0D) || !Double.isFinite(amount)) {
            return false;
        }
        if (plugin.eco() != null
                && plugin.eco().depositChecked(Bukkit.getOfflinePlayer(playerId), amount, type)) {
            return true;
        }
        if (plugin.territoryLife() != null) {
            plugin.territoryLife().addSettlement(playerId, amount, reason, type);
        } else {
            Log.of(plugin, "Economy").warn("log_economy_pay_unqueued_typed",
                    "Could not pay {AMOUNT} {TYPE} to {PLAYER} and Settlements is unavailable{REASON}",
                    "AMOUNT", EconomyManager.formatPlain(amount), "TYPE", String.valueOf(type),
                    "PLAYER", String.valueOf(playerId),
                    "REASON", reason == null || reason.isBlank() ? "" : " (" + reason + ")");
        }
        return false;
    }
}
