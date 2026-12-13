package com.aegisguard.claim;

import com.aegisguard.AegisGuard;
import com.aegisguard.audit.AuditCategory;
import com.aegisguard.audit.AuditService;
import com.aegisguard.claim.PlotMutationService.Outcome;
import com.aegisguard.config.AGConfig;
import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.flags.TriState;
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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #133 — every flag/role mutation routes through {@link PlotMutationService}:
 * permission re-checks, exactly one persist, and the legacy audit strings.
 */
class PlotMutationServiceTest {

    private AegisGuard plugin;
    private IDataStore store;
    private AuditService audit;
    private com.aegisguard.territory.TerritoryLifeService territoryLife;
    private PlotMutationService service;

    private UUID ownerId;
    private Plot plot;
    private Player owner;

    @BeforeEach
    void setUp() {
        FileConfiguration raw = mock(FileConfiguration.class);
        when(raw.getStringList(anyString())).thenReturn(List.of());
        when(raw.getStringList("roles.steward.permissions")).thenReturn(List.of("MANAGE", "MANAGE_MEMBERS"));
        when(raw.getInt(eq("roles.owner.priority"), eq(0))).thenReturn(100);
        when(raw.getInt(eq("roles.co_owner.priority"), eq(0))).thenReturn(90);
        when(raw.getInt(eq("roles.steward.priority"), eq(0))).thenReturn(80);
        when(raw.getInt(eq("roles.moderator.priority"), eq(0))).thenReturn(75);
        when(raw.getInt(eq("roles.member.priority"), eq(0))).thenReturn(30);
        when(raw.getInt(eq("roles.visitor.priority"), eq(0))).thenReturn(10);

        AGConfig cfg = mock(AGConfig.class);
        when(cfg.raw()).thenReturn(raw);

        plugin = mock(AegisGuard.class);
        store = mock(IDataStore.class);
        audit = mock(AuditService.class);
        territoryLife = mock(com.aegisguard.territory.TerritoryLifeService.class);
        when(plugin.store()).thenReturn(store);
        when(plugin.cfg()).thenReturn(cfg);
        when(plugin.audit()).thenReturn(audit);
        when(plugin.territoryLife()).thenReturn(territoryLife);
        when(plugin.isAdmin(any())).thenReturn(false);
        when(plugin.isBypassing(any())).thenReturn(false);
        service = new PlotMutationService(plugin);

        ownerId = UUID.randomUUID();
        plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 16, 16);
        owner = player(ownerId);
    }

    private static Player player(UUID id) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.hasPermission(anyString())).thenReturn(false);
        return player;
    }

    private MockedStatic<Bukkit> offlineBukkit() {
        MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
        bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
        return bukkit;
    }

    // ------------------------------------------------------------------
    // setFlag
    // ------------------------------------------------------------------

    @Test
    void setFlagSavesOnceAndNoChangeSkipsSave() {
        try (MockedStatic<Bukkit> ignored = offlineBukkit()) {
            assertEquals(Outcome.OK, service.setFlag(owner, plot, "pvp", false));
            assertFalse(plot.getFlag("pvp", true));
            verify(store).savePlot(plot);
            verify(store).setDirty(true);

            assertEquals(Outcome.NO_CHANGE, service.setFlag(owner, plot, "pvp", false));
            verify(store, times(1)).savePlot(plot);
        }
    }

    @Test
    void setFlagRejectsNonOwnerWithoutPermission() {
        UUID strangerId = UUID.randomUUID();
        try (MockedStatic<Bukkit> ignored = offlineBukkit()) {
            assertEquals(Outcome.NO_PERMISSION, service.setFlag(player(strangerId), plot, "pvp", false));
            assertTrue(plot.getFlag("pvp", true), "plot must be unchanged");
            verify(store, never()).savePlot(any(Plot.class));
        }
    }

    @Test
    void setFlagRejectsBlankKey() {
        assertEquals(Outcome.UNKNOWN_FLAG, service.setFlag(owner, plot, " ", true));
        verify(store, never()).savePlot(any(Plot.class));
    }

    // ------------------------------------------------------------------
    // setRole
    // ------------------------------------------------------------------

    @Test
    void setRoleOwnerAssignsAndPersistsViaStore() {
        UUID memberId = UUID.randomUUID();
        try (MockedStatic<Bukkit> ignored = offlineBukkit()) {
            assertEquals(Outcome.OK, service.setRole(owner, plot, memberId, "member"));
            verify(store).addPlayerRole(plot, memberId, "member");
        }
    }

    @Test
    void setRoleRespectsHierarchy() {
        UUID stewardId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        assertTrue(plot.setRole(stewardId, "steward", true));
        Player steward = player(stewardId);

        try (MockedStatic<Bukkit> ignored = offlineBukkit()) {
            // steward (80) cannot mint a co_owner (90)
            assertEquals(Outcome.HIERARCHY_DENIED,
                    service.setRole(steward, plot, targetId, "co_owner"));
            verify(store, never()).addPlayerRole(any(Plot.class), any(UUID.class), anyString());

            // the owner can
            assertEquals(Outcome.OK, service.setRole(owner, plot, targetId, "co_owner"));
            verify(store).addPlayerRole(plot, targetId, "co_owner");
        }
    }

    @Test
    void setRoleReportsCapacity() {
        plot.setMaxMembers(1);
        UUID memberId = UUID.randomUUID();
        assertTrue(plot.setRole(UUID.randomUUID(), "member", true), "seed one trusted member");
        try (MockedStatic<Bukkit> ignored = offlineBukkit()) {
            assertEquals(Outcome.CAPACITY_FULL, service.setRole(owner, plot, memberId, "member"));
            verify(store, never()).addPlayerRole(any(Plot.class), any(UUID.class), anyString());
        }
    }

    // ------------------------------------------------------------------
    // removeRole / undo / lock
    // ------------------------------------------------------------------

    @Test
    void removeRoleSavesOnceThroughStore() {
        UUID memberId = UUID.randomUUID();
        assertTrue(plot.setRole(memberId, "member", true));
        try (MockedStatic<Bukkit> ignored = offlineBukkit()) {
            assertEquals(Outcome.OK, service.removeRole(owner, plot, memberId));
            verify(store).removePlayerRole(plot, memberId);
        }
    }

    @Test
    void removeRoleDeniesMemberSelfEditOfOwner() {
        UUID memberId = UUID.randomUUID();
        assertTrue(plot.setRole(memberId, "member", true));
        try (MockedStatic<Bukkit> ignored = offlineBukkit()) {
            assertEquals(Outcome.NO_PERMISSION,
                    service.removeRole(player(memberId), plot, ownerId));
            verify(store, never()).removePlayerRole(any(Plot.class), any(UUID.class));
        }
    }

    @Test
    void undoRoleChangeAuditsLegacyString() {
        UUID memberId = UUID.randomUUID();
        // two-arg setRole (the store's path) records undo history; bypassLock=true does not
        plot.setRole(memberId, "member");
        try (MockedStatic<Bukkit> ignored = offlineBukkit()) {
            assertEquals(Outcome.OK, service.undoRoleChange(owner, plot));
            verify(store).savePlot(plot);
            verify(store).setDirty(true);
            verify(audit).record(eq(AuditCategory.ROLE_CHANGE), eq(owner),
                    eq(plot.getPlotName()), eq("Undid last role change"));

            assertEquals(Outcome.NO_CHANGE, service.undoRoleChange(owner, plot));
        }
    }

    @Test
    void lockMemberAuditsWithName() {
        UUID memberId = UUID.randomUUID();
        assertTrue(plot.setRole(memberId, "member", true));
        try (MockedStatic<Bukkit> ignored = offlineBukkit()) {
            assertEquals(Outcome.OK,
                    service.setMemberLocked(owner, plot, memberId, "Tester", true));
            assertTrue(plot.isMemberLocked(memberId));
            verify(audit).record(eq(AuditCategory.ROLE_CHANGE), eq(owner),
                    eq(plot.getPlotName()), eq("lock Tester"));

            // second lock changes nothing
            assertEquals(Outcome.NO_CHANGE,
                    service.setMemberLocked(owner, plot, memberId, "Tester", true));
        }
    }

    // ------------------------------------------------------------------
    // role flags / nicknames
    // ------------------------------------------------------------------

    @Test
    void setRoleFlagDelegatesToStore() {
        UUID memberId = UUID.randomUUID();
        assertTrue(plot.setRole(memberId, "member", true));
        try (MockedStatic<Bukkit> ignored = offlineBukkit()) {
            assertEquals(Outcome.OK,
                    service.setRoleFlag(owner, plot, memberId, "member", "containers", TriState.DENY));
            verify(store).setRoleFlagState(plot, "member", "containers", TriState.DENY);
        }
    }

    @Test
    void setRoleNicknameSavesOnlyWhenApplied() {
        UUID memberId = UUID.randomUUID();
        assertTrue(plot.setRole(memberId, "member", true));
        try (MockedStatic<Bukkit> ignored = offlineBukkit()) {
            assertEquals(Outcome.OK, service.setRoleNickname(owner, plot, memberId, "Ace"));
            assertEquals("Ace", plot.getRoleNickname(memberId));
            verify(store).savePlot(plot);

            assertEquals(Outcome.NO_CHANGE, service.setRoleNickname(owner, plot, memberId, "   "));
        }
    }

    // ------------------------------------------------------------------
    // #218 — activity log: one entry per successful mutation, none on failure
    // ------------------------------------------------------------------

    @Test
    void setFlagLogsOneWardActivityEntry() {
        try (MockedStatic<Bukkit> ignored = offlineBukkit()) {
            assertEquals(Outcome.OK, service.setFlag(owner, plot, "pvp", false));
            verify(territoryLife).logKey(eq(plot.getPlotId()), eq(ownerId),
                    eq("WARD_CHANGED"), eq("activity_ward_changed"),
                    anyString(), any(java.util.Map.class));
            verify(audit).record(eq(AuditCategory.ROLE_CHANGE), eq(owner),
                    eq(plot.getPlotName()), eq("flag pvp -> off"));
        }
    }

    @Test
    void setRoleAndRemoveLogMemberEntries() {
        UUID memberId = UUID.randomUUID();
        assertTrue(plot.setRole(memberId, "member", true));
        try (MockedStatic<Bukkit> ignored = offlineBukkit()) {
            assertEquals(Outcome.OK, service.setRole(owner, plot, memberId, "steward"));
            verify(territoryLife).logKey(eq(plot.getPlotId()), eq(ownerId),
                    eq("MEMBER_ROLE"), eq("activity_member_role"),
                    anyString(), any(java.util.Map.class));
            verify(audit).record(eq(AuditCategory.ROLE_CHANGE), eq(owner),
                    eq(plot.getPlotName()), anyString());

            assertEquals(Outcome.OK, service.removeRole(owner, plot, memberId));
            verify(territoryLife).logKey(eq(plot.getPlotId()), eq(ownerId),
                    eq("MEMBER_REMOVED"), eq("activity_member_removed"),
                    anyString(), any(java.util.Map.class));
        }
    }

    @Test
    void banAndUnbanLogModerationEntries() {
        UUID targetId = UUID.randomUUID();
        try (MockedStatic<Bukkit> ignored = offlineBukkit()) {
            assertEquals(Outcome.OK, service.ban(owner, plot, targetId));
            verify(territoryLife).logKey(eq(plot.getPlotId()), eq(ownerId),
                    eq("PLAYER_BANNED"), eq("activity_player_banned"),
                    anyString(), any(java.util.Map.class));
            verify(audit).record(eq(AuditCategory.MODERATION), eq(owner),
                    eq(plot.getPlotName()), anyString());

            assertEquals(Outcome.OK, service.unban(owner, plot, targetId));
            verify(territoryLife).logKey(eq(plot.getPlotId()), eq(ownerId),
                    eq("PLAYER_UNBANNED"), eq("activity_player_unbanned"),
                    anyString(), any(java.util.Map.class));
        }
    }

    @Test
    void failedMutationsWriteNoActivity() {
        UUID strangerId = UUID.randomUUID();
        try (MockedStatic<Bukkit> ignored = offlineBukkit()) {
            assertEquals(Outcome.NO_PERMISSION,
                    service.setFlag(player(strangerId), plot, "pvp", false));
            assertEquals(Outcome.NO_PERMISSION,
                    service.ban(player(strangerId), plot, UUID.randomUUID()));
            assertEquals(Outcome.NO_PERMISSION,
                    service.removeRole(player(strangerId), plot, ownerId));
            assertEquals(Outcome.UNKNOWN_FLAG,
                    service.setFlag(owner, plot, " ", true));
            verify(territoryLife, never()).logKey(any(UUID.class), any(UUID.class),
                    anyString(), anyString(), anyString(), any(java.util.Map.class));
        }
    }

}
