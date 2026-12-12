package com.aegisguard.protection;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.testkit.FakeDataStore;
import com.aegisguard.testkit.TestPlugin;
import com.aegisguard.util.EffectUtil;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerHarvestBlockEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.MockedStatic;
import static org.mockito.Mockito.mockStatic;

/**
 * #187 — right-click harvests and respawn-block interacts bypassed every ward
 * because they fire no BlockBreakEvent: berry bushes/cave vines, sheared
 * pumpkins, beds, and respawn anchors.
 */
class HarvestAndInteractablesWardTest {

    private AegisGuard plugin;
    private ProtectionManager protection;
    private World world;
    private UUID ownerId;
    private Plot plot;
    private Location inside;
    private Player visitor;

    @BeforeEach
    void setUp(@TempDir Path dataFolder) {
        plugin = TestPlugin.create(dataFolder);
        when(plugin.effects()).thenReturn(mock(EffectUtil.class));
        protection = new ProtectionManager(plugin);
        protection.setTransitionEvents(new AllowingEvents());

        world = mock(World.class);
        when(world.getName()).thenReturn("world");

        ownerId = UUID.randomUUID();
        plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 16, 16);
        TestPlugin.store(plugin).addPlot(plot);
        inside = new Location(world, 8, 64, 8);

        visitor = TestPlugin.onlinePlayer(UUID.randomUUID(), "Visitor");
    }

    private void withServer(Runnable body) {
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getServer).thenReturn(null);
            bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
            body.run();
        }
    }

    private static final class AllowingEvents implements ProtectionManager.TransitionEvents {
        @Override public boolean fireEnter(Player player, Plot to) { return false; }
        @Override public void fireLeave(Player player, Plot from) { }
    }

    private PlayerInteractEvent interact(Player player, Material blockType, ItemStack held) {
        Block block = mock(Block.class);
        when(block.getType()).thenReturn(blockType);
        when(block.getLocation()).thenReturn(inside);
        PlayerInteractEvent e = mock(PlayerInteractEvent.class);
        when(e.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(e.getClickedBlock()).thenReturn(block);
        when(e.getItem()).thenReturn(held);
        when(e.getPlayer()).thenReturn(player);
        return e;
    }

    private Player owner() {
        return TestPlugin.onlinePlayer(ownerId, "Owner");
    }

    @Test
    void visitorCannotRightClickHarvestBerries() {
        PlayerInteractEvent e = interact(visitor, Material.SWEET_BERRY_BUSH, null);
        withServer(() -> protection.onCropHarvestInteract(e));
        verify(e).setCancelled(true);
    }

    @Test
    void visitorCannotRightClickHarvestGlowBerries() {
        PlayerInteractEvent e = interact(visitor, Material.CAVE_VINES_PLANT, null);
        withServer(() -> protection.onCropHarvestInteract(e));
        verify(e).setCancelled(true);
    }

    @Test
    void ownerKeepsRightClickHarvest() {
        PlayerInteractEvent e = interact(owner(), Material.SWEET_BERRY_BUSH, null);
        withServer(() -> protection.onCropHarvestInteract(e));
        verify(e, never()).setCancelled(true);
    }

    @Test
    void pumpkinCarvingNeedsShearsToBeWarded() {
        ItemStack shears = mock(ItemStack.class);
        when(shears.getType()).thenReturn(Material.SHEARS);

        PlayerInteractEvent bare = interact(visitor, Material.PUMPKIN, null);
        withServer(() -> protection.onCropHarvestInteract(bare));
        verify(bare, never()).setCancelled(true);

        PlayerInteractEvent carved = interact(visitor, Material.PUMPKIN, shears);
        withServer(() -> protection.onCropHarvestInteract(carved));
        verify(carved).setCancelled(true);
    }

    @Test
    void harvestEventIsWardedAsDefenseInDepth() {
        Block block = mock(Block.class);
        when(block.getType()).thenReturn(Material.CAVE_VINES);
        when(block.getLocation()).thenReturn(inside);
        PlayerHarvestBlockEvent e = mock(PlayerHarvestBlockEvent.class);
        when(e.getPlayer()).thenReturn(visitor);
        when(e.getHarvestedBlock()).thenReturn(block);
        when(e.getItemsHarvested()).thenReturn(List.of());

        withServer(() -> protection.onCropHarvest(e));
        verify(e).setCancelled(true);
    }

    @Test
    void bedsAndAnchorsAreInteractables() {
        PlayerInteractEvent bed = interact(visitor, Material.WHITE_BED, null);
        withServer(() -> protection.onInteractablesInteract(bed));
        verify(bed).setCancelled(true);

        PlayerInteractEvent anchor = interact(visitor, Material.RESPAWN_ANCHOR, null);
        withServer(() -> protection.onInteractablesInteract(anchor));
        verify(anchor).setCancelled(true);

        PlayerInteractEvent ownerBed = interact(owner(), Material.WHITE_BED, null);
        withServer(() -> protection.onInteractablesInteract(ownerBed));
        verify(ownerBed, never()).setCancelled(true);
    }

    @Test
    void trustedRolesKeepBedAccess() {
        // Members/trusted hold CONTAINERS — the interior tier respawn blocks require.
        plot.setRole(visitor.getUniqueId(), "member");
        PlayerInteractEvent bed = interact(visitor, Material.WHITE_BED, null);
        withServer(() -> protection.onInteractablesInteract(bed));
        verify(bed, never()).setCancelled(true);
    }

    @Test
    void foreignSpawnPointsRerouteOnlyWhenConfigured() {
        Location spawn = new Location(world, -100, 64, -100);
        when(world.getSpawnLocation()).thenReturn(spawn);

        PlayerRespawnEvent off = mock(PlayerRespawnEvent.class);
        when(off.getPlayer()).thenReturn(visitor);
        when(off.getRespawnLocation()).thenReturn(inside);
        withServer(() -> protection.onPlayerRespawnEntry(off));
        verify(off, never()).setRespawnLocation(any());

        plugin.getConfig().set("protection.entry.deny_foreign_spawn_points", true);

        PlayerRespawnEvent on = mock(PlayerRespawnEvent.class);
        when(on.getPlayer()).thenReturn(visitor);
        when(on.getRespawnLocation()).thenReturn(inside);
        withServer(() -> protection.onPlayerRespawnEntry(on));
        verify(on).setRespawnLocation(spawn);
    }

    @Test
    void memberSpawnPointsStayEvenWhenConfigured() {
        plot.setRole(visitor.getUniqueId(), "member");
        plugin.getConfig().set("protection.entry.deny_foreign_spawn_points", true);
        Location spawn = new Location(world, -100, 64, -100);
        when(world.getSpawnLocation()).thenReturn(spawn);

        PlayerRespawnEvent e = mock(PlayerRespawnEvent.class);
        when(e.getPlayer()).thenReturn(visitor);
        when(e.getRespawnLocation()).thenReturn(inside);
        withServer(() -> protection.onPlayerRespawnEntry(e));
        verify(e, never()).setRespawnLocation(any());
    }

    @Test
    void ownerSpawnPointsStayEvenWhenConfigured() {
        // Owners hold no role-map entry — getRole defaults them to visitor, so
        // they must be exempted explicitly (#195 review).
        plugin.getConfig().set("protection.entry.deny_foreign_spawn_points", true);
        Location spawn = new Location(world, -100, 64, -100);
        when(world.getSpawnLocation()).thenReturn(spawn);

        Player ownerPlayer = owner();
        PlayerRespawnEvent e = mock(PlayerRespawnEvent.class);
        when(e.getPlayer()).thenReturn(ownerPlayer);
        when(e.getRespawnLocation()).thenReturn(inside);
        withServer(() -> protection.onPlayerRespawnEntry(e));
        verify(e, never()).setRespawnLocation(any());
    }

    @Test
    void respawnOnUnclaimedLandNeverReroutes() {
        plugin.getConfig().set("protection.entry.deny_foreign_spawn_points", true);
        Location wilderness = new Location(world, 500, 64, 500);

        PlayerRespawnEvent e = mock(PlayerRespawnEvent.class);
        when(e.getPlayer()).thenReturn(visitor);
        when(e.getRespawnLocation()).thenReturn(wilderness);
        withServer(() -> protection.onPlayerRespawnEntry(e));
        verify(e, never()).setRespawnLocation(any());
    }
}
