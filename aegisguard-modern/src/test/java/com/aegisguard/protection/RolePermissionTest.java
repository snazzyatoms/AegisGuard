package com.aegisguard.protection;

import com.aegisguard.AegisGuard;
import com.aegisguard.config.AGConfig;
import com.aegisguard.data.Plot;
import com.aegisguard.flags.TriState;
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
 * Owner-only actions stay with the owner (#93). A role-flag override beats the
 * plot flag in both directions for entry, build, and containers (#95).
 */
class RolePermissionTest {

    @Test
    void manageRoleCannotUnclaimOrChangeOwner() {
        UUID ownerId = UUID.randomUUID();
        UUID managerId = UUID.randomUUID();
        Plot plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 20, 20);
        assertTrue(plot.setRole(managerId, "moderator", true));

        AegisGuard plugin = pluginWithPermissions("moderator", List.of("MANAGE", "INTERACT", "CONTAINERS"));
        Player manager = player(managerId);
        Player owner = player(ownerId);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
            assertTrue(plot.canManage(manager, plugin), "MANAGE may run the claim");
            assertFalse(plot.canDelete(manager, plugin), "MANAGE cannot unclaim");
            assertFalse(plot.isOwner(managerId), "MANAGE cannot change owner");
            assertFalse(plot.canAssignRole(manager, "owner", plugin));
            assertEquals(ownerId, plot.getOwner());

            assertTrue(plot.isOwner(ownerId));
            assertTrue(plot.canDelete(owner, plugin));
            assertTrue(plot.canAssignRole(owner, "member", plugin));
        }
    }

    @Test
    void roleFlagOverridesPlotFlagBothWays() {
        UUID ownerId = UUID.randomUUID();
        UUID memberId = UUID.randomUUID();
        Plot plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 20, 20);
        Plot outside = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 40, 0, 60, 20);
        assertTrue(plot.setRole(memberId, "visitor", true));
        Player member = player(memberId);

        FileConfiguration raw = mock(FileConfiguration.class);
        when(raw.getStringList(anyString())).thenReturn(List.of());
        AegisGuard plugin = plugin(raw);
        ProtectionManager protection = new ProtectionManager(plugin);
        RecordingEvents events = new RecordingEvents();
        protection.setTransitionEvents(events);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getServer).thenReturn(null);
            bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);

            plot.setFlag("entry", true);
            plot.setRoleFlagState("visitor", "entry", TriState.DENY);
            assertEquals(Boolean.FALSE, plot.resolveRoleFlagOverride(memberId, "entry"));
            assertEquals(ProtectionManager.Transition.DENY_PRIVATE,
                    protection.guardTransition(member, outside, plot));
            assertTrue(events.order.isEmpty(), "a role denial fires no enter and no leave");

            events.order.clear();
            plot.setFlag("entry", false);
            plot.setRoleFlagState("visitor", "entry", TriState.ALLOW);
            assertEquals(Boolean.TRUE, plot.resolveRoleFlagOverride(memberId, "entry"));
            assertEquals(ProtectionManager.Transition.ALLOW,
                    protection.guardTransition(member, outside, plot));
            assertEquals(List.of("enter", "leave"), events.order);

            plot.setFlag("build", false);
            plot.setRoleFlagState("visitor", "build", TriState.DENY);
            assertFalse(plot.canBuild(member, plugin, "BUILD"),
                    "role FALSE closes a plot whose build flag is open");
            plot.setFlag("build", true);
            plot.setRoleFlagState("visitor", "build", TriState.ALLOW);
            assertTrue(plot.canBuild(member, plugin, "BUILD"),
                    "role TRUE opens a plot whose build flag is protected");

            plot.setRoleFlagState("visitor", "build", TriState.INHERIT);
            when(raw.getStringList("roles.visitor.permissions")).thenReturn(List.of("INTERACT", "CONTAINERS"));
            plot.setFlag("containers", false);
            plot.setRoleFlagState("visitor", "containers", TriState.DENY);
            assertFalse(plot.canInteractAt(member, null, plugin, "CONTAINERS"),
                    "role FALSE closes containers the role would otherwise have");
            when(raw.getStringList("roles.visitor.permissions")).thenReturn(List.of("INTERACT"));
            plot.setFlag("containers", true);
            plot.setRoleFlagState("visitor", "containers", TriState.ALLOW);
            assertTrue(plot.canInteractAt(member, null, plugin, "CONTAINERS"),
                    "role TRUE opens containers the role does not otherwise have");
        }
    }

    /**
     * #215 — opening building must not open other wards: a public-build plot
     * still enforces containers/farm/vehicles/redstone, and a role's build
     * ALLOW never beats a token-specific DENY.
     */
    @Test
    void publicBuildOpensOnlyBuildTokens() {
        UUID ownerId = UUID.randomUUID();
        UUID visitorId = UUID.randomUUID();
        Plot plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 20, 20);
        Player visitor = player(visitorId);

        FileConfiguration raw = mock(FileConfiguration.class);
        when(raw.getStringList(anyString())).thenReturn(List.of());
        when(raw.getStringList("roles.visitor.permissions")).thenReturn(List.of("INTERACT"));
        AegisGuard plugin = plugin(raw);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getServer).thenReturn(null);
            bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);

            plot.setFlag("build", false);
            assertTrue(plot.canBuild(visitor, plugin, "BLOCK_PLACE"),
                    "public-build still opens building");
            for (String token : List.of("CONTAINERS", "FARM", "VEHICLES", "REDSTONE")) {
                assertFalse(plot.canInteractAt(visitor, null, plugin, token),
                        "public-build must not open " + token);
            }
        }
    }

    @Test
    void buildAllowDoesNotBeatTokenDeny() {
        UUID ownerId = UUID.randomUUID();
        UUID memberId = UUID.randomUUID();
        Plot plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 20, 20);
        assertTrue(plot.setRole(memberId, "member", true));
        Player member = player(memberId);

        FileConfiguration raw = mock(FileConfiguration.class);
        when(raw.getStringList(anyString())).thenReturn(List.of());
        when(raw.getStringList("roles.member.permissions")).thenReturn(List.of("INTERACT", "BLOCK_PLACE"));
        AegisGuard plugin = plugin(raw);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getServer).thenReturn(null);
            bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);

            plot.setRoleFlagState("member", "build", TriState.ALLOW);
            plot.setRoleFlagState("member", "containers", TriState.DENY);
            assertFalse(plot.canInteractAt(member, null, plugin, "CONTAINERS"),
                    "containers DENY beats the role's build ALLOW");
            assertTrue(plot.canBuild(member, plugin, "BLOCK_PLACE"),
                    "build ALLOW still opens building");
        }
    }

    @Test
    void visitorRoleBuildDenyClosesPublicBuild() {
        UUID ownerId = UUID.randomUUID();
        UUID visitorId = UUID.randomUUID();
        Plot plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 20, 20);
        Player visitor = player(visitorId);

        FileConfiguration raw = mock(FileConfiguration.class);
        when(raw.getStringList(anyString())).thenReturn(List.of());
        when(raw.getStringList("roles.visitor.permissions")).thenReturn(List.of("INTERACT", "BLOCK_PLACE"));
        AegisGuard plugin = plugin(raw);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getServer).thenReturn(null);
            bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);

            plot.setFlag("build", false);
            assertTrue(plot.canBuild(visitor, plugin, "BLOCK_PLACE"),
                    "public-build open while the visitor flag inherits");

            plot.setRoleFlagState("visitor", "build", TriState.DENY);
            assertFalse(plot.canBuild(visitor, plugin, "BLOCK_PLACE"),
                    "a visitor-role build DENY applies to role-less players");
            assertFalse(plot.canInteractAt(visitor, null, plugin, "BLOCK_PLACE"));
        }
    }

    private static AegisGuard pluginWithPermissions(String role, java.util.List<String> permissions) {
        FileConfiguration raw = mock(FileConfiguration.class);
        when(raw.getStringList(anyString())).thenReturn(List.of());
        when(raw.getStringList("roles." + role + ".permissions")).thenReturn(permissions);
        return plugin(raw);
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

    private static final class RecordingEvents implements ProtectionManager.TransitionEvents {
        private final java.util.List<String> order = new java.util.ArrayList<>();

        @Override
        public boolean fireEnter(Player player, Plot to) {
            order.add("enter");
            return false;
        }

        @Override
        public void fireLeave(Player player, Plot from) {
            order.add("leave");
        }
    }
}
