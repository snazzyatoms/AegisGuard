package com.aegisguard.claim;

import com.aegisguard.AegisGuard;
import com.aegisguard.claim.PlotMutationService.Outcome;
import com.aegisguard.config.AGConfig;
import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #185 — ban/unban/kick hierarchy gating in {@link PlotMutationService}:
 * a moderator may never strip a higher rank's role via ban, may not lift a
 * senior-issued ban, and may not kick someone at or above their rank.
 */
class PlotMutationServiceBanTest {

    private AegisGuard plugin;
    private IDataStore store;
    private PlotMutationService service;

    private UUID ownerId;
    private UUID coOwnerId;
    private UUID moderatorId;
    private UUID builderId;
    private Plot plot;
    private Player owner;
    private Player coOwner;
    private Player moderator;

    @BeforeEach
    void setUp() {
        FileConfiguration raw = mock(FileConfiguration.class);
        when(raw.getStringList(anyString())).thenReturn(List.of());
        when(raw.getStringList("roles.co_owner.permissions")).thenReturn(List.of("MANAGE", "MANAGE_MEMBERS"));
        when(raw.getStringList("roles.moderator.permissions")).thenReturn(List.of("MANAGE"));
        when(raw.getInt(eq("roles.owner.priority"), eq(0))).thenReturn(100);
        when(raw.getInt(eq("roles.co_owner.priority"), eq(0))).thenReturn(90);
        when(raw.getInt(eq("roles.moderator.priority"), eq(0))).thenReturn(75);
        when(raw.getInt(eq("roles.builder.priority"), eq(0))).thenReturn(40);
        when(raw.getInt(eq("roles.visitor.priority"), eq(0))).thenReturn(10);

        AGConfig cfg = mock(AGConfig.class);
        when(cfg.raw()).thenReturn(raw);

        plugin = mock(AegisGuard.class);
        store = mock(IDataStore.class);
        when(plugin.store()).thenReturn(store);
        when(plugin.cfg()).thenReturn(cfg);
        when(plugin.isAdmin(any())).thenReturn(false);
        when(plugin.isBypassing(any())).thenReturn(false);
        service = new PlotMutationService(plugin);

        ownerId = UUID.randomUUID();
        coOwnerId = UUID.randomUUID();
        moderatorId = UUID.randomUUID();
        builderId = UUID.randomUUID();
        plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 16, 16);
        plot.setRole(coOwnerId, "co_owner");
        plot.setRole(moderatorId, "moderator");
        plot.setRole(builderId, "builder");
        owner = player(ownerId);
        coOwner = player(coOwnerId);
        moderator = player(moderatorId);
    }

    private static Player player(UUID id) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.hasPermission(anyString())).thenReturn(false);
        when(player.isOp()).thenReturn(false);
        return player;
    }

    @Test
    void moderatorCannotBanCoOwnerAndRoleSurvives() {
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
            assertEquals(Outcome.HIERARCHY_DENIED, service.ban(moderator, plot, coOwnerId));
        }
        assertFalse(plot.isBanned(coOwnerId));
        assertEquals("co_owner", plot.getRole(coOwnerId), "the refused ban must not strip the role");
        verify(store, never()).savePlot(plot);
    }

    @Test
    void coOwnerCanBanBuilderAndRoleIsStripped() {
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
            assertEquals(Outcome.OK, service.ban(coOwner, plot, builderId));
        }
        assertTrue(plot.isBanned(builderId));
        assertEquals("visitor", plot.getRole(builderId), "banning strips the target's role");
        assertEquals(coOwnerId, plot.getBanIssuer(builderId), "the issuer is recorded");
        verify(store).savePlot(plot);
    }

    @Test
    void ownerCannotBeBannedAndSelfBanIsRefused() {
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
            assertEquals(Outcome.HIERARCHY_DENIED, service.ban(coOwner, plot, ownerId));
            assertEquals(Outcome.HIERARCHY_DENIED, service.ban(coOwner, plot, coOwnerId));
        }
        assertFalse(plot.isBanned(ownerId));
        assertFalse(plot.isBanned(coOwnerId));
    }

    @Test
    void moderatorCannotUnbanOwnerIssuedBan() {
        plot.addBan(builderId, ownerId);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
            assertEquals(Outcome.HIERARCHY_DENIED, service.unban(moderator, plot, builderId));
        }
        assertTrue(plot.isBanned(builderId));
    }

    @Test
    void moderatorCannotLiftLegacyBanButCoOwnerCan() {
        // Legacy bans carry no issuer record — owner-level protection.
        plot.addBan(builderId);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
            assertEquals(Outcome.HIERARCHY_DENIED, service.unban(moderator, plot, builderId));
            assertEquals(Outcome.OK, service.unban(coOwner, plot, builderId));
        }
        assertFalse(plot.isBanned(builderId));
    }

    @Test
    void moderatorCannotKickCoOwner() {
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
            assertEquals(Outcome.HIERARCHY_DENIED, service.canKick(moderator, plot, coOwnerId));
            assertEquals(Outcome.OK, service.canKick(coOwner, plot, builderId));
        }
    }

    @Test
    void removeBanClearsTheIssuerRecord() {
        plot.addBan(builderId, coOwnerId);
        plot.removeBan(builderId);
        assertNull(plot.getBanIssuer(builderId));
    }
}
