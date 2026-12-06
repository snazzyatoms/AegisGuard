package com.aegisguard.protection;

import com.aegisguard.AegisGuard;
import com.aegisguard.config.AGConfig;
import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.util.EffectUtil;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Wolf;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Drives {@link ProtectionManager} combat handlers with a real protected {@link Plot}.
 */
class PvpDamageHandlerTest {

    private static final String BLOCK_FROM_PROTECTED =
            "protection.pvp.block_attacks_from_protected_claims";

    private World world;
    private Plot plot;
    private Location inside;
    private Location outside;
    private AtomicBoolean blockFromProtected;
    private ProtectionManager protection;

    @BeforeEach
    void setUp() {
        world = mock(World.class);
        when(world.getName()).thenReturn("world");
        inside = new Location(world, 5, 64, 5);
        outside = new Location(world, 100, 64, 100);

        UUID owner = UUID.randomUUID();
        plot = new Plot(UUID.randomUUID(), owner, "Owner", "world", 0, 0, 20, 20);
        plot.setFlag("pvp", true);

        IDataStore store = mock(IDataStore.class);
        when(store.getPlotAt(any())).thenAnswer(invocation -> {
            Location loc = invocation.getArgument(0);
            return loc != null && plot.isInside(loc) ? plot : null;
        });

        blockFromProtected = new AtomicBoolean(true);
        FileConfiguration raw = mock(FileConfiguration.class);
        when(raw.getBoolean(eq(BLOCK_FROM_PROTECTED), eq(true))).thenAnswer(invocation -> blockFromProtected.get());
        when(raw.getBoolean(any(String.class), anyBoolean())).thenAnswer(invocation -> {
            String path = invocation.getArgument(0);
            if (BLOCK_FROM_PROTECTED.equals(path)) {
                return blockFromProtected.get();
            }
            return invocation.getArgument(1);
        });
        AGConfig cfg = mock(AGConfig.class);
        when(cfg.raw()).thenReturn(raw);

        AegisGuard plugin = mock(AegisGuard.class);
        when(plugin.store()).thenReturn(store);
        when(plugin.cfg()).thenReturn(cfg);
        when(plugin.effects()).thenReturn(mock(EffectUtil.class));
        when(plugin.isAdmin(any())).thenReturn(false);
        when(plugin.arena()).thenReturn(null);

        protection = new ProtectionManager(plugin);
    }

    @Test
    void attackerInsideProtectedClaimCannotHitVictimOutside() {
        Player attacker = player(UUID.randomUUID(), inside);
        Player victim = player(UUID.randomUUID(), outside);

        EntityDamageByEntityEvent event = damage(victim, attacker, EntityDamageEvent.DamageCause.ENTITY_ATTACK);
        protection.onEntityDamage(event);

        verify(event).setCancelled(true);
    }

    @Test
    void ownerInsideProtectedClaimCannotHitVictimOutside() {
        Player owner = player(plot.getOwner(), inside);
        Player victim = player(UUID.randomUUID(), outside);

        EntityDamageByEntityEvent event = damage(victim, owner, EntityDamageEvent.DamageCause.ENTITY_ATTACK);
        protection.onEntityDamage(event);

        verify(event).setCancelled(true);
    }

    @Test
    void ownerCanStillHitAVisitorInsideTheSameClaim() {
        Player owner = player(plot.getOwner(), inside);
        Player visitor = player(UUID.randomUUID(), new Location(world, 6, 64, 6));

        EntityDamageByEntityEvent event = damage(visitor, owner, EntityDamageEvent.DamageCause.ENTITY_ATTACK);
        protection.onEntityDamage(event);

        verify(event, never()).setCancelled(true);
    }

    @Test
    void playerTntDamagesVictimInsideProtectedClaimIsCancelled() {
        Player source = player(UUID.randomUUID(), outside);
        TNTPrimed tnt = mock(TNTPrimed.class);
        when(tnt.getSource()).thenReturn(source);
        when(tnt.getLocation()).thenReturn(outside);
        Player victim = player(UUID.randomUUID(), inside);

        EntityDamageByEntityEvent event = damage(victim, tnt, EntityDamageEvent.DamageCause.ENTITY_EXPLOSION);
        protection.onEntityDamage(event);

        verify(event).setCancelled(true);
    }

    @Test
    void tamedWolfDamagesVictimInsideProtectedClaimIsCancelled() {
        Player owner = player(UUID.randomUUID(), outside);
        Wolf wolf = mock(Wolf.class);
        when(wolf.isTamed()).thenReturn(true);
        when(wolf.getOwner()).thenReturn(owner);
        when(wolf.getLocation()).thenReturn(outside);
        Player victim = player(UUID.randomUUID(), inside);

        EntityDamageByEntityEvent event = damage(victim, wolf, EntityDamageEvent.DamageCause.ENTITY_ATTACK);
        protection.onEntityDamage(event);

        verify(event).setCancelled(true);
    }

    @Test
    void strangerInsideCannotHitAnotherStrangerInside() {
        Player attacker = player(UUID.randomUUID(), inside);
        Player victim = player(UUID.randomUUID(), new Location(world, 6, 64, 6));

        EntityDamageByEntityEvent event = damage(victim, attacker, EntityDamageEvent.DamageCause.ENTITY_ATTACK);
        protection.onEntityDamage(event);

        verify(event).setCancelled(true);
    }

    @Test
    void fightInUnprotectedLandIsAllowed() {
        Player attacker = player(UUID.randomUUID(), outside);
        Player victim = player(UUID.randomUUID(), new Location(world, 120, 64, 120));

        EntityDamageByEntityEvent event = damage(victim, attacker, EntityDamageEvent.DamageCause.ENTITY_ATTACK);
        protection.onEntityDamage(event);

        verify(event, never()).setCancelled(true);
    }

    @Test
    void toggleOffRestoresAttacksOutOfAProtectedClaim() {
        blockFromProtected.set(false);
        Player attacker = player(UUID.randomUUID(), inside);
        Player victim = player(UUID.randomUUID(), outside);

        EntityDamageByEntityEvent event = damage(victim, attacker, EntityDamageEvent.DamageCause.ENTITY_ATTACK);
        protection.onEntityDamage(event);

        verify(event, never()).setCancelled(true);
    }

    @Test
    void flameArrowCannotIgniteAVictimInsideAProtectedClaim() {
        Player shooter = player(UUID.randomUUID(), outside);
        Arrow arrow = mock(Arrow.class);
        when(arrow.getShooter()).thenReturn(shooter);
        when(arrow.getLocation()).thenReturn(inside);
        Player victim = player(UUID.randomUUID(), inside);

        EntityCombustByEntityEvent event = mock(EntityCombustByEntityEvent.class);
        when(event.getEntity()).thenReturn(victim);
        when(event.getCombuster()).thenReturn(arrow);

        protection.onCombust(event);

        verify(event).setCancelled(true);
    }

    @Test
    void endCrystalBlastInsideProtectedClaimIsCancelled() {
        EnderCrystal crystal = mock(EnderCrystal.class);
        when(crystal.getLocation()).thenReturn(inside);
        Player victim = player(UUID.randomUUID(), inside);

        EntityDamageByEntityEvent event = damage(victim, crystal, EntityDamageEvent.DamageCause.ENTITY_EXPLOSION);
        protection.onEntityDamage(event);

        verify(event).setCancelled(true);
    }

    @Test
    void creeperBlastInsideProtectedClaimIsNotCancelled() {
        Creeper creeper = mock(Creeper.class);
        when(creeper.getLocation()).thenReturn(inside);
        Player victim = player(UUID.randomUUID(), inside);

        EntityDamageByEntityEvent event = damage(victim, creeper, EntityDamageEvent.DamageCause.ENTITY_EXPLOSION);
        protection.onEntityDamage(event);

        verify(event, never()).setCancelled(true);
    }

    @Test
    void blockExplosionInsideProtectedClaimIsCancelled() {
        Player victim = player(UUID.randomUUID(), inside);
        EntityDamageEvent event = mock(EntityDamageEvent.class);
        when(event.getEntity()).thenReturn(victim);
        when(event.getCause()).thenReturn(EntityDamageEvent.DamageCause.BLOCK_EXPLOSION);

        protection.onBlockExplosionDamage(event);

        verify(event).setCancelled(true);
    }

    private EntityDamageByEntityEvent damage(Player victim, Entity damager, EntityDamageEvent.DamageCause cause) {
        EntityDamageByEntityEvent event = mock(EntityDamageByEntityEvent.class);
        when(event.getEntity()).thenReturn(victim);
        when(event.getDamager()).thenReturn(damager);
        when(event.getCause()).thenReturn(cause);
        return event;
    }

    private static Player player(UUID id, Location location) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.getLocation()).thenReturn(location);
        return player;
    }
}
