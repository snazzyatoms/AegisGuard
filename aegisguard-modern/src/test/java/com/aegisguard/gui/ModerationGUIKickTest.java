package com.aegisguard.gui;

import com.aegisguard.AegisGuard;
import com.aegisguard.claim.PlotMutationService;
import com.aegisguard.config.AGConfig;
import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.scheduler.AegisScheduler;
import com.aegisguard.travel.SafeTravelService;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #185 — the Moderation menu kick must move only players who are still
 * inside the plot: the location is re-checked on the target's entity
 * thread, not trusted from the menu snapshot.
 */
class ModerationGUIKickTest {

    private AegisGuard plugin;
    private SafeTravelService travel;
    private ModerationGUI gui;
    private MockedStatic<Bukkit> bukkit;
    private GUIManager guiManager;

    private UUID ownerId;
    private Plot plot;
    private Player owner;

    @BeforeEach
    void setUp() {
        FileConfiguration raw = mock(FileConfiguration.class);
        when(raw.getStringList(anyString())).thenReturn(List.of());
        when(raw.getInt(eq("roles.owner.priority"), eq(0))).thenReturn(100);
        AGConfig cfg = mock(AGConfig.class);
        when(cfg.raw()).thenReturn(raw);

        plugin = mock(AegisGuard.class);
        when(plugin.store()).thenReturn(mock(IDataStore.class));
        when(plugin.cfg()).thenReturn(cfg);
        when(plugin.isAdmin(any())).thenReturn(false);
        when(plugin.isBypassing(any())).thenReturn(false);
        when(plugin.plotMutations()).thenReturn(new PlotMutationService(plugin));

        // Entity-scheduled tasks run inline so the test drives them.
        AegisScheduler scheduler = mock(AegisScheduler.class);
        when(scheduler.runEntity(any(), any(Runnable.class), any(Runnable.class))).thenAnswer(inv -> {
            inv.getArgument(1, Runnable.class).run();
            return null;
        });
        when(plugin.scheduler()).thenReturn(scheduler);

        travel = mock(SafeTravelService.class);
        when(plugin.safeTravel()).thenReturn(travel);
        when(plugin.effects()).thenReturn(mock(com.aegisguard.util.EffectUtil.class));

        // GUIManager's static init touches Bukkit.getServer() — hold a static
        // mock for the whole fixture so instrumentation loads cleanly.
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getItemFactory).thenReturn(mock(org.bukkit.inventory.ItemFactory.class));
        guiManager = mock(GUIManager.class);
        when(guiManager.tr(any(Player.class), anyString(), anyString(), any())).thenReturn("x");
        when(plugin.gui()).thenReturn(guiManager);

        gui = new ModerationGUI(plugin);

        ownerId = UUID.randomUUID();
        plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 16, 16);
        owner = player(ownerId, new Location(null, 8, 64, 8));
    }

    private static Player player(UUID id, Location loc) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.isOnline()).thenReturn(true);
        when(player.getLocation()).thenReturn(loc);
        when(player.hasPermission(anyString())).thenReturn(false);
        when(player.isOp()).thenReturn(false);
        return player;
    }

    @org.junit.jupiter.api.AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    @Test
    void kickDoesNothingWhenTargetLeftThePlot() {
        UUID targetId = UUID.randomUUID();
        Player target = player(targetId, new Location(null, 500, 64, 500)); // outside
        gui.kick(owner, plot, target);
        verify(travel, never()).travel(any(Player.class), any(Location.class),
                any(SafeTravelService.Kind.class), anyBoolean());
    }

    @Test
    void kickMovesTargetStillInside() {
        UUID targetId = UUID.randomUUID();
        World world = mock(World.class);
        when(world.getName()).thenReturn("world");
        when(world.getSpawnLocation()).thenReturn(new Location(world, 0, 64, 0));
        Player target = player(targetId, new Location(world, 8, 64, 8)); // inside bounds
        when(target.getWorld()).thenReturn(world);
        gui.kick(owner, plot, target);
        verify(travel).travel(eq(target), any(Location.class),
                eq(SafeTravelService.Kind.SPAWN), eq(false));
    }

    @Test
    void kickRefusesHigherRankedTargetWithoutScheduling() {
        // Co-owner target cannot be kicked by... the owner outranks all, so
        // use a moderator actor against a co_owner target.
        FileConfiguration raw = mock(FileConfiguration.class);
        when(raw.getStringList(anyString())).thenReturn(List.of());
        when(raw.getStringList("roles.moderator.permissions")).thenReturn(List.of("MANAGE"));
        when(raw.getInt(eq("roles.owner.priority"), eq(0))).thenReturn(100);
        when(raw.getInt(eq("roles.co_owner.priority"), eq(0))).thenReturn(90);
        when(raw.getInt(eq("roles.moderator.priority"), eq(0))).thenReturn(75);
        AGConfig cfg = mock(AGConfig.class);
        when(cfg.raw()).thenReturn(raw);
        when(plugin.cfg()).thenReturn(cfg);

        UUID coOwnerId = UUID.randomUUID();
        UUID moderatorId = UUID.randomUUID();
        plot.setRole(coOwnerId, "co_owner");
        plot.setRole(moderatorId, "moderator");
        Player moderator = player(moderatorId, new Location(null, 8, 64, 8));
        Player coOwner = player(coOwnerId, new Location(null, 8, 64, 8));

        gui.kick(moderator, plot, coOwner);
        verify(travel, never()).travel(any(Player.class), any(Location.class),
                any(SafeTravelService.Kind.class), anyBoolean());
    }

    @Test
    void kickNoticeSuppliesOwnerToken() {
        // #201 — kicked_target's pack text is "...from {OWNER}'s claim"; the
        // GUI kick must pass OWNER or every language prints the raw token.
        World world = mock(World.class);
        when(world.getName()).thenReturn("world");
        when(world.getSpawnLocation()).thenReturn(new Location(world, 0, 64, 0));
        Player target = player(UUID.randomUUID(), new Location(world, 8, 64, 8));
        when(target.getWorld()).thenReturn(world);

        gui.kick(owner, plot, target);

        verify(guiManager).tr(eq(target), eq("kicked_target"), anyString(),
                org.mockito.ArgumentMatchers.argThat(vars ->
                        vars instanceof java.util.Map
                                && "Owner".equals(((java.util.Map<?, ?>) vars).get("OWNER"))));
    }
}
