package com.aegisguard.economy;

import com.aegisguard.AegisGuard;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A bypass permission may skip a sink. It must not skip a refundable charge:
 * the caller can pay that money back, and a skipped charge plus a refund mints it.
 */
class EconomyManagerChargeModeTest {

    private AegisGuard plugin;
    private VaultHook vault;
    private Player player;
    private EconomyManager economy;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        vault = mock(VaultHook.class);
        player = mock(Player.class);
        economy = new EconomyManager(plugin);
        when(plugin.vault()).thenReturn(vault);
        when(player.hasPermission("aegis.admin.bypass")).thenReturn(true);
        when(vault.has(any(), anyDouble())).thenReturn(true);
    }

    @Test
    void sinkSkipsTheChargeForABypassPlayer() {
        assertTrue(economy.withdraw(player, 50.0, CurrencyType.VAULT, ChargeMode.SINK));

        verify(vault, never()).charge(any(), anyDouble());
    }

    @Test
    void refundableChargesABypassPlayerAndHonorsAFailedCharge() {
        when(vault.charge(any(), anyDouble())).thenReturn(false);

        assertFalse(economy.withdraw(player, 50.0, CurrencyType.VAULT, ChargeMode.REFUNDABLE));

        verify(vault).charge(eq(player), eq(50.0));
    }

    @Test
    @SuppressWarnings("deprecation")
    void deprecatedBooleanFalseIsRefundable() {
        when(vault.charge(any(), anyDouble())).thenReturn(false);

        assertFalse(economy.withdraw(player, 50.0, CurrencyType.VAULT, false));

        verify(vault).charge(eq(player), eq(50.0));
    }
}
