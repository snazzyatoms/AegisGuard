package com.aegisguard.claim;

import com.aegisguard.AegisGuard;
import org.bukkit.event.Cancellable;
import com.aegisguard.claim.PlotMutationService.Outcome;
import com.aegisguard.config.AGConfig;
import com.aegisguard.data.Plot;
import com.aegisguard.testkit.FakeDataStore;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * #241: "undo last role change" must respect the same hierarchy as a fresh
 * edit — a steward cannot restore a removed co-owner or reverse an owner's
 * promotion, and the replay fires {@code PlotRoleChangeEvent} like a real edit.
 */
class Issue241RoleUndoHierarchyTest {

    private AegisGuard plugin;
    private PlotMutationService service;
    private MockedStatic<Bukkit> bukkit;

    private UUID ownerId;
    private UUID stewardId;
    private Plot plot;
    private Player owner;
    private Player steward;

    @BeforeEach
    void setUp() {
        FileConfiguration raw = mock(FileConfiguration.class);
        when(raw.getStringList(anyString())).thenReturn(List.of());
        when(raw.getStringList("roles.steward.permissions")).thenReturn(List.of("MANAGE", "MANAGE_MEMBERS"));
        when(raw.getInt(eq("roles.owner.priority"), eq(0))).thenReturn(100);
        when(raw.getInt(eq("roles.co_owner.priority"), eq(0))).thenReturn(90);
        when(raw.getInt(eq("roles.steward.priority"), eq(0))).thenReturn(80);
        when(raw.getInt(eq("roles.member.priority"), eq(0))).thenReturn(30);
        when(raw.getInt(eq("roles.visitor.priority"), eq(0))).thenReturn(10);

        AGConfig cfg = mock(AGConfig.class);
        when(cfg.raw()).thenReturn(raw);

        plugin = mock(AegisGuard.class);
        when(plugin.cfg()).thenReturn(cfg);
        when(plugin.store()).thenReturn(new FakeDataStore());
        when(plugin.isAdmin(any())).thenReturn(false);
        when(plugin.isBypassing(any())).thenReturn(false);
        service = new PlotMutationService(plugin);

        ownerId = UUID.randomUUID();
        stewardId = UUID.randomUUID();
        plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 16, 16);
        plot.setRole(stewardId, "steward", true); // seeded before history matters
        plot.dropRoleChange(plot.peekLastRoleChange()); // bypass writes history
        owner = player(ownerId);
        steward = player(stewardId);

        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getServer).thenReturn(null); // events off by default
        bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
    }

    @org.junit.jupiter.api.AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    private static Player player(UUID id) {
        Player p = mock(Player.class);
        when(p.getUniqueId()).thenReturn(id);
        when(p.hasPermission(anyString())).thenReturn(false);
        return p;
    }

    @Test
    void stewardCannotUndoOwnersRemovalOfCoOwner() {
        UUID coOwner = UUID.randomUUID();
        assertEquals(Outcome.OK, service.setRole(owner, plot, coOwner, "co_owner"));
        plot.unlockMember(coOwner); // a lock would block even the owner path
        assertEquals(Outcome.OK, service.removeRole(owner, plot, coOwner));

        assertEquals(Outcome.HIERARCHY_DENIED, service.undoRoleChange(steward, plot),
                "restoring a co_owner is a role a steward may never assign");
        assertNull(plot.getPlayerRoles().get(coOwner));

        assertEquals(Outcome.OK, service.undoRoleChange(owner, plot));
        assertEquals("co_owner", plot.getRole(coOwner));
    }

    @Test
    void stewardCannotUndoOwnersPromotionOfAnotherMember() {
        UUID member = UUID.randomUUID();
        assertEquals(Outcome.OK, service.setRole(owner, plot, member, "co_owner"));
        plot.unlockMember(member);

        assertEquals(Outcome.HIERARCHY_DENIED, service.undoRoleChange(steward, plot),
                "the co_owner target outranks the steward");
        assertEquals("co_owner", plot.getRole(member));
    }

    @Test
    void stewardCanUndoTheirOwnEditOnAMember() {
        UUID member = UUID.randomUUID();
        assertEquals(Outcome.OK, service.setRole(steward, plot, member, "member"));

        assertEquals(Outcome.OK, service.undoRoleChange(steward, plot));
        assertNull(plot.getPlayerRoles().get(member));
    }

    @Test
    void sameRankPeerCannotUndoAnotherStewardsEdit() {
        plot.setMaxMembers(10); // room for a second steward plus the member
        UUID peerId = UUID.randomUUID();
        Player peer = player(peerId);
        plot.setRole(peerId, "steward", true);
        plot.dropRoleChange(plot.peekLastRoleChange());

        UUID member = UUID.randomUUID();
        assertEquals(Outcome.OK, service.setRole(steward, plot, member, "member"));

        // A peer at the same rank must strictly outrank the original actor.
        assertEquals(Outcome.HIERARCHY_DENIED, service.undoRoleChange(peer, plot));
        assertEquals("member", plot.getRole(member));

        // The original actor may still undo their own change.
        assertEquals(Outcome.OK, service.undoRoleChange(steward, plot));
        assertNull(plot.getPlayerRoles().get(member));
    }

    @Test
    void undoOfALockedMemberIsDenied() {
        UUID member = UUID.randomUUID();
        assertEquals(Outcome.OK, service.setRole(owner, plot, member, "member"));
        plot.lockMember(member);
        plot.removeRole(member, true); // force-remove so history says member -> null
        // Force a removal entry in history by clearing the lock state first:
        plot.unlockMember(member);
        plot.getPlayerRoles().remove(member);
        // Re-create the history row: tag it and record removal through the service
        service.removeRole(owner, plot, member);
        plot.setRole(member, "member"); // member again, still unlocked
        plot.lockMember(member);        // locked before the undo fires

        assertEquals(Outcome.HIERARCHY_DENIED, service.undoRoleChange(owner, plot));
        assertEquals("member", plot.getRole(member));
    }

    @Test
    void cancelledRoleChangeEventBlocksTheUndo() {
        UUID member = UUID.randomUUID();
        assertEquals(Outcome.OK, service.setRole(owner, plot, member, "member"));

        PluginManager pm = mock(PluginManager.class);
        doAnswer(inv -> {
            Event e = inv.getArgument(0);
            ((Cancellable) e).setCancelled(true);
            return null;
        }).when(pm).callEvent(any(Event.class));
        Server server = mock(Server.class);
        when(server.getPluginManager()).thenReturn(pm);
        bukkit.when(Bukkit::getServer).thenReturn(server);
        bukkit.when(Bukkit::getPluginManager).thenReturn(pm);

        assertEquals(Outcome.NO_CHANGE, service.undoRoleChange(owner, plot));
        assertEquals("member", plot.getRole(member), "a vetoed replay must not apply");
    }

    /** Recurrence: every public role-mutating method enforces the hierarchy. */
    @ParameterizedTest
    @ValueSource(strings = {"setRole", "removeRole", "setMemberLocked", "undoRoleChange"})
    void lowRankedEditorCannotMutateHigherRankedMember(String method) {
        UUID coOwner = UUID.randomUUID();
        plot.setRole(coOwner, "member", true);
        plot.dropRoleChange(plot.peekLastRoleChange());
        // Present them as an already-higher-ranked member the steward may not touch.
        plot.getPlayerRoles().put(coOwner, "co_owner");

        Outcome outcome = switch (method) {
            case "setRole" -> service.setRole(steward, plot, coOwner, "member");
            case "removeRole" -> service.removeRole(steward, plot, coOwner);
            case "setMemberLocked" -> service.setMemberLocked(steward, plot, coOwner, "Co", true);
            case "undoRoleChange" -> {
                plot.getPlayerRoles().put(coOwner, "member");
                service.setRole(owner, plot, coOwner, "co_owner"); // history: owner promoted them
                plot.unlockMember(coOwner);
                yield service.undoRoleChange(steward, plot);
            }
            default -> throw new IllegalArgumentException(method);
        };
        assertEquals(Outcome.HIERARCHY_DENIED, outcome, method + " skipped the hierarchy check");
        assertEquals("co_owner", plot.getRole(coOwner));
    }

    @Test
    void memberRankCannotUndoAtAll() {
        UUID member = UUID.randomUUID();
        plot.setRole(member, "member", true);
        plot.dropRoleChange(plot.peekLastRoleChange());
        assertEquals(Outcome.OK, service.setRole(owner, plot, member, "co_owner"));
        plot.unlockMember(member);

        assertEquals(Outcome.NO_PERMISSION, service.undoRoleChange(player(member), plot));
    }

    @Test
    void setMemberLockedCannotTouchAHigherRankedMember() {
        UUID coOwner = UUID.randomUUID();
        plot.setRole(coOwner, "co_owner", true);
        plot.unlockMember(coOwner);
        assertEquals(Outcome.HIERARCHY_DENIED,
                service.setMemberLocked(steward, plot, coOwner, "Co", true));
        assertFalse(plot.isMemberLocked(coOwner));
    }
}
