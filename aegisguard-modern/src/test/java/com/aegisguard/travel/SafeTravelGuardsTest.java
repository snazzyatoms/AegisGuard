package com.aegisguard.travel;

import com.aegisguard.AegisGuard;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Combat tag and travel cooldown are one gate, including party rallies.
 */
class SafeTravelGuardsTest {

    @Test
    void combatTaggedPlayerIsRefusedForPartyKind() {
        SafeTravelService service = service(true, 0);
        Player player = player(false);
        service.markCombat(player);

        SafeTravelResult result = service.checkGuards(player, SafeTravelService.Kind.PARTY);

        assertNotNull(result);
        assertEquals(SafeTravelResult.Status.IN_COMBAT, result.status());
    }

    @Test
    void cooldownBlocksSecondPartyTrip() {
        SafeTravelService service = service(false, 30);
        Player player = player(false);
        service.recordNetworkHop(player);

        SafeTravelResult result = service.checkGuards(player, SafeTravelService.Kind.PARTY);

        assertNotNull(result);
        assertEquals(SafeTravelResult.Status.COOLDOWN, result.status());
        assertTrue(result.remainingSeconds() > 0);
    }

    @Test
    void staffBypassStillApplies() {
        SafeTravelService service = service(true, 30);
        Player player = player(true);
        service.markCombat(player);
        service.recordNetworkHop(player);

        assertNull(service.checkGuards(player, SafeTravelService.Kind.PARTY));
    }

    @Test
    void legacyDefaultsAllowEverything() {
        SafeTravelService service = new SafeTravelService(mock(AegisGuard.class), SafeTravelSettings.defaults());
        Player player = player(false);

        assertNull(service.checkGuards(player, SafeTravelService.Kind.PARTY));
    }

    @Test
    void validateCheckNetworkHopAndTravelShareTheGate() {
        SafeTravelService service = service(true, 0);
        Player player = player(false);
        service.markCombat(player);
        Location destination = new Location(mock(World.class), 10, 64, 10);

        SafeTravelResult validated = service.validate(player, destination, SafeTravelService.Kind.PARTY);
        SafeTravelResult hop = service.checkNetworkHop(player, SafeTravelService.Kind.PARTY);
        SafeTravelResult traveled = service.travel(player, destination, SafeTravelService.Kind.PARTY);

        assertEquals(SafeTravelResult.Status.IN_COMBAT, validated.status());
        assertEquals(validated.status(), hop.status());
        assertEquals(validated.status(), traveled.status());
    }

    private static SafeTravelService service(boolean blockCombat, int cooldownSeconds) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("travel.enabled", true);
        yaml.set("travel.block_while_in_combat", blockCombat);
        yaml.set("travel.cooldown_seconds", cooldownSeconds);
        yaml.set("travel.combat_tag_seconds", 10);
        return new SafeTravelService(mock(AegisGuard.class), SafeTravelSettings.fromConfig(yaml));
    }

    private static Player player(boolean bypass) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.hasPermission("aegis.admin.bypass")).thenReturn(bypass);
        when(player.isOp()).thenReturn(false);
        return player;
    }
}
