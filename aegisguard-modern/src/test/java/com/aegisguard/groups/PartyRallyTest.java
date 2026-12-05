package com.aegisguard.groups;

import com.aegisguard.AegisGuard;
import com.aegisguard.scheduler.AegisScheduler;
import com.aegisguard.travel.SafeTravelResult;
import com.aegisguard.travel.SafeTravelService;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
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
        Location rally = new Location(mock(World.class), 4, 70, 4);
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
    }
}
