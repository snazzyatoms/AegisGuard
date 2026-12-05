package com.aegisguard.economy;

import com.aegisguard.AegisGuard;
import com.aegisguard.territory.TerritoryLifeService;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A payout either lands in Vault or is queued exactly once. It is never dropped.
 */
class PayoutsTest {

    private AegisGuard plugin;
    private VaultHook vault;
    private TerritoryLifeService life;
    private UUID playerId;
    private MockedStatic<Bukkit> bukkit;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        vault = mock(VaultHook.class);
        life = mock(TerritoryLifeService.class);
        playerId = UUID.randomUUID();
        OfflinePlayer offline = mock(OfflinePlayer.class);
        when(plugin.vault()).thenReturn(vault);
        when(plugin.territoryLife()).thenReturn(life);
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(() -> Bukkit.getOfflinePlayer(playerId)).thenReturn(offline);
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    @Test
    void acceptedDepositDoesNotQueue() {
        when(vault.deposit(any(OfflinePlayer.class), eq(12.5))).thenReturn(true);

        assertTrue(Payouts.payOrQueue(plugin, playerId, 12.5, "Outbid refund"));

        verify(life, never()).addSettlement(any(), anyDouble(), any());
    }

    @Test
    void rejectedDepositQueuesExactlyOnce() {
        when(vault.deposit(any(OfflinePlayer.class), eq(12.5))).thenReturn(false);

        assertFalse(Payouts.payOrQueue(plugin, playerId, 12.5, "Outbid refund"));

        verify(life, times(1)).addSettlement(playerId, 12.5, "Outbid refund");
    }

    @Test
    void nullVaultQueuesSettlement() {
        when(plugin.vault()).thenReturn(null);

        assertFalse(Payouts.payOrQueue(plugin, playerId, 8.0, "Caravan refund"));

        verify(vault, never()).deposit(any(), anyDouble());
        verify(life, times(1)).addSettlement(playerId, 8.0, "Caravan refund");
    }
}
