package com.aegisguard.protection;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.testkit.TestPlugin;
import com.aegisguard.util.EffectUtil;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Zombie;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * #214 — items in frames get the same damage gate as armor stands: punches and
 * projectiles need decor/build trust, and explosions on a protected plot never
 * drop frame items or destroy armor stands. Mocked events track cancel state so
 * tests can assert on the same property the handlers set.
 */
class ItemFrameProtectionTest {

    private AegisGuard plugin;
    private BlockProtectionListener listener;
    private World world;
    private UUID ownerId;
    private UUID memberId;
    private Plot plot;
    private Location inside;
    private Location outside;
    private Player visitor;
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

        ownerId = UUID.randomUUID();
        memberId = UUID.randomUUID();
        plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 16, 16);
        plot.setRole(memberId, "member");
        TestPlugin.store(plugin).addPlot(plot);
        inside = new Location(world, 8, 64, 8);
        outside = new Location(world, 100, 64, 100);

        visitor = TestPlugin.onlinePlayer(UUID.randomUUID(), "Visitor");

        bukkit = mockStatic(Bukkit.class);
        bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    private Player owner() {
        return TestPlugin.onlinePlayer(ownerId, "Owner");
    }

    private ItemFrame frameAt(Location where) {
        ItemFrame frame = mock(ItemFrame.class);
        when(frame.getType()).thenReturn(EntityType.ITEM_FRAME);
        when(frame.getLocation()).thenReturn(where);
        return frame;
    }

    private ArmorStand standAt(Location where) {
        ArmorStand stand = mock(ArmorStand.class);
        when(stand.getType()).thenReturn(EntityType.ARMOR_STAND);
        when(stand.getLocation()).thenReturn(where);
        return stand;
    }

    private <T extends EntityDamageEvent> T withCancelState(T event) {
        AtomicBoolean cancelled = new AtomicBoolean();
        doAnswer(inv -> { cancelled.set(inv.getArgument(0)); return null; })
                .when(event).setCancelled(anyBoolean());
        when(event.isCancelled()).thenAnswer(inv -> cancelled.get());
        return event;
    }

    private EntityDamageByEntityEvent byEntity(Entity target, Entity damager,
            EntityDamageEvent.DamageCause cause) {
        EntityDamageByEntityEvent e = mock(EntityDamageByEntityEvent.class);
        when(e.getEntity()).thenReturn(target);
        when(e.getDamager()).thenReturn(damager);
        when(e.getCause()).thenReturn(cause);
        return withCancelState(e);
    }

    private EntityDamageEvent plain(Entity target, EntityDamageEvent.DamageCause cause) {
        EntityDamageEvent e = mock(EntityDamageEvent.class);
        when(e.getEntity()).thenReturn(target);
        when(e.getCause()).thenReturn(cause);
        return withCancelState(e);
    }

    /**
     * The acceptance rule is "whoever could rotate or break the frame", so the
     * frame damage gate must decide identically to the armor-stand gate. Since
     * #213 the decor ward asks DECOR, which a visitor lacks — both deny.
     */
    @Test
    void visitorPunchMatchesTheArmorStandGate() {
        EntityDamageByEntityEvent onFrame = byEntity(
                frameAt(inside), visitor, EntityDamageEvent.DamageCause.ENTITY_ATTACK);
        listener.onItemFrameDamage(onFrame);

        EntityDamageByEntityEvent onStand = byEntity(
                standAt(inside), visitor, EntityDamageEvent.DamageCause.ENTITY_ATTACK);
        listener.onArmorStandDamage(onStand);

        assertEquals(onStand.isCancelled(), onFrame.isCancelled());
        assertTrue(onFrame.isCancelled());
    }

    @Test
    void visitorArrowMatchesTheArmorStandGate() {
        Projectile arrow = mock(Projectile.class);
        when(arrow.getShooter()).thenReturn(visitor);
        EntityDamageByEntityEvent onFrame = byEntity(
                frameAt(inside), arrow, EntityDamageEvent.DamageCause.PROJECTILE);
        listener.onItemFrameDamage(onFrame);

        EntityDamageByEntityEvent onStand = byEntity(
                standAt(inside), arrow, EntityDamageEvent.DamageCause.PROJECTILE);
        listener.onArmorStandDamage(onStand);

        assertEquals(onStand.isCancelled(), onFrame.isCancelled());
        assertTrue(onFrame.isCancelled());
    }

    @Test
    void memberAndOwnerKeepFrameAccess() {
        Player member = TestPlugin.onlinePlayer(memberId, "Member");
        EntityDamageByEntityEvent memberHit = byEntity(
                frameAt(inside), member, EntityDamageEvent.DamageCause.ENTITY_ATTACK);
        listener.onItemFrameDamage(memberHit);
        assertFalse(memberHit.isCancelled());

        EntityDamageByEntityEvent ownerHit = byEntity(
                frameAt(inside), owner(), EntityDamageEvent.DamageCause.ENTITY_ATTACK);
        listener.onItemFrameDamage(ownerHit);
        assertFalse(ownerHit.isCancelled());
    }

    @Test
    void mobDamageToFrameIsCancelled() {
        EntityDamageByEntityEvent e = byEntity(
                frameAt(inside), mock(Zombie.class), EntityDamageEvent.DamageCause.ENTITY_ATTACK);
        listener.onItemFrameDamage(e);
        assertTrue(e.isCancelled());
    }

    @Test
    void creeperBlastFollowsTheExplosionWards() {
        // tnt-damage defaults on: the blast is cancelled whichever handler sees it.
        EntityDamageByEntityEvent on = byEntity(
                frameAt(inside), mock(Creeper.class), EntityDamageEvent.DamageCause.ENTITY_EXPLOSION);
        listener.onItemFrameDamage(on);
        listener.onDecorExplosionDamage(on);
        assertTrue(on.isCancelled());

        EntityDamageByEntityEvent onStand = byEntity(
                standAt(inside), mock(Creeper.class), EntityDamageEvent.DamageCause.ENTITY_EXPLOSION);
        listener.onArmorStandDamage(onStand);
        listener.onDecorExplosionDamage(onStand);
        assertTrue(onStand.isCancelled());

        // Wards off: the same blast is an allowed explosion on either decor entity.
        plot.setFlag("tnt-damage", false);
        plot.setFlag("explosions", false);
        EntityDamageByEntityEvent off = byEntity(
                frameAt(inside), mock(Creeper.class), EntityDamageEvent.DamageCause.ENTITY_EXPLOSION);
        listener.onItemFrameDamage(off);
        listener.onDecorExplosionDamage(off);
        assertFalse(off.isCancelled());

        EntityDamageByEntityEvent offStand = byEntity(
                standAt(inside), mock(Creeper.class), EntityDamageEvent.DamageCause.ENTITY_EXPLOSION);
        listener.onArmorStandDamage(offStand);
        listener.onDecorExplosionDamage(offStand);
        assertFalse(offStand.isCancelled());
    }

    @Test
    void playerLitTntIsJudgedByPlayerTrust() {
        // TNT's damager is the primed entity; the igniter resolves through it.
        org.bukkit.entity.TNTPrimed visitorTnt = mock(org.bukkit.entity.TNTPrimed.class);
        when(visitorTnt.getSource()).thenReturn(visitor);
        EntityDamageByEntityEvent visitorBlast = byEntity(
                frameAt(inside), visitorTnt, EntityDamageEvent.DamageCause.ENTITY_EXPLOSION);
        listener.onItemFrameDamage(visitorBlast);
        listener.onDecorExplosionDamage(visitorBlast);
        assertTrue(visitorBlast.isCancelled(), "visitor-lit TNT answers to the decor gate");

        Player ownerPlayer = owner();
        org.bukkit.entity.TNTPrimed ownerTnt = mock(org.bukkit.entity.TNTPrimed.class);
        when(ownerTnt.getSource()).thenReturn(ownerPlayer);
        EntityDamageByEntityEvent ownerBlast = byEntity(
                frameAt(inside), ownerTnt, EntityDamageEvent.DamageCause.ENTITY_EXPLOSION);
        listener.onItemFrameDamage(ownerBlast);
        listener.onDecorExplosionDamage(ownerBlast);
        assertFalse(ownerBlast.isCancelled(), "owner-lit TNT is the owner's own blast");
    }

    @Test
    void blockBlastOnDecorIsCancelled() {
        EntityDamageEvent standBlast = plain(
                standAt(inside), EntityDamageEvent.DamageCause.BLOCK_EXPLOSION);
        listener.onDecorExplosionDamage(standBlast);
        assertTrue(standBlast.isCancelled());

        EntityDamageEvent frameBlast = plain(
                frameAt(inside), EntityDamageEvent.DamageCause.BLOCK_EXPLOSION);
        listener.onDecorExplosionDamage(frameBlast);
        assertTrue(frameBlast.isCancelled());
    }

    @Test
    void frameOutsidePlotsIsUntouched() {
        EntityDamageByEntityEvent punch = byEntity(
                frameAt(outside), visitor, EntityDamageEvent.DamageCause.ENTITY_ATTACK);
        listener.onItemFrameDamage(punch);
        assertFalse(punch.isCancelled());

        EntityDamageEvent blast = plain(
                frameAt(outside), EntityDamageEvent.DamageCause.BLOCK_EXPLOSION);
        listener.onDecorExplosionDamage(blast);
        assertFalse(blast.isCancelled());
    }
}
