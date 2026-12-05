package com.aegisguard.groups;

import com.aegisguard.AegisGuard;
import com.aegisguard.scheduler.AegisScheduler;
import com.aegisguard.travel.SafeTravelResult;
import com.aegisguard.travel.SafeTravelService;

import java.util.concurrent.CompletableFuture;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Answering a party rally is a player-initiated trip, not a raw teleport.
 */
class PartyRallyTest {

    @Test
    void memberRallyUsesPartyKindAndDoesNotTeleportDirectly() {
        AegisGuard plugin = mock(AegisGuard.class);
        SafeTravelService safeTravel = mock(SafeTravelService.class);
        when(safeTravel.travel(any(), any(), eq(SafeTravelService.Kind.PARTY)))
                .thenReturn(SafeTravelResult.inCombat(5_000L));
        when(plugin.safeTravel()).thenReturn(safeTravel);

        UUID id = UUID.randomUUID();
        // Location stores its world weakly. Keep this reference or getWorld() throws "World unloaded".
        World world = mock(World.class);
        Location rally = new Location(world, 4, 70, 4);
        PartyService parties = mock(PartyService.class);
        when(parties.rallyPointFor(id)).thenReturn(rally);
        when(plugin.parties()).thenReturn(parties);

        AegisScheduler scheduler = mock(AegisScheduler.class);
        when(scheduler.runEntity(any(), any(Runnable.class), any(Runnable.class))).thenAnswer(invocation -> {
            invocation.getArgument(1, Runnable.class).run();
            return AegisScheduler.DispatchResult.ACCEPTED;
        });
        when(plugin.scheduler()).thenReturn(scheduler);

        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.isOnline()).thenReturn(true);

        new PartyCommands(plugin).answerRally(player);

        verify(safeTravel).travel(player, rally, SafeTravelService.Kind.PARTY);
        verify(player, never()).teleportAsync(any(Location.class));
        assertNotNull(world);
    }

    @Test
    void unloadedRallyWorldDoesNotTeleport() throws Exception {
        AegisGuard plugin = mock(AegisGuard.class);
        SafeTravelService safeTravel = mock(SafeTravelService.class);
        when(plugin.safeTravel()).thenReturn(safeTravel);

        UUID id = UUID.randomUUID();
        Location rally = new Location(mock(World.class), 1, 2, 3);
        Field world = Location.class.getDeclaredField("world");
        world.setAccessible(true);
        world.set(rally, null);

        PartyService parties = mock(PartyService.class);
        when(parties.rallyPointFor(id)).thenReturn(rally);
        when(plugin.parties()).thenReturn(parties);

        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);

        new PartyCommands(plugin).answerRally(player);

        verify(safeTravel, never()).travel(any(), any(), any());
        verify(player, never()).teleportAsync(any(Location.class));
    }

    @Test
    void deferredRefusalDoesNotAnnounceTheMove() {
        CompletableFuture<Boolean> teleport = new CompletableFuture<>();
        Player player = rallyWithFuture(teleport);

        teleport.complete(false);

        verify(player, never()).sendMessage(anyString());
        verify(player, never()).teleportAsync(any(Location.class));
    }

    @Test
    void acceptedTeleportAnnouncesTheMove() {
        CompletableFuture<Boolean> teleport = new CompletableFuture<>();
        Player player = rallyWithFuture(teleport);

        verify(player, never()).sendMessage(anyString());
        teleport.complete(true);

        verify(player).sendMessage(contains("Moving to the rally point"));
    }

    private Player rallyWithFuture(CompletableFuture<Boolean> teleport) {
        AegisGuard plugin = mock(AegisGuard.class);
        SafeTravelService safeTravel = mock(SafeTravelService.class);
        World world = mock(World.class);
        Location rally = new Location(world, 8, 64, 8);
        when(safeTravel.travel(any(), any(), eq(SafeTravelService.Kind.PARTY)))
                .thenReturn(SafeTravelResult.success(rally, teleport));
        when(plugin.safeTravel()).thenReturn(safeTravel);

        UUID id = UUID.randomUUID();
        PartyService parties = mock(PartyService.class);
        when(parties.rallyPointFor(id)).thenReturn(rally);
        when(plugin.parties()).thenReturn(parties);

        AegisScheduler scheduler = mock(AegisScheduler.class);
        when(scheduler.runEntity(any(), any(Runnable.class), any(Runnable.class))).thenAnswer(invocation -> {
            invocation.getArgument(1, Runnable.class).run();
            return AegisScheduler.DispatchResult.ACCEPTED;
        });
        when(plugin.scheduler()).thenReturn(scheduler);

        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.isOnline()).thenReturn(true);
        new PartyCommands(plugin).answerRally(player);
        assertNotNull(world);
        return player;
    }
}
