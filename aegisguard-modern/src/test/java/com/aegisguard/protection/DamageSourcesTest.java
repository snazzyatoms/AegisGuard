package com.aegisguard.protection;

import org.bukkit.Location;
import org.bukkit.entity.AnimalTamer;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Wolf;
import org.bukkit.projectiles.ProjectileSource;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DamageSourcesTest {

    @Test
    void playerResolvesToItself() {
        Player player = player(UUID.randomUUID(), new Location(null, 1, 2, 3));

        DamageSources.Attribution attribution = DamageSources.resolve(player);

        assertEquals(player.getUniqueId(), attribution.playerId());
        assertSame(player, attribution.online());
        assertEquals(player.getLocation(), attribution.origin());
    }

    @Test
    void playerArrowResolvesToShooter() {
        Player shooter = player(UUID.randomUUID(), new Location(null, 4, 5, 6));
        Arrow arrow = mock(Arrow.class);
        when(arrow.getShooter()).thenReturn(shooter);
        when(arrow.getLocation()).thenReturn(new Location(null, 9, 9, 9));

        DamageSources.Attribution attribution = DamageSources.resolve(arrow);

        assertEquals(shooter.getUniqueId(), attribution.playerId());
        assertSame(shooter, attribution.online());
        assertEquals(shooter.getLocation(), attribution.origin());
    }

    @Test
    void offRegionShooterFallsBackToTheDamagersLocation() {
        // Folia: a cross-region getLocation() throws — attribution must keep
        // working, judged from the damager the event actually owns.
        Player shooter = mock(Player.class);
        when(shooter.getUniqueId()).thenReturn(UUID.randomUUID());
        when(shooter.getLocation()).thenThrow(new IllegalStateException("cross-region entity access"));
        Arrow arrow = mock(Arrow.class);
        when(arrow.getShooter()).thenReturn(shooter);
        Location arrowLoc = new Location(null, 9, 9, 9);
        when(arrow.getLocation()).thenReturn(arrowLoc);

        DamageSources.Attribution attribution = DamageSources.resolve(arrow);

        assertEquals(shooter.getUniqueId(), attribution.playerId());
        assertSame(shooter, attribution.online());
        assertSame(arrowLoc, attribution.origin());
    }

    @Test
    void skeletonArrowResolvesToNull() {
        Arrow arrow = mock(Arrow.class);
        when(arrow.getShooter()).thenReturn(mock(ProjectileSource.class));

        assertNull(DamageSources.resolve(arrow));
    }

    @Test
    void primedTntResolvesToSourcePlayer() {
        Player source = player(UUID.randomUUID(), new Location(null, 2, 3, 4));
        TNTPrimed tnt = mock(TNTPrimed.class);
        when(tnt.getSource()).thenReturn(source);
        when(tnt.getLocation()).thenReturn(new Location(null, 8, 8, 8));

        DamageSources.Attribution attribution = DamageSources.resolve(tnt);

        assertEquals(source.getUniqueId(), attribution.playerId());
        assertSame(source, attribution.online());
        assertEquals(source.getLocation(), attribution.origin());
    }

    @Test
    void tamedWolfResolvesToOnlineOwnerAtThePet() {
        Player owner = player(UUID.randomUUID(), new Location(null, 1, 1, 1));
        Location pet = new Location(null, 7, 8, 9);
        Wolf wolf = mock(Wolf.class);
        when(wolf.isTamed()).thenReturn(true);
        when(wolf.getOwner()).thenReturn(owner);
        when(wolf.getLocation()).thenReturn(pet);

        DamageSources.Attribution attribution = DamageSources.resolve(wolf);

        assertEquals(owner.getUniqueId(), attribution.playerId());
        assertSame(owner, attribution.online());
        assertEquals(pet, attribution.origin());
    }

    @Test
    void untamedWolfResolvesToNull() {
        Player owner = player(UUID.randomUUID(), new Location(null, 0, 0, 0));
        Wolf wolf = mock(Wolf.class);
        when(wolf.isTamed()).thenReturn(false);
        when(wolf.getOwner()).thenReturn(owner);

        assertNull(DamageSources.resolve(wolf));
    }

    @Test
    void offlineWolfOwnerResolvesWithoutAnOnlinePlayer() {
        UUID ownerId = UUID.randomUUID();
        AnimalTamer owner = mock(AnimalTamer.class);
        when(owner.getUniqueId()).thenReturn(ownerId);
        Location pet = new Location(null, 3, 4, 5);
        Wolf wolf = mock(Wolf.class);
        when(wolf.isTamed()).thenReturn(true);
        when(wolf.getOwner()).thenReturn(owner);
        when(wolf.getLocation()).thenReturn(pet);

        DamageSources.Attribution attribution = DamageSources.resolve(wolf);

        assertEquals(ownerId, attribution.playerId());
        assertNull(attribution.online());
        assertEquals(pet, attribution.origin());
    }

    @Test
    void areaEffectCloudResolvesToSourcePlayer() {
        Player source = player(UUID.randomUUID(), new Location(null, 6, 7, 8));
        AreaEffectCloud cloud = mock(AreaEffectCloud.class);
        when(cloud.getSource()).thenReturn(source);
        when(cloud.getLocation()).thenReturn(new Location(null, 0, 1, 2));

        DamageSources.Attribution attribution = DamageSources.resolve(cloud);

        assertEquals(source.getUniqueId(), attribution.playerId());
        assertSame(source, attribution.online());
        assertEquals(source.getLocation(), attribution.origin());
    }

    private static Player player(UUID id, Location location) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.getLocation()).thenReturn(location);
        return player;
    }
}
