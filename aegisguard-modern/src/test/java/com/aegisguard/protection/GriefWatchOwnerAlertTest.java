package com.aegisguard.protection;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.guidance.DenialGuidance;
import com.aegisguard.notify.NotificationManager;
import com.aegisguard.territory.TerritoryLifeService;
import com.aegisguard.testkit.TestPlugin;
import com.aegisguard.util.EffectUtil;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #219 — when GriefWatch trips, the plot owner (online or via an offline
 * notice) and online MANAGE-holding members hear about it too; offenders
 * and bypass players never trigger or receive the alert, and the effect-only
 * deny paths (doors, redstone, animals, vehicle destroy) now count.
 */
class GriefWatchOwnerAlertTest {

    private AegisGuard plugin;
    private NotificationManager notifications;
    private TerritoryLifeService territoryLife;
    private ProtectionManager protection;
    private World world;
    private UUID worldUid;
    private UUID ownerId;
    private UUID managerId;
    private Plot plot;
    private Location inside;
    private Player griefer;
    private MockedStatic<Bukkit> bukkit;

    @BeforeEach
    void setUp(@TempDir Path dataFolder) {
        plugin = TestPlugin.create(dataFolder);
        notifications = mock(NotificationManager.class);
        territoryLife = mock(TerritoryLifeService.class);
        when(notifications.allowsCategory(any(), eq("grief"))).thenReturn(true);
        when(plugin.getNotificationManager()).thenReturn(notifications);
        when(plugin.territoryLife()).thenReturn(territoryLife);
        when(plugin.effects()).thenReturn(mock(EffectUtil.class));
        protection = new ProtectionManager(plugin);
        when(plugin.protection()).thenReturn(protection);

        world = mock(World.class);
        when(world.getName()).thenReturn("world");
        worldUid = UUID.randomUUID();
        when(world.getUID()).thenReturn(worldUid);

        ownerId = UUID.randomUUID();
        managerId = UUID.randomUUID();
        plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 16, 16);
        plot.setRole(managerId, "steward", true); // MANAGE in the real config
        TestPlugin.store(plugin).addPlot(plot);
        inside = new Location(world, 8, 64, 8);

        griefer = TestPlugin.onlinePlayer(UUID.randomUUID(), "Griefer");

        bukkit = mockStatic(Bukkit.class);
        bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
        bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of());
        bukkit.when(() -> Bukkit.getWorld(worldUid)).thenReturn(world);
        bukkit.when(() -> Bukkit.getWorld("world")).thenReturn(world);

        plugin.getConfig().set("protections.grief_alert_threshold", 2);
    }

    @AfterEach
    void tearDown() {
        DenialGuidance.evict(griefer.getUniqueId());
        if (bukkit != null) bukkit.close();
    }

    private Player online(Player base) {
        bukkit.when(() -> Bukkit.getPlayer(base.getUniqueId())).thenReturn(base);
        return base;
    }

    @Test
    void onlineOwnerAndManagerGetOneAlertPerCooldown() {
        Player owner = online(TestPlugin.onlinePlayer(ownerId, "Owner"));
        online(TestPlugin.onlinePlayer(managerId, "Manager"));

        DenialGuidance.track(plugin, griefer, plot);
        DenialGuidance.track(plugin, griefer, plot);
        verify(notifications, times(1)).notifyCategory(eq(ownerId), eq("grief"),
                eq("grief_alert_owner"), anyString(), any(Map.class));
        verify(notifications, times(1)).notifyCategory(eq(managerId), eq("grief"),
                eq("grief_alert_owner"), anyString(), any(Map.class));

        // Cooldown + window reset: further denials stay quiet.
        DenialGuidance.track(plugin, griefer, plot);
        DenialGuidance.track(plugin, griefer, plot);
        verify(notifications, times(1)).notifyCategory(eq(ownerId), eq("grief"),
                eq("grief_alert_owner"), anyString(), any(Map.class));
    }

    @Test
    void offlineOwnerGetsOneQueuedNotice() {
        DenialGuidance.track(plugin, griefer, plot);
        DenialGuidance.track(plugin, griefer, plot);
        verify(territoryLife, times(1)).queueNoticeKey(eq(ownerId),
                eq("grief_alert_owner_offline"), anyString(), any(Map.class));
        verify(notifications, never()).notifyCategory(eq(ownerId), eq("grief"),
                anyString(), anyString(), any(Map.class));
    }

    @Test
    void offlineOwnerWhoDisabledGriefAlertsGetsNothing() {
        when(notifications.allowsCategory(eq(ownerId), eq("grief"))).thenReturn(false);

        DenialGuidance.track(plugin, griefer, plot);
        DenialGuidance.track(plugin, griefer, plot);
        verify(territoryLife, never()).queueNoticeKey(eq(ownerId),
                anyString(), anyString(), any(Map.class));
    }

    @Test
    void ownerAlertDisabledByConfig() {
        plugin.getConfig().set("protections.grief_alert_notify_owner", false);
        online(TestPlugin.onlinePlayer(ownerId, "Owner"));

        DenialGuidance.track(plugin, griefer, plot);
        DenialGuidance.track(plugin, griefer, plot);
        verify(notifications, never()).notifyCategory(any(UUID.class), eq("grief"),
                anyString(), anyString(), any(Map.class));
        verify(territoryLife, never()).queueNoticeKey(any(UUID.class),
                anyString(), anyString(), any(Map.class));
    }

    @Test
    void offenderNeverReceivesTheOwnerAlert() {
        // The offender is a MANAGE-holding member — they must not alert themselves.
        Player manager = online(TestPlugin.onlinePlayer(managerId, "Manager"));
        online(TestPlugin.onlinePlayer(ownerId, "Owner"));

        DenialGuidance.track(plugin, manager, plot);
        DenialGuidance.track(plugin, manager, plot);
        verify(notifications, never()).notifyCategory(eq(managerId), eq("grief"),
                anyString(), anyString(), any(Map.class));
        verify(notifications, times(1)).notifyCategory(eq(ownerId), eq("grief"),
                eq("grief_alert_owner"), anyString(), any(Map.class));

        DenialGuidance.evict(managerId);
    }

    @Test
    void bypassPlayersNeverCount() {
        Player bypasser = TestPlugin.onlinePlayer(UUID.randomUUID(), "Bypasser");
        when(bypasser.hasPermission("aegis.bypass")).thenReturn(true);

        DenialGuidance.track(plugin, bypasser, plot);
        DenialGuidance.track(plugin, bypasser, plot);
        verify(notifications, never()).notifyCategory(any(UUID.class), eq("grief"),
                anyString(), anyString(), any(Map.class));

        DenialGuidance.evict(bypasser.getUniqueId());
    }

    @Test
    void doorDenialsCountTowardTheThreshold() {
        online(TestPlugin.onlinePlayer(ownerId, "Owner"));

        Block door = mock(Block.class);
        when(door.getType()).thenReturn(Material.OAK_DOOR);
        when(door.getLocation()).thenReturn(inside);
        PlayerInteractEvent e = mock(PlayerInteractEvent.class);
        when(e.getClickedBlock()).thenReturn(door);
        when(e.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(e.getPlayer()).thenReturn(griefer);

        protection.onDoorInteract(e);
        protection.onDoorInteract(e);

        verify(notifications, times(1)).notifyCategory(eq(ownerId), eq("grief"),
                eq("grief_alert_owner"), anyString(), any(Map.class));
    }
}
