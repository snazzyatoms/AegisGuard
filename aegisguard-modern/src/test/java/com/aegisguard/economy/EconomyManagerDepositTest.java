package com.aegisguard.economy;

import com.aegisguard.AegisGuard;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A Vault deposit the provider rejects must be visible. The old void path
 * called {@code VaultHook.give}, which discarded the provider result.
 */
class EconomyManagerDepositTest {

    private AegisGuard plugin;
    private VaultHook vault;
    private Player player;
    private EconomyManager economy;
    private Logger logger;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        vault = mock(VaultHook.class);
        player = mock(Player.class);
        logger = mock(Logger.class);
        economy = new EconomyManager(plugin);
        when(plugin.vault()).thenReturn(vault);
        when(plugin.getLogger()).thenReturn(logger);
        when(vault.deposit(any(OfflinePlayer.class), anyDouble())).thenReturn(false);
    }

    @Test
    void rejectedVaultDepositIsReported() {
        economy.deposit(player, 20.0, CurrencyType.VAULT);

        verify(vault).deposit(eq(player), eq(20.0));
        verify(logger).log(eq(Level.WARNING), contains("[Economy] Deposit failed"));
    }

    @Test
    void depositCheckedReportsTheProviderResult() {
        when(vault.deposit(any(OfflinePlayer.class), eq(20.0))).thenReturn(false);
        assertFalse(economy.depositChecked(player, 20.0, CurrencyType.VAULT));

        when(vault.deposit(any(OfflinePlayer.class), eq(20.0))).thenReturn(true);
        assertTrue(economy.depositChecked(player, 20.0, CurrencyType.VAULT));
        economy.deposit(player, 20.0, CurrencyType.VAULT);
        verify(logger, never()).log(eq(Level.WARNING), anyString());
    }

    @Test
    void nullVaultIsAFailedDeposit() {
        when(plugin.vault()).thenReturn(null);

        assertFalse(economy.depositChecked(player, 20.0, CurrencyType.VAULT));
        economy.deposit(player, 20.0, CurrencyType.VAULT);

        verify(logger).log(eq(Level.WARNING), contains("[Economy] Deposit failed"));
    }
}
