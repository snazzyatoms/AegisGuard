package com.aegisguard.api.service;

import com.aegisguard.economy.CurrencyType;
import org.bukkit.entity.Player;

/**
 * Access to the server's economy through the plugin's currency abstraction.
 * {@link #isVaultReady()} reports whether a real economy backend is available;
 * all balance operations are no-ops when it is not, so callers should gate
 * price-bearing features on it.
 */
public interface EconomyAccess {

    boolean isVaultReady();

    /**
     * Sink balance check. Staff with {@code aegis.admin.bypass} count as able to
     * pay, matching {@link #withdraw(Player, double, CurrencyType)}.
     */
    boolean has(Player player, double amount, CurrencyType type);

    /**
     * Withdraws currency as a sink: staff with {@code aegis.admin.bypass} are
     * not charged. That is the historical no-flag behavior and is correct only
     * when the money is consumed and never returned. Flows that may refund or
     * pay another player must use {@link #withdraw(Player, double, CurrencyType, boolean)}
     * with {@code allowBypass=false} so the payer is actually charged.
     */
    boolean withdraw(Player player, double amount, CurrencyType type);

    /**
     * Withdraws currency with explicit control over the staff admin-bypass.
     * Pass {@code false} whenever the withdrawal funds a payout, refund, or
     * transfer to another party — otherwise a bypass user would receive the
     * payout for free.
     */
    boolean withdraw(Player player, double amount, CurrencyType type, boolean allowBypass);

    void deposit(Player player, double amount, CurrencyType type);

    double getBalance(Player player, CurrencyType type);

    String format(double amount, CurrencyType type);
}
