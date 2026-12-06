package com.aegisguard.territory;

import com.aegisguard.AegisGuard;
import com.aegisguard.economy.CurrencyType;
import com.aegisguard.economy.EconomyManager;
import com.aegisguard.economy.VaultHook;
import com.aegisguard.util.ConsoleMessages;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Queued settlements keep their currency type and deliver through the right
 * provider. A non-Vault refund that cannot be applied right away (module off,
 * player offline) waits in the queue instead of being dropped (#163).
 */
class TerritoryLifeServiceSettlementTest {

    @TempDir
    Path dataFolder;

    private AegisGuard plugin;
    private VaultHook vault;
    private EconomyManager eco;
    private UUID playerId;
    private Player online;
    private MockedStatic<Bukkit> bukkit;
    private TerritoryLifeService life;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        vault = mock(VaultHook.class);
        eco = mock(EconomyManager.class);
        playerId = UUID.randomUUID();
        OfflinePlayer offline = mock(OfflinePlayer.class);
        online = mock(Player.class);
        when(online.getUniqueId()).thenReturn(playerId);
        when(plugin.vault()).thenReturn(vault);
        when(plugin.eco()).thenReturn(eco);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("test"));
        when(plugin.getDataFolder()).thenReturn(dataFolder.toFile());
        when(plugin.console()).thenReturn(new ConsoleMessages(plugin));
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getPluginManager).thenReturn(mock(PluginManager.class));
        bukkit.when(() -> Bukkit.getOfflinePlayer(playerId)).thenReturn(offline);
        // Entity-thread dispatch runs inline so delivery outcomes are visible to asserts.
        doAnswer(inv -> {
            ((Runnable) inv.getArgument(1)).run();
            return null;
        }).when(plugin).runEntity(any(Entity.class), any(Runnable.class));
        life = new TerritoryLifeService(plugin);
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    @Test
    void legacyConstructorDefaultsToVault() {
        TerritoryLifeService.PendingSettlement settlement =
                new TerritoryLifeService.PendingSettlement(playerId, 5.0, "reason", 1L);

        assertEquals(CurrencyType.VAULT, settlement.type());
    }

    @Test
    void nonVaultSettlementWaitsForOnlineDelivery() {
        life.addSettlement(playerId, 40.0, "Ascension rollback", CurrencyType.CLAIM_BLOCKS);

        assertEquals(0, life.retrySettlementsFor(playerId));
        assertEquals(1, life.settlementsFor(playerId).size());
        assertEquals(CurrencyType.CLAIM_BLOCKS, life.settlementsFor(playerId).get(0).type());
        verify(eco, never()).depositChecked(any(), anyDouble(), any());

        // Player comes online: the retry dispatches delivery to the entity thread.
        bukkit.when(() -> Bukkit.getPlayer(playerId)).thenReturn(online);
        when(eco.depositChecked(any(OfflinePlayer.class), eq(40.0), eq(CurrencyType.CLAIM_BLOCKS)))
                .thenReturn(true);

        assertEquals(1, life.retrySettlementsFor(playerId));
        assertTrue(life.settlementsFor(playerId).isEmpty());
        verify(plugin).runEntity(eq(online), any(Runnable.class));
        verify(vault, never()).deposit(any(), anyDouble());
    }

    @Test
    void failedEntityDeliveryRequeuesInsteadOfDropping() {
        life.addSettlement(playerId, 40.0, "Ascension rollback", CurrencyType.CLAIM_BLOCKS);
        bukkit.when(() -> Bukkit.getPlayer(playerId)).thenReturn(online);
        when(eco.depositChecked(any(OfflinePlayer.class), eq(40.0), eq(CurrencyType.CLAIM_BLOCKS)))
                .thenReturn(false);

        life.retrySettlementsFor(playerId);

        // The deposit failed on the entity thread, so the entry is back in the queue.
        assertEquals(1, life.settlementsFor(playerId).size());
        assertEquals(CurrencyType.CLAIM_BLOCKS, life.settlementsFor(playerId).get(0).type());
    }

    @Test
    void vaultSettlementStillDeliversWhileOffline() {
        life.addSettlement(playerId, 12.0, "Outbid refund");
        when(vault.deposit(any(OfflinePlayer.class), eq(12.0))).thenReturn(true);

        assertEquals(1, life.retrySettlementsFor(playerId));
        assertTrue(life.settlementsFor(playerId).isEmpty());
        verify(eco, never()).depositChecked(any(), anyDouble(), any());
    }

    @Test
    void missingVaultDoesNotBlockNonVaultRetry() {
        when(plugin.vault()).thenReturn(null);
        bukkit.when(() -> Bukkit.getPlayer(playerId)).thenReturn(online);
        life.addSettlement(playerId, 30.0, "Expansion request refund", CurrencyType.CLAIM_BLOCKS);
        when(eco.depositChecked(any(OfflinePlayer.class), eq(30.0), eq(CurrencyType.CLAIM_BLOCKS)))
                .thenReturn(true);

        assertEquals(1, life.retrySettlementsFor(playerId));
        assertTrue(life.settlementsFor(playerId).isEmpty());
    }
}
