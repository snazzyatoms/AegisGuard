package com.aegisguard.protection;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.testkit.TestPlugin;
import com.aegisguard.util.EffectUtil;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.FallingBlock;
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
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.never;

/**
 * #220 — the mob-griefing ward must not freeze the owner's own farms: sheep
 * grazing, villager crop work, and falling blocks that start and land inside
 * the same plot pass while {@code mob-griefing-farm} allows them; endermen,
 * border-crossing falls, and safe zones still hard-block.
 */
class MobGriefingBorderTest {

    private AegisGuard plugin;
    private ProtectionManager protection;
    private BlockProtectionListener listener;
    private World world;
    private UUID worldUid;
    private Plot plot;
    private Location inside;
    private Location outside;
    private MockedStatic<Bukkit> bukkit;

    @BeforeEach
    void setUp(@TempDir Path dataFolder) {
        plugin = TestPlugin.create(dataFolder);
        when(plugin.effects()).thenReturn(mock(EffectUtil.class));
        protection = new ProtectionManager(plugin);
        when(plugin.protection()).thenReturn(protection);
        listener = new BlockProtectionListener(plugin);

        world = mock(World.class);
        when(world.getName()).thenReturn("world");
        worldUid = UUID.randomUUID();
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

    private EntityChangeBlockEvent changeEvent(Entity entity, Location at) {
        Block block = mock(Block.class);
        when(block.getLocation()).thenReturn(at);
        EntityChangeBlockEvent e = mock(EntityChangeBlockEvent.class);
        when(e.getEntity()).thenReturn(entity);
        when(e.getBlock()).thenReturn(block);
        return e;
    }

    private Entity mob(EntityType type) {
        Entity entity = mock(Entity.class);
        when(entity.getType()).thenReturn(type);
        return entity;
    }

    @Test
    void sheepGrazingIsAllowedInsideTheClaim() {
        EntityChangeBlockEvent e = changeEvent(mob(EntityType.SHEEP), inside);
        listener.onEntityChangeBlock(e);
        verify(e, never()).setCancelled(true);
    }

    @Test
    void villagerFarmingIsAllowedInsideTheClaim() {
        EntityChangeBlockEvent e = changeEvent(mob(EntityType.VILLAGER), inside);
        listener.onEntityChangeBlock(e);
        verify(e, never()).setCancelled(true);
    }

    @Test
    void endermanPickupIsStillCancelled() {
        EntityChangeBlockEvent e = changeEvent(mob(EntityType.ENDERMAN), inside);
        listener.onEntityChangeBlock(e);
        verify(e).setCancelled(true);
    }

    @Test
    void sandFallingInsideTheSameClaimIsAllowed() {
        FallingBlock sand = mock(FallingBlock.class);
        when(sand.getType()).thenReturn(EntityType.FALLING_BLOCK);
        when(sand.getOrigin()).thenReturn(new Location(world, 8, 70, 8));
        EntityChangeBlockEvent e = changeEvent(sand, inside);
        listener.onEntityChangeBlock(e);
        verify(e, never()).setCancelled(true);
    }

    @Test
    void sandFallingInFromOutsideIsCancelled() {
        FallingBlock sand = mock(FallingBlock.class);
        when(sand.getType()).thenReturn(EntityType.FALLING_BLOCK);
        when(sand.getOrigin()).thenReturn(outside);
        EntityChangeBlockEvent e = changeEvent(sand, inside);
        listener.onEntityChangeBlock(e);
        verify(e).setCancelled(true);
    }

    @Test
    void sandWithUnknownOriginIsCancelled() {
        FallingBlock sand = mock(FallingBlock.class);
        when(sand.getType()).thenReturn(EntityType.FALLING_BLOCK);
        when(sand.getOrigin()).thenReturn(null);
        EntityChangeBlockEvent e = changeEvent(sand, inside);
        listener.onEntityChangeBlock(e);
        verify(e).setCancelled(true);
    }

    @Test
    void farmSubOptionOffCancelsSheepAgain() {
        plot.setFlag("mob-griefing-farm", false);
        EntityChangeBlockEvent e = changeEvent(mob(EntityType.SHEEP), inside);
        listener.onEntityChangeBlock(e);
        verify(e).setCancelled(true);
    }

    @Test
    void serverZonesKeepEverythingCancelled() {
        Plot zone = new Plot(UUID.randomUUID(), Plot.SERVER_OWNER_UUID, "Zone", "world", 32, 32, 48, 48);
        TestPlugin.store(plugin).addPlot(zone);
        EntityChangeBlockEvent e = changeEvent(mob(EntityType.SHEEP), new Location(world, 40, 64, 40));
        listener.onEntityChangeBlock(e);
        verify(e).setCancelled(true);
    }

    @Test
    void wardOffLeavesMobChangesAlone() {
        plot.setFlag("mob-griefing", false);
        EntityChangeBlockEvent e = changeEvent(mob(EntityType.ENDERMAN), inside);
        listener.onEntityChangeBlock(e);
        verify(e, never()).setCancelled(true);
    }
}
