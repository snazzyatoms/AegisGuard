package com.aegisguard.listeners;

import com.aegisguard.AegisGuard;
import com.aegisguard.config.AGConfig;
import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.scheduler.AegisScheduler;
import com.destroystokyo.paper.profile.PlayerProfile;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Login rejection is what actually carries KICK_BANNED for an offline ban.
 * The sweep is scheduled on the global region and does not remove inline.
 */
class BannedPlayerListenerTest {

    private AegisGuard plugin;
    private AGConfig config;
    private IDataStore store;
    private AegisScheduler scheduler;
    private final List<Runnable> globalTasks = new ArrayList<>();
    private BannedPlayerListener listener;
    private UUID playerId;
    private Plot plot;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        config = mock(AGConfig.class);
        store = mock(IDataStore.class);
        scheduler = mock(AegisScheduler.class);
        playerId = UUID.randomUUID();
        plot = new Plot(UUID.randomUUID(), playerId, "Steve", "world", 0, 0, 15, 15);
        when(plugin.cfg()).thenReturn(config);
        when(plugin.store()).thenReturn(store);
        when(plugin.scheduler()).thenReturn(scheduler);
        when(plugin.plotDeletion()).thenReturn(new com.aegisguard.territory.PlotDeletionService(plugin));
        when(config.autoRemoveBannedPlots()).thenReturn(true);
        when(store.getPlots(any())).thenReturn(List.of());
        when(store.getPlots(playerId)).thenReturn(List.of(plot));
        when(scheduler.runGlobal(any())).thenAnswer(invocation -> {
            globalTasks.add(invocation.getArgument(0));
            return AegisScheduler.DispatchResult.ACCEPTED;
        });
        when(scheduler.runAsync(any())).thenReturn(AegisScheduler.DispatchResult.ACCEPTED);
        listener = new BannedPlayerListener(plugin);
    }

    @Test
    void kickBannedLoginSchedulesOneSweepForThatPlayer() throws Exception {
        listener.onLogin(login(PlayerLoginEvent.Result.KICK_BANNED));

        assertEquals(1, globalTasks.size());
        verify(store, never()).removePlot(any(), any(), any());
        globalTasks.get(0).run();
        verify(store).removePlot(eq(playerId), eq(plot.getPlotId()), any());
    }

    @Test
    void allowedLoginDoesNotSweep() throws Exception {
        listener.onLogin(login(PlayerLoginEvent.Result.ALLOWED));

        assertTrue(globalTasks.isEmpty());
        verify(store, never()).getPlots(any());
        verify(scheduler, never()).runGlobal(any());
    }

    @Test
    void preLoginKickBannedStillSweeps() throws Exception {
        AsyncPlayerPreLoginEvent event = preLogin();
        event.setLoginResult(AsyncPlayerPreLoginEvent.Result.KICK_BANNED);

        listener.onPreLogin(event);

        assertEquals(1, globalTasks.size());
        globalTasks.get(0).run();
        verify(store).removePlot(eq(playerId), eq(plot.getPlotId()), any());
    }

    @Test
    void configOffIgnoresQuitPreLoginAndLogin() throws Exception {
        when(config.autoRemoveBannedPlots()).thenReturn(false);
        Player player = player();
        when(player.isBanned()).thenReturn(true);

        listener.onPlayerQuit(new PlayerQuitEvent(player, "banned"));
        AsyncPlayerPreLoginEvent pre = preLogin();
        pre.setLoginResult(AsyncPlayerPreLoginEvent.Result.KICK_BANNED);
        listener.onPreLogin(pre);
        listener.onLogin(login(PlayerLoginEvent.Result.KICK_BANNED));

        assertTrue(globalTasks.isEmpty());
        verify(store, never()).getPlots(any());
        verify(scheduler, never()).runGlobal(any());
    }

    @Test
    void knownBanListSchedulesASweepWithoutRemovingInline() {
        OfflinePlayer banned = mock(OfflinePlayer.class);
        when(banned.getUniqueId()).thenReturn(playerId);
        when(banned.getName()).thenReturn("Steve");
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getBannedPlayers).thenReturn(Set.of(banned));
            listener.sweepKnownBans();
        }

        assertEquals(1, globalTasks.size());
        verify(store, never()).removePlot(any(), any(), any());
        globalTasks.get(0).run();
        verify(store).removePlot(eq(playerId), eq(plot.getPlotId()), any());
    }

    private PlayerLoginEvent login(PlayerLoginEvent.Result result) throws Exception {
        PlayerLoginEvent event = new PlayerLoginEvent(player(), "localhost", InetAddress.getLoopbackAddress());
        event.disallow(result, "banned");
        return event;
    }

    private AsyncPlayerPreLoginEvent preLogin() {
        PlayerProfile profile = mock(PlayerProfile.class);
        when(profile.getId()).thenReturn(playerId);
        when(profile.getName()).thenReturn("Steve");
        return new AsyncPlayerPreLoginEvent(
                "Steve",
                InetAddress.getLoopbackAddress(),
                InetAddress.getLoopbackAddress(),
                playerId,
                profile,
                "");
    }

    private Player player() {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(playerId);
        when(player.getName()).thenReturn("Steve");
        return player;
    }
}
