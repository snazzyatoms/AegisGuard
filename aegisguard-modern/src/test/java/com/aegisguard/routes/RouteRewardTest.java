package com.aegisguard.routes;

import com.aegisguard.AegisGuard;
import com.aegisguard.economy.EconomyManager;
import com.aegisguard.economy.VaultHook;
import com.aegisguard.territory.TerritoryLifeService;
import com.aegisguard.util.MessagesUtil;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.nio.file.Files;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A rejected route-completion deposit is queued in Settlements instead of
 * being recorded as paid and dropped.
 */
class RouteRewardTest {

    private AegisGuard plugin;
    private VaultHook vault;
    private TerritoryLifeService life;
    private MessagesUtil messages;
    private Player player;
    private UUID playerId;
    private MockedStatic<Bukkit> bukkit;
    private RouteService routes;

    @BeforeEach
    void setUp() throws Exception {
        plugin = mock(AegisGuard.class);
        vault = mock(VaultHook.class);
        life = mock(TerritoryLifeService.class);
        messages = mock(MessagesUtil.class);
        player = mock(Player.class);
        playerId = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(playerId);
        when(plugin.getDataFolder()).thenReturn(Files.createTempDirectory("ag-routes").toFile());
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(plugin.vault()).thenReturn(vault);
        when(plugin.territoryLife()).thenReturn(life);
        when(plugin.eco()).thenReturn(mock(EconomyManager.class));
        when(plugin.msg()).thenReturn(messages);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("route-reward-test"));
        when(plugin.getClaimBlockManager()).thenReturn(null);
        doNothing().when(plugin).runGlobalAsync(any());

        bukkit = mockStatic(Bukkit.class);
        bukkit.when(() -> Bukkit.getOfflinePlayer(playerId)).thenAnswer(invocation -> {
            OfflinePlayer offline = mock(OfflinePlayer.class);
            when(offline.getUniqueId()).thenReturn(playerId);
            return offline;
        });
        routes = new RouteService(plugin);
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    @Test
    void rejectedDepositQueuesSettlementOnceAndStillClaims() {
        when(vault.deposit(any(OfflinePlayer.class), eq(40.0D))).thenReturn(false);
        Route route = Route.create("Coast");
        route.setRewardMoney(40.0D);
        RouteProgress progress = new RouteProgress(playerId, route.getId());

        routes.grantCompletionReward(player, route, progress);

        verify(life, times(1)).addSettlement(playerId, 40.0D, "Route reward: Coast");
        verify(messages).send(eq(player), eq("route_completed_rewarded"), anyMap());
        assertTrue(progress.isRewardClaimed());
    }

    @Test
    void acceptedDepositDoesNotQueue() {
        when(vault.deposit(any(OfflinePlayer.class), eq(40.0D))).thenReturn(true);
        Route route = Route.create("Coast");
        route.setRewardMoney(40.0D);
        RouteProgress progress = new RouteProgress(playerId, route.getId());

        routes.grantCompletionReward(player, route, progress);

        verify(vault, times(1)).deposit(any(OfflinePlayer.class), eq(40.0D));
        verify(life, never()).addSettlement(any(), anyDouble(), any());
        verify(messages).send(eq(player), eq("route_completed_rewarded"), anyMap());
        assertTrue(progress.isRewardClaimed());
    }
}
