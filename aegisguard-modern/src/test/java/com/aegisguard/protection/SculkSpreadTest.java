package com.aegisguard.protection;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.testkit.TestPlugin;
import com.aegisguard.util.EffectUtil;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.event.block.BlockSpreadEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.nio.file.Path;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #221 — a sculk catalyst outside a claim must not convert or coat blocks
 * inside it. The mob-griefing ward cancels cross-border sculk spread; same-plot
 * sculk, unprotected targets, and cosmetic spreads (grass, vines) stay allowed,
 * and the existing fire-spread branch is untouched.
 */
class SculkSpreadTest {

    private AegisGuard plugin;
    private BlockProtectionListener listener;
    private World world;
    private Plot plot;
    private Location inside;
    private Location outside;
    private MockedStatic<Bukkit> bukkit;

    @BeforeEach
    void setUp(@TempDir Path dataFolder) {
        plugin = TestPlugin.create(dataFolder);
        when(plugin.effects()).thenReturn(mock(EffectUtil.class));
        ProtectionManager protection = new ProtectionManager(plugin);
        when(plugin.protection()).thenReturn(protection);
        listener = new BlockProtectionListener(plugin);

        world = mock(World.class);
        when(world.getName()).thenReturn("world");
        UUID worldUid = UUID.randomUUID();
        when(world.getUID()).thenReturn(worldUid);

        plot = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 16, 16);
        TestPlugin.store(plugin).addPlot(plot);
        inside = new Location(world, 8, 64, 8);
        outside = new Location(world, 40, 64, 40);

        bukkit = mockStatic(Bukkit.class);
        bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
        bukkit.when(() -> Bukkit.getWorld(worldUid)).thenReturn(world);
        bukkit.when(() -> Bukkit.getWorld("world")).thenReturn(world);
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    private BlockSpreadEvent spread(Material sourceType, Location sourceAt,
                                    Material newType, Location targetAt) {
        Block source = mock(Block.class);
        when(source.getType()).thenReturn(sourceType);
        when(source.getLocation()).thenReturn(sourceAt);
        Block target = mock(Block.class);
        when(target.getLocation()).thenReturn(targetAt);
        BlockState newState = mock(BlockState.class);
        when(newState.getType()).thenReturn(newType);
        BlockSpreadEvent e = mock(BlockSpreadEvent.class);
        when(e.getSource()).thenReturn(source);
        when(e.getBlock()).thenReturn(target);
        when(e.getNewState()).thenReturn(newState);
        return e;
    }

    @Test
    void sculkFromTheWildIntoAProtectedClaimIsCancelled() {
        BlockSpreadEvent e = spread(Material.SCULK_CATALYST, outside, Material.SCULK, inside);
        listener.onBlockSpread(e);
        verify(e).setCancelled(true);
    }

    @Test
    void sculkVeinFromAnotherClaimIsCancelled() {
        Plot other = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Neighbor", "world", 32, 32, 48, 48);
        TestPlugin.store(plugin).addPlot(other);
        BlockSpreadEvent e = spread(Material.SCULK_CATALYST, outside, Material.SCULK_VEIN, inside);
        listener.onBlockSpread(e);
        verify(e).setCancelled(true);
    }

    @Test
    void sculkInsideTheSameClaimIsAllowed() {
        BlockSpreadEvent e = spread(Material.SCULK_CATALYST,
                new Location(world, 4, 64, 4), Material.SCULK, inside);
        listener.onBlockSpread(e);
        verify(e, never()).setCancelled(true);
    }

    @Test
    void sculkIsAllowedWhenTheWardIsOff() {
        plot.setFlag("mob-griefing", false);
        BlockSpreadEvent e = spread(Material.SCULK_CATALYST, outside, Material.SCULK, inside);
        listener.onBlockSpread(e);
        verify(e, never()).setCancelled(true);
    }

    @Test
    void grassSpreadIsLeftAlone() {
        BlockSpreadEvent e = spread(Material.GRASS_BLOCK, outside, Material.GRASS_BLOCK, inside);
        listener.onBlockSpread(e);
        verify(e, never()).setCancelled(true);
    }

    @Test
    void fireSpreadStillFollowsTheFireWard() {
        BlockSpreadEvent e = spread(Material.FIRE, outside, Material.FIRE, inside);
        listener.onBlockSpread(e);
        verify(e).setCancelled(true); // fire-spread defaults protected

        BlockSpreadEvent e2 = spread(Material.FIRE, outside, Material.FIRE, inside);
        plot.setFlag("fire-spread", false);
        listener.onBlockSpread(e2);
        verify(e2, never()).setCancelled(true);
    }
}
