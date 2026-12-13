package com.aegisguard.protection;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.testkit.TestPlugin;
import com.aegisguard.util.EffectUtil;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Skeleton;
import org.bukkit.event.entity.EntityChangeBlockEvent;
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
 * #217 — block changes made by a player's projectile (decorated pots, chorus
 * flowers, dripstone, arrow-lit TNT/campfires) are judged by the shooter's
 * build rights, not by the mob-griefing ward. Only unowned projectiles and
 * real mobs fall through to the ward.
 */
class ProjectileBlockChangeTest {

    private AegisGuard plugin;
    private BlockProtectionListener listener;
    private World world;
    private UUID ownerId;
    private Plot plot;
    private Location inside;
    private MockedStatic<Bukkit> bukkit;

    @BeforeEach
    void setUp(@TempDir Path dataFolder) {
        plugin = TestPlugin.create(dataFolder);
        when(plugin.effects()).thenReturn(mock(EffectUtil.class));
        when(plugin.protection()).thenReturn(new ProtectionManager(plugin));
        listener = new BlockProtectionListener(plugin);

        world = mock(World.class);
        when(world.getName()).thenReturn("world");

        ownerId = UUID.randomUUID();
        plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 16, 16);
        TestPlugin.store(plugin).addPlot(plot);
        inside = new Location(world, 8, 64, 8);

        bukkit = mockStatic(Bukkit.class);
        bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    private EntityChangeBlockEvent changeBlock(Object entity) {
        Block block = mock(Block.class);
        when(block.getLocation()).thenReturn(inside);
        EntityChangeBlockEvent e = mock(EntityChangeBlockEvent.class);
        when(e.getEntity()).thenReturn((org.bukkit.entity.Entity) entity);
        when(e.getBlock()).thenReturn(block);
        return e;
    }

    private Projectile arrow(Object shooter) {
        Projectile arrow = mock(Projectile.class);
        when(arrow.getShooter()).thenReturn((org.bukkit.projectiles.ProjectileSource) shooter);
        return arrow;
    }

    @Test
    void visitorArrowCancelledEvenWithWardOff() {
        plot.setFlag("mob-griefing", false);
        Player visitor = TestPlugin.onlinePlayer(UUID.randomUUID(), "Visitor");
        EntityChangeBlockEvent e = changeBlock(arrow(visitor));
        listener.onEntityChangeBlock(e);
        verify(e).setCancelled(true);
    }

    @Test
    void ownerArrowAllowedWithWardOn() {
        plot.setFlag("mob-griefing", true);
        Player owner = TestPlugin.onlinePlayer(ownerId, "Owner");
        EntityChangeBlockEvent e = changeBlock(arrow(owner));
        listener.onEntityChangeBlock(e);
        verify(e, never()).setCancelled(true);
    }

    @Test
    void skeletonArrowFollowsTheWard() {
        Skeleton skeleton = mock(Skeleton.class);
        when(skeleton.getWorld()).thenReturn(world);
        when(skeleton.getLocation()).thenReturn(inside);
        plot.setFlag("mob-griefing", true);
        EntityChangeBlockEvent e = changeBlock(arrow(skeleton));
        listener.onEntityChangeBlock(e);
        verify(e).setCancelled(true);
    }

    @Test
    void unownedArrowFollowsTheWard() {
        plot.setFlag("mob-griefing", true);
        EntityChangeBlockEvent e = changeBlock(arrow(null));
        listener.onEntityChangeBlock(e);
        verify(e).setCancelled(true);

        plot.setFlag("mob-griefing", false);
        EntityChangeBlockEvent e2 = changeBlock(arrow(null));
        listener.onEntityChangeBlock(e2);
        verify(e2, never()).setCancelled(true);
    }
}
