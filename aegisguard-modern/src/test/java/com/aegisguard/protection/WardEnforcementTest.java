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
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.Painting;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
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
 * #213 — handler-level checks: a role-less visitor can no longer punch armor
 * stands, break paintings, edit signs, or trip mechanisms with arrows on a
 * default plot; the owner and a trusted member keep working.
 */
class WardEnforcementTest {

    private AegisGuard plugin;
    private ProtectionManager protection;
    private BlockProtectionListener blockListener;
    private World world;
    private UUID ownerId;
    private UUID memberId;
    private Plot plot;
    private Location inside;
    private Player visitor;
    private MockedStatic<Bukkit> bukkit;

    @BeforeEach
    void setUp(@TempDir Path dataFolder) {
        plugin = TestPlugin.create(dataFolder);
        when(plugin.effects()).thenReturn(mock(EffectUtil.class));
        protection = new ProtectionManager(plugin);
        when(plugin.protection()).thenReturn(protection);
        blockListener = new BlockProtectionListener(plugin);

        world = mock(World.class);
        when(world.getName()).thenReturn("world");

        ownerId = UUID.randomUUID();
        memberId = UUID.randomUUID();
        plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 16, 16);
        plot.setRole(memberId, "member");
        TestPlugin.store(plugin).addPlot(plot);
        inside = new Location(world, 8, 64, 8);

        visitor = TestPlugin.onlinePlayer(UUID.randomUUID(), "Visitor");

        bukkit = mockStatic(Bukkit.class);
        bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
    }

    @org.junit.jupiter.api.AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    private Player owner() {
        return TestPlugin.onlinePlayer(ownerId, "Owner");
    }

    private Player member() {
        return TestPlugin.onlinePlayer(memberId, "Member");
    }

    private EntityDamageByEntityEvent armorStandPunch(Player who) {
        ArmorStand stand = mock(ArmorStand.class);
        when(stand.getType()).thenReturn(EntityType.ARMOR_STAND);
        when(stand.getLocation()).thenReturn(inside);
        EntityDamageByEntityEvent e = mock(EntityDamageByEntityEvent.class);
        when(e.getEntity()).thenReturn(stand);
        when(e.getDamager()).thenReturn(who);
        return e;
    }

    private HangingBreakByEntityEvent paintingBreak(Player who) {
        Painting painting = mock(Painting.class);
        when(painting.getLocation()).thenReturn(inside);
        HangingBreakByEntityEvent e = mock(HangingBreakByEntityEvent.class);
        when(e.getEntity()).thenReturn(painting);
        when(e.getRemover()).thenReturn(who);
        return e;
    }

    private SignChangeEvent signEdit(Player who) {
        Block sign = mock(Block.class);
        when(sign.getType()).thenReturn(Material.OAK_SIGN);
        when(sign.getLocation()).thenReturn(inside);
        SignChangeEvent e = mock(SignChangeEvent.class);
        when(e.getPlayer()).thenReturn(who);
        when(e.getBlock()).thenReturn(sign);
        return e;
    }

    private ProjectileHitEvent arrowOnButton(Player shooter) {
        Block button = mock(Block.class);
        when(button.getType()).thenReturn(Material.STONE_BUTTON);
        when(button.getLocation()).thenReturn(inside);
        Projectile arrow = mock(Projectile.class);
        when(arrow.getShooter()).thenReturn(shooter);
        ProjectileHitEvent e = mock(ProjectileHitEvent.class);
        when(e.getHitBlock()).thenReturn(button);
        when(e.getEntity()).thenReturn(arrow);
        return e;
    }

    @Test
    void visitorCannotPunchArmorStandOrBreakPainting() {
        EntityDamageByEntityEvent punch = armorStandPunch(visitor);
        blockListener.onArmorStandDamage(punch);
        verify(punch).setCancelled(true);

        HangingBreakByEntityEvent brek = paintingBreak(visitor);
        blockListener.onHangingBreak(brek);
        verify(brek).setCancelled(true);
    }

    @Test
    void ownerAndMemberKeepDecorAccess() {
        EntityDamageByEntityEvent ownerPunch = armorStandPunch(owner());
        blockListener.onArmorStandDamage(ownerPunch);
        verify(ownerPunch, never()).setCancelled(true);

        EntityDamageByEntityEvent memberPunch = armorStandPunch(member());
        blockListener.onArmorStandDamage(memberPunch);
        verify(memberPunch, never()).setCancelled(true);

        HangingBreakByEntityEvent memberBreak = paintingBreak(member());
        blockListener.onHangingBreak(memberBreak);
        verify(memberBreak, never()).setCancelled(true);
    }

    @Test
    void visitorCannotEditSigns() {
        SignChangeEvent e = signEdit(visitor);
        protection.onSignEdit(e);
        verify(e).setCancelled(true);
    }

    @Test
    void ownerAndMemberKeepSignAccess() {
        SignChangeEvent ownerEdit = signEdit(owner());
        protection.onSignEdit(ownerEdit);
        verify(ownerEdit, never()).setCancelled(true);

        SignChangeEvent memberEdit = signEdit(member());
        protection.onSignEdit(memberEdit);
        verify(memberEdit, never()).setCancelled(true);
    }

    @Test
    void visitorArrowOnButtonIsCancelled() {
        ProjectileHitEvent e = arrowOnButton(visitor);
        blockListener.onProjectileBlockHit(e);
        verify(e).setCancelled(true);
    }

    @Test
    void memberArrowOnButtonPasses() {
        ProjectileHitEvent e = arrowOnButton(member());
        blockListener.onProjectileBlockHit(e);
        verify(e, never()).setCancelled(true);
    }

    @Test
    void interactablesWardBlocksVisitorFlowerPot() {
        // A plain interactable — not a respawn block — now needs INTERACTABLES
        // trust, not the visitor role's INTERACT.
        org.bukkit.event.player.PlayerInteractEvent e =
                mock(org.bukkit.event.player.PlayerInteractEvent.class);
        Block pot = mock(Block.class);
        when(pot.getType()).thenReturn(Material.FLOWER_POT);
        when(pot.getLocation()).thenReturn(inside);
        when(e.getClickedBlock()).thenReturn(pot);
        when(e.getAction()).thenReturn(org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK);
        when(e.getPlayer()).thenReturn(visitor);

        protection.onInteractablesInteract(e);
        verify(e).setCancelled(true);
    }

    @Test
    void doorInteractNeedsTheDoorsToken() {
        org.bukkit.event.player.PlayerInteractEvent e =
                mock(org.bukkit.event.player.PlayerInteractEvent.class);
        Block door = mock(Block.class);
        when(door.getType()).thenReturn(Material.OAK_DOOR);
        when(door.getLocation()).thenReturn(inside);
        when(e.getClickedBlock()).thenReturn(door);
        when(e.getAction()).thenReturn(org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK);
        when(e.getPlayer()).thenReturn(visitor);

        protection.onDoorInteract(e);
        verify(e).setCancelled(true);

        org.bukkit.event.player.PlayerInteractEvent memberEvent =
                mock(org.bukkit.event.player.PlayerInteractEvent.class);
        Player memberPlayer = member();
        when(memberEvent.getClickedBlock()).thenReturn(door);
        when(memberEvent.getAction()).thenReturn(org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK);
        when(memberEvent.getPlayer()).thenReturn(memberPlayer);
        protection.onDoorInteract(memberEvent);
        verify(memberEvent, never()).setCancelled(true);
    }

    @Test
    void shopStylePlotsKeepWardsOpenForVisitors() {
        // SHOP/ARENA presets set doors and redstone off — the wards stand down
        // entirely, so a visitor's door/button use stays free there.
        plot.setFlag("doors", false);
        plot.setFlag("redstone", false);

        org.bukkit.event.player.PlayerInteractEvent e =
                mock(org.bukkit.event.player.PlayerInteractEvent.class);
        Block door = mock(Block.class);
        when(door.getType()).thenReturn(Material.OAK_DOOR);
        when(door.getLocation()).thenReturn(inside);
        when(e.getClickedBlock()).thenReturn(door);
        when(e.getAction()).thenReturn(org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK);
        when(e.getPlayer()).thenReturn(visitor);
        protection.onDoorInteract(e);
        verify(e, never()).setCancelled(true);

        ProjectileHitEvent arrow = arrowOnButton(visitor);
        blockListener.onProjectileBlockHit(arrow);
        verify(arrow, never()).setCancelled(true);
    }

    @Test
    void memberKeepsInteractablesAccess() {
        org.bukkit.event.player.PlayerInteractEvent e =
                mock(org.bukkit.event.player.PlayerInteractEvent.class);
        Player memberPlayer = member();
        Block pot = mock(Block.class);
        when(pot.getType()).thenReturn(Material.FLOWER_POT);
        when(pot.getLocation()).thenReturn(inside);
        when(e.getClickedBlock()).thenReturn(pot);
        when(e.getAction()).thenReturn(org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK);
        when(e.getPlayer()).thenReturn(memberPlayer);

        protection.onInteractablesInteract(e);
        verify(e, never()).setCancelled(true);
    }
}
