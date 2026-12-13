package com.aegisguard.protection;

import com.aegisguard.AegisGuard;
import com.aegisguard.config.AGConfig;
import com.aegisguard.data.Plot;
import com.aegisguard.flags.TriState;
import com.aegisguard.guestpass.GuestPass;
import com.aegisguard.guestpass.GuestPassPreset;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.io.File;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * #213 — the Doors / Redstone / Decor / Interactables wards hold their own
 * tokens. The visitor role's plain INTERACT opens them only for players the
 * owner actually trusted, or when {@code protection.wards.visitor_interact_counts}
 * opts back in. Runs against the shipped {@code config.yml}, same as the probe.
 */
class WardTokenTest {

    private AegisGuard plugin;
    private YamlConfiguration config;
    private MockedStatic<Bukkit> bukkit;
    private World world;
    private Plot plot;
    private UUID owner;
    private UUID visitor;
    private UUID member;
    private Location inside;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        AGConfig cfg = mock(AGConfig.class);
        config = YamlConfiguration.loadConfiguration(
                new File("src/main/resources/config.yml"));
        when(cfg.raw()).thenReturn(config);
        when(plugin.cfg()).thenReturn(cfg);
        when(plugin.getConfig()).thenReturn(config);

        owner = UUID.randomUUID();
        visitor = UUID.randomUUID();
        member = UUID.randomUUID();
        plot = new Plot(UUID.randomUUID(), owner, "Owner", "world", 0, 0, 16, 16);
        plot.setRole(member, "member");
        world = mock(World.class);
        inside = new Location(world, 8, 64, 8);

        Player ownerPlayer = player(owner);
        Player visitorPlayer = player(visitor);
        Player memberPlayer = player(member);
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(() -> Bukkit.getPlayer(owner)).thenReturn(ownerPlayer);
        bukkit.when(() -> Bukkit.getPlayer(visitor)).thenReturn(visitorPlayer);
        bukkit.when(() -> Bukkit.getPlayer(member)).thenReturn(memberPlayer);
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    private Player player(UUID id) {
        Player p = mock(Player.class);
        when(p.getUniqueId()).thenReturn(id);
        return p;
    }

    private boolean ward(UUID who, String token) {
        Player p = player(who);
        return plot.canUseWard(p, inside, plugin, token);
    }

    @Test
    void visitorIsDeniedEveryWardToken() {
        assertFalse(ward(visitor, "DOORS"));
        assertFalse(ward(visitor, "REDSTONE"));
        assertFalse(ward(visitor, "DECOR"));
        assertFalse(ward(visitor, "INTERACTABLES"));
    }

    @Test
    void memberWithInteractIsAllowedEveryWard() {
        assertTrue(ward(member, "DOORS"));
        assertTrue(ward(member, "REDSTONE"));
        assertTrue(ward(member, "DECOR"));
        assertTrue(ward(member, "INTERACTABLES"));
    }

    @Test
    void guestPassWithInteractCountsAsTrusted() {
        UUID guest = UUID.randomUUID();
        Player guestPlayer = player(guest);
        bukkit.when(() -> Bukkit.getPlayer(guest)).thenReturn(guestPlayer);
        plot.addGuestPass(GuestPass.issue(guest, "Guest", GuestPassPreset.VISITOR,
                owner, "Owner", 60_000L));

        assertTrue(ward(guest, "DOORS"));
        assertTrue(ward(guest, "DECOR"));
    }

    @Test
    void renterCountsAsTrusted() {
        UUID renter = UUID.randomUUID();
        Player renterPlayer = player(renter);
        bukkit.when(() -> Bukkit.getPlayer(renter)).thenReturn(renterPlayer);
        plot.setRenter(renter, System.currentTimeMillis() + 60_000L);

        assertTrue(ward(renter, "DOORS"));
        assertTrue(ward(renter, "REDSTONE"));
    }

    @Test
    void roleFlagDenyOnDecorBeatsMemberInteract() {
        plot.setRoleFlagState("member", "decor", TriState.DENY);

        assertFalse(ward(member, "DECOR"), "role-flag DENY must beat INTERACT implication");
        assertTrue(ward(member, "DOORS"), "unrelated wards stay open to the member");
    }

    @Test
    void roleFlagAllowOnDoorsOpensTheWardForVisitors() {
        plot.setRoleFlagState("visitor", "doors", TriState.ALLOW);

        assertTrue(ward(visitor, "DOORS"));
        assertFalse(ward(visitor, "DECOR"), "other wards stay closed");
    }

    @Test
    void visitorInteractCountsConfigRestoresLegacyAccess() {
        config.set("protection.wards.visitor_interact_counts", true);

        assertTrue(ward(visitor, "DOORS"));
        assertTrue(ward(visitor, "REDSTONE"));
        assertTrue(ward(visitor, "DECOR"));
        assertTrue(ward(visitor, "INTERACTABLES"));
    }

    @Test
    void visitorsListedTokenStillWorksWhenWardTokenConfigured() {
        // Owners opting visitors in per-token must win without the legacy switch.
        config.set("roles.visitor.permissions",
                java.util.List.of("INTERACT", "DOORS"));

        assertTrue(ward(visitor, "DOORS"));
        assertFalse(ward(visitor, "REDSTONE"));
    }

    @Test
    void fullLockdownDeniesMemberRedstoneButNotDoors() {
        plot.setLockdown(true, owner, "Owner");

        assertFalse(ward(member, "REDSTONE"), "REDSTONE is in the lockdown-restricted list");
        assertTrue(ward(member, "DOORS"), "DOORS is not lockdown-restricted for members");
        assertFalse(ward(visitor, "DOORS"));
    }

    @Test
    void ownerAndBannedBehaveUnchanged() {
        assertTrue(ward(owner, "DOORS"));
        plot.addBan(visitor);
        assertFalse(ward(visitor, "DOORS"));
    }
}
