package com.aegisguard.testkit;

import com.aegisguard.economy.EconomyManager;
import com.aegisguard.economy.VaultHook;
import com.aegisguard.economy.CurrencyType;
import com.aegisguard.economy.ChargeMode;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Switchable economy doubles (#135): a Mockito {@link VaultHook} for
 * {@code plugin.vault()} and {@link EconomyManager} for {@code plugin.eco()}
 * sharing one balance map, failure switches, and a call log.
 */
public final class FakeEconomy {

    private final VaultHook vault = mock(VaultHook.class);
    private final EconomyManager eco = mock(EconomyManager.class);
    private final Map<UUID, Double> balances = new HashMap<>();
    private final List<String> calls = new ArrayList<>();
    private boolean failCharges;
    private boolean failDeposits;
    private UUID failDepositFor;

    public FakeEconomy() {
        when(vault.isEnabled()).thenReturn(true);
        when(vault.balance(any(OfflinePlayer.class))).thenAnswer(inv -> balance(inv.getArgument(0)));
        when(vault.balance(any(Player.class))).thenAnswer(inv -> balance(inv.getArgument(0)));
        when(vault.getBalance(any(Player.class))).thenAnswer(inv -> balance(inv.getArgument(0)));
        when(vault.has(any(OfflinePlayer.class), anyDouble()))
                .thenAnswer(inv -> balance((OfflinePlayer) inv.getArgument(0)) >= (double) inv.getArgument(1));
        when(vault.charge(any(OfflinePlayer.class), anyDouble()))
                .thenAnswer(inv -> charge((OfflinePlayer) inv.getArgument(0), (double) inv.getArgument(1)));
        when(vault.deposit(any(OfflinePlayer.class), anyDouble()))
                .thenAnswer(inv -> deposit((OfflinePlayer) inv.getArgument(0), (double) inv.getArgument(1)));

        when(eco.has(any(Player.class), anyDouble(), any(CurrencyType.class), any(ChargeMode.class)))
                .thenAnswer(inv -> balance((Player) inv.getArgument(0)) >= (double) inv.getArgument(1));
        when(eco.withdraw(any(Player.class), anyDouble(), any(CurrencyType.class), any(ChargeMode.class)))
                .thenAnswer(inv -> charge((Player) inv.getArgument(0), (double) inv.getArgument(1)));
        when(eco.depositChecked(any(OfflinePlayer.class), anyDouble(), any(CurrencyType.class)))
                .thenAnswer(inv -> deposit((OfflinePlayer) inv.getArgument(0), (double) inv.getArgument(1)));
        when(eco.getBalance(any(Player.class), any(CurrencyType.class)))
                .thenAnswer(inv -> balance((Player) inv.getArgument(0)));
        // formatMoney delegates to a stubbed format(...) when a test provides
        // one, else the plain fallback — it never returns blank in prod (#231).
        when(eco.formatMoney(anyDouble())).thenAnswer(inv -> {
            Object formatted = eco.format((double) inv.getArgument(0), CurrencyType.VAULT);
            return formatted != null ? formatted
                    : EconomyManager.formatPlain((double) inv.getArgument(0));
        });
        when(eco.balance(any(Player.class), any(CurrencyType.class)))
                .thenAnswer(inv -> balance((Player) inv.getArgument(0)));
    }

    /** For {@code plugin.vault()}. */
    public VaultHook vault() {
        return vault;
    }

    /** For {@code plugin.eco()}. */
    public EconomyManager eco() {
        return eco;
    }

    public void setBalance(OfflinePlayer player, double amount) {
        balances.put(player.getUniqueId(), amount);
    }

    public double balanceOf(UUID playerId) {
        return balances.getOrDefault(playerId, 0.0D);
    }

    public void failCharges(boolean fail) {
        failCharges = fail;
    }

    public void failDeposits(boolean fail) {
        failDeposits = fail;
    }

    /** Reject deposits to this player only; other deposits still credit. */
    public void failDepositsFor(UUID playerId) {
        failDepositFor = playerId;
    }

    /** Entries like {@code "charge <uuid> 12.5"} in call order. */
    public List<String> calls() {
        return calls;
    }

    private double balance(OfflinePlayer player) {
        return balances.getOrDefault(player.getUniqueId(), 0.0);
    }

    private boolean charge(OfflinePlayer player, double amount) {
        calls.add("charge " + player.getUniqueId() + " " + amount);
        if (failCharges || balance(player) < amount) return false;
        balances.put(player.getUniqueId(), balance(player) - amount);
        return true;
    }

    private boolean deposit(OfflinePlayer player, double amount) {
        calls.add("deposit " + player.getUniqueId() + " " + amount);
        if (failDeposits || (failDepositFor != null && failDepositFor.equals(player.getUniqueId()))) {
            return false;
        }
        balances.put(player.getUniqueId(), balance(player) + amount);
        return true;
    }
}
