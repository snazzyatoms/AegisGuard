package com.aegisguard.testkit;

import org.bukkit.entity.Player;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link Player} stubs (#135): stable name-derived UUIDs, online, with an
 * optional permission set so {@code player.hasPermission(...)} behaves
 * deterministically.
 */
public final class TestPlayers {

    private TestPlayers() { }

    public static Player player(String name) {
        return player(name, Set.of());
    }

    public static Player player(String name, String... permissions) {
        return player(name, Set.of(permissions));
    }

    public static Player player(String name, Set<String> permissions) {
        Player player = mock(Player.class);
        when(player.getUniqueId())
                .thenReturn(UUID.nameUUIDFromBytes(("aegisguard-test:" + name).getBytes(StandardCharsets.UTF_8)));
        when(player.getName()).thenReturn(name);
        when(player.isOnline()).thenReturn(true);
        when(player.hasPermission(anyString()))
                .thenAnswer(inv -> permissions.contains(inv.getArgument(0)));
        return player;
    }
}
