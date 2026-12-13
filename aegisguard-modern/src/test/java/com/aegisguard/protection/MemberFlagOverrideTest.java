package com.aegisguard.protection;

import com.aegisguard.AegisGuard;
import com.aegisguard.config.AGConfig;
import com.aegisguard.data.Plot;
import com.aegisguard.flags.TriState;
import com.aegisguard.snapshots.ClaimSnapshot;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * Per-member flag overrides (#216): they sit above the role layer in
 * hasPermission/canBuild/flag resolution, persist across role changes, and
 * die with the member's access (role removal, ban, clearPlayerAccess).
 */
class MemberFlagOverrideTest {

    @Test
    void memberDenyBeatsRoleAllowAndMemberAllowBeatsRoleDeny() {
        UUID ownerId = UUID.randomUUID();
        UUID memberId = UUID.randomUUID();
        Plot plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 20, 20);
        assertTrue(plot.setRole(memberId, "member", true));
        Player member = player(memberId);

        FileConfiguration raw = mock(FileConfiguration.class);
        when(raw.getStringList(anyString())).thenReturn(List.of());
        AegisGuard plugin = plugin(raw);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getServer).thenReturn(null);
            bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);

            // Role ALLOWs build, the member-level DENY still blocks them.
            plot.setFlag("build", false);
            plot.setRoleFlagState("member", "build", TriState.ALLOW);
            assertTrue(plot.canBuild(member, plugin, "BUILD"), "role ALLOW opens the plot");
            plot.setMemberFlagState(memberId, "build", TriState.DENY);
            assertFalse(plot.canBuild(member, plugin, "BUILD"),
                    "member DENY beats a role ALLOW");
            assertEquals(Boolean.FALSE, plot.resolveRoleFlagOverride(memberId, "build"));

            // Role DENYs build, the member-level ALLOW still opens it.
            plot.setMemberFlagState(memberId, "build", TriState.ALLOW);
            plot.setRoleFlagState("member", "build", TriState.DENY);
            assertTrue(plot.canBuild(member, plugin, "BUILD"),
                    "member ALLOW beats a role DENY");
            assertEquals(Boolean.TRUE, plot.resolveRoleFlagOverride(memberId, "build"));
        }
    }

    @Test
    void memberFlagOverridesCatalogPermissions() {
        UUID ownerId = UUID.randomUUID();
        UUID memberId = UUID.randomUUID();
        Plot plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 20, 20);
        assertTrue(plot.setRole(memberId, "member", true));

        FileConfiguration raw = mock(FileConfiguration.class);
        when(raw.getStringList(anyString())).thenReturn(List.of());
        when(raw.getStringList("roles.member.permissions")).thenReturn(List.of("INTERACT", "CONTAINERS"));
        AegisGuard plugin = plugin(raw);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getServer).thenReturn(null);
            bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);

            assertTrue(plot.hasPermission(memberId, "CONTAINERS", plugin),
                    "role catalog grants containers");
            plot.setMemberFlagState(memberId, "containers", TriState.DENY);
            assertFalse(plot.hasPermission(memberId, "CONTAINERS", plugin),
                    "member DENY beats the role catalog");
            plot.setMemberFlagState(memberId, "containers", TriState.INHERIT);
            assertTrue(plot.hasPermission(memberId, "CONTAINERS", plugin),
                    "INHERIT falls back to the catalog");
        }
    }

    @Test
    void memberFlagsSurviveRoleChangesButNotRemoval() {
        UUID ownerId = UUID.randomUUID();
        UUID memberId = UUID.randomUUID();
        Plot plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 20, 20);
        assertTrue(plot.setRole(memberId, "member", true));
        plot.setMemberFlagState(memberId, "pvp", TriState.DENY);

        assertTrue(plot.setRole(memberId, "farmer", true));
        assertEquals(TriState.DENY, plot.getMemberFlagState(memberId, "pvp"),
                "member override follows the member across a role change");

        assertTrue(plot.removeRole(memberId, true));
        assertEquals(TriState.INHERIT, plot.getMemberFlagState(memberId, "pvp"),
                "removing the member clears their overrides");
        assertTrue(plot.getMemberFlagStates().isEmpty());
    }

    @Test
    void memberFlagsClearOnBanAndClearPlayerAccess() {
        UUID ownerId = UUID.randomUUID();
        UUID banned = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        Plot plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 20, 20);
        assertTrue(plot.setRole(banned, "member", true));
        plot.setMemberFlagState(banned, "containers", TriState.ALLOW);
        plot.addBan(banned);
        assertEquals(TriState.INHERIT, plot.getMemberFlagState(banned, "containers"),
                "a ban wipes the member layer");

        plot.setMemberFlagState(other, "containers", TriState.ALLOW);
        plot.clearPlayerAccess();
        assertEquals(TriState.INHERIT, plot.getMemberFlagState(other, "containers"));
        assertTrue(plot.getMemberFlagStates().isEmpty());
    }

    @Test
    void memberFlagsRoundTrip() {
        UUID ownerId = UUID.randomUUID();
        UUID memberId = UUID.randomUUID();
        Plot plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 20, 20);
        plot.setMemberFlagState(memberId, "pvp", TriState.DENY);
        plot.setMemberFlagState(memberId, "containers", TriState.ALLOW);
        plot.setMemberFlagState(memberId, "build", TriState.INHERIT); // pruned on write

        String blob = plot.serializeMemberFlags();
        assertTrue(blob.contains(memberId + "|pvp|DENY"));
        assertTrue(blob.contains(memberId + "|containers|ALLOW"));
        assertFalse(blob.contains("INHERIT"));

        Plot restored = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 20, 20);
        restored.deserializeMemberFlags(blob);
        assertEquals(TriState.DENY, restored.getMemberFlagState(memberId, "pvp"));
        assertEquals(TriState.ALLOW, restored.getMemberFlagState(memberId, "containers"));

        // Garbage never wipes existing state; merge mode keeps pre-set entries.
        restored.setMemberFlagState(memberId, "pvp", TriState.ALLOW);
        restored.deserializeMemberFlags("garbage|malformed");
        assertEquals(TriState.ALLOW, restored.getMemberFlagState(memberId, "pvp"));

        restored.deserializeMemberFlags(memberId + "|pvp|DENY", false);
        assertEquals(TriState.DENY, restored.getMemberFlagState(memberId, "pvp"));
    }

    @Test
    void memberFlagsLandInSnapshots() {
        UUID ownerId = UUID.randomUUID();
        UUID memberId = UUID.randomUUID();
        Plot plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 20, 20);
        plot.setMemberFlagState(memberId, "containers", TriState.DENY);

        ClaimSnapshot snapshot = new ClaimSnapshot(plot, ClaimSnapshot.SnapshotType.PRE_DELETE, "", null);
        assertTrue(snapshot.getMemberFlagsBlob().contains(memberId + "|containers|DENY"),
                "member overrides ride the snapshot blob");

        Plot restored = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 20, 20);
        restored.deserializeMemberFlags(snapshot.getMemberFlagsBlob());
        assertEquals(TriState.DENY, restored.getMemberFlagState(memberId, "containers"));
    }

    private static AegisGuard plugin(FileConfiguration raw) {
        AGConfig cfg = mock(AGConfig.class);
        when(cfg.raw()).thenReturn(raw);
        AegisGuard plugin = mock(AegisGuard.class);
        when(plugin.cfg()).thenReturn(cfg);
        when(plugin.isAdmin(any())).thenReturn(false);
        when(plugin.isBypassing(any())).thenReturn(false);
        return plugin;
    }

    private static Player player(UUID id) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.hasPermission(anyString())).thenReturn(false);
        return player;
    }
}
