package com.aegisguard.groups;

import com.aegisguard.AegisGuard;
import com.aegisguard.network.NetworkChatService;
import com.aegisguard.network.NetworkService;
import com.aegisguard.scheduler.AegisScheduler;
import com.aegisguard.util.ConsoleMessages;
import com.destroystokyo.paper.profile.PlayerProfile;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.profile.PlayerTextures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.lang.reflect.Field;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Behavioral coverage for party membership: remote mirrors, the size cap,
 * offline roster changes, and per-member cache cleanup.
 */
class PartyServiceTest {

    private static final int[] EMPTY_CACHES = {0, 0, 0, 0, 0, 0};

    @TempDir
    Path temp;

    @Test
    void remoteRosterLeaderAlreadyInAnotherLocalPartyIsNotDoubleBooked() {
        Fixture fixture = new Fixture(temp.resolve("double"));
        UUID leaderId = UUID.randomUUID();
        UUID memberId = UUID.randomUUID();
        Player leader = player(leaderId, "Leader");
        Party local = fixture.service.createParty(leader, "Home");
        UUID remoteId = UUID.randomUUID();

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenAnswer(invocation -> {
                UUID id = invocation.getArgument(0);
                return leaderId.equals(id) ? leader : null;
            });
            fixture.service.applyRemoteRoster(roster(remoteId, leaderId, "Away",
                    leaderId + "~Leader~1," + memberId + "~Member~0"));
        }

        Party mirror = fixture.service.partyById(remoteId);
        assertNotNull(mirror);
        assertFalse(mirror.isMember(leaderId));
        assertTrue(mirror.isMember(memberId));
        assertEquals(memberId, mirror.getLeaderId());
        assertSame(local, fixture.service.partyOf(leaderId));
        assertSame(mirror, fixture.service.partyOf(memberId));
        assertTrue(local.isMember(leaderId));
        assertFalse(local.isMember(memberId));

        NetworkService network = mock(NetworkService.class);
        NetworkChatService chat = mock(NetworkChatService.class);
        when(network.isNetworked()).thenReturn(true);
        when(network.serverName()).thenReturn("hub");
        when(fixture.plugin.network()).thenReturn(network);
        when(fixture.plugin.networkChat()).thenReturn(chat);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
            fixture.service.publishRoster(mirror);
        }
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> published = ArgumentCaptor.forClass(Map.class);
        verify(chat).publishParty(published.capture());
        String members = published.getValue().get("members");
        assertTrue(members.contains(memberId.toString()));
        assertFalse(members.contains(leaderId.toString()));
    }

    @Test
    void remoteRosterWithNoAcceptableMembersCreatesNoMirror() {
        Fixture fixture = new Fixture(temp.resolve("none"));
        UUID leaderId = UUID.randomUUID();
        UUID otherId = UUID.randomUUID();
        Player leader = player(leaderId, "Leader");
        Player other = player(otherId, "Other");
        Party home = fixture.service.createParty(leader, "Home");
        Party elsewhere = fixture.service.createParty(other, "Elsewhere");
        UUID remoteId = UUID.randomUUID();

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenAnswer(invocation -> {
                UUID id = invocation.getArgument(0);
                if (leaderId.equals(id)) return leader;
                if (otherId.equals(id)) return other;
                return null;
            });
            fixture.service.applyRemoteRoster(roster(remoteId, leaderId, "Away",
                    leaderId + "~Leader~1," + otherId + "~Other~1"));
        }

        assertNull(fixture.service.partyById(remoteId));
        assertSame(home, fixture.service.partyOf(leaderId));
        assertSame(elsewhere, fixture.service.partyOf(otherId));
        assertTrue(home.isMember(leaderId));
        assertFalse(home.isMember(otherId));
    }

    @Test
    void concurrentAcceptsNeverExceedMaxSize() throws Exception {
        Fixture fixture = new Fixture(temp.resolve("cap"));
        fixture.config.set("party.max_size", 3);
        for (int round = 0; round < 15; round++) {
            Player leader = player(UUID.randomUUID(), "Lead" + round);
            Party party = fixture.service.createParty(leader, "Raid" + round);
            List<Player> invitees = new ArrayList<>();
            long expiry = System.currentTimeMillis() + 60_000L;
            for (int i = 0; i < 10; i++) {
                Player invitee = player(UUID.randomUUID(), "P" + round + "-" + i);
                invitees.add(invitee);
                party.invite(invitee.getUniqueId(), expiry);
            }
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(invitees.size());
            AtomicInteger joined = new AtomicInteger();
            AtomicInteger full = new AtomicInteger();
            for (Player invitee : invitees) {
                Thread thread = new Thread(() -> {
                    try {
                        assertTrue(start.await(5, TimeUnit.SECONDS));
                        PartyService.JoinResult result = fixture.service.join(invitee);
                        if (result == PartyService.JoinResult.JOINED) joined.incrementAndGet();
                        else if (result == PartyService.JoinResult.PARTY_FULL) full.incrementAndGet();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
                thread.start();
            }
            start.countDown();
            assertTrue(done.await(10, TimeUnit.SECONDS), "round " + round);
            long seated = invitees.stream().filter(p -> party.isMember(p.getUniqueId())).count();
            assertEquals(3, party.size(), "round " + round);
            assertEquals(2, seated, "round " + round);
            assertEquals(2, joined.get(), "round " + round);
            assertEquals(8, full.get(), "round " + round);
        }
    }

    @Test
    void samePlayerAcceptingTwoPartiesEndsInOne() throws Exception {
        Fixture fixture = new Fixture(temp.resolve("one"));
        for (int round = 0; round < 40; round++) {
            Player leaderA = player(UUID.randomUUID(), "A" + round);
            Player leaderB = player(UUID.randomUUID(), "B" + round);
            Player joiner = player(UUID.randomUUID(), "J" + round);
            Party partyA = fixture.service.createParty(leaderA, "A" + round);
            Party partyB = fixture.service.createParty(leaderB, "B" + round);
            long expiry = System.currentTimeMillis() + 60_000L;
            partyA.invite(joiner.getUniqueId(), expiry);
            partyB.invite(joiner.getUniqueId(), expiry);
            CountDownLatch start = new CountDownLatch(1);
            PartyService.JoinResult[] results = new PartyService.JoinResult[2];
            Thread first = new Thread(() -> {
                try {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    results[0] = fixture.service.join(joiner);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            Thread second = new Thread(() -> {
                try {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    results[1] = fixture.service.join(joiner);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            first.start();
            second.start();
            start.countDown();
            first.join(10_000);
            second.join(10_000);
            assertFalse(first.isAlive(), "round " + round);
            assertFalse(second.isAlive(), "round " + round);
            boolean inA = partyA.isMember(joiner.getUniqueId());
            boolean inB = partyB.isMember(joiner.getUniqueId());
            assertTrue(inA ^ inB, "round " + round + " inA=" + inA + " inB=" + inB);
            Party routed = fixture.service.partyOf(joiner.getUniqueId());
            assertSame(inA ? partyA : partyB, routed, "round " + round);
            int joined = 0;
            for (PartyService.JoinResult result : results) {
                if (result == PartyService.JoinResult.JOINED) joined++;
            }
            assertEquals(1, joined, "round " + round);
        }
    }

    @Test
    void kickAndPromoteWorkForOfflineMembers() {
        Fixture fixture = new Fixture(temp.resolve("offline"));
        Player leader = player(UUID.randomUUID(), "Leader");
        UUID kickId = UUID.randomUUID();
        UUID promoteId = UUID.randomUUID();
        Player kicked = player(kickId, "Kicked");
        Player promoted = player(promoteId, "Promoted");
        Party party = fixture.service.createParty(leader, "Crew");
        long expiry = System.currentTimeMillis() + 60_000L;
        party.invite(kickId, expiry);
        party.invite(promoteId, expiry);
        assertEquals(PartyService.JoinResult.JOINED, fixture.service.join(kicked));
        assertEquals(PartyService.JoinResult.JOINED, fixture.service.join(promoted));

        assertTrue(fixture.service.kick(leader, kickId));
        assertFalse(party.isMember(kickId));
        assertNull(fixture.service.partyOf(kickId));

        assertTrue(fixture.service.promote(leader, promoteId));
        assertEquals(promoteId, party.getLeaderId());
        assertTrue(party.isMember(promoteId));
        assertSame(party, fixture.service.partyOf(promoteId));
    }

    @Test
    void lastMemberLeavingPublishesEmptyRoster() {
        Fixture fixture = new Fixture(temp.resolve("empty"));
        Player leader = player(UUID.randomUUID(), "Leader");
        Party party = fixture.service.createParty(leader, "Crew");
        NetworkService network = mock(NetworkService.class);
        NetworkChatService chat = mock(NetworkChatService.class);
        when(network.isNetworked()).thenReturn(true);
        when(network.serverName()).thenReturn("hub");
        when(fixture.plugin.network()).thenReturn(network);
        when(fixture.plugin.networkChat()).thenReturn(chat);

        Party left = fixture.service.removeMember(leader.getUniqueId());

        assertNotNull(left);
        assertTrue(left.isEmpty());
        assertNull(fixture.service.partyById(party.getPartyId()));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> published = ArgumentCaptor.forClass(Map.class);
        verify(chat).publishParty(published.capture());
        assertEquals(party.getPartyId().toString(), published.getValue().get("party"));
        assertEquals("", published.getValue().get("members"));
    }

    @Test
    void leaderLeavingPromotesNextMember() {
        Fixture fixture = new Fixture(temp.resolve("promote"));
        Player leader = player(UUID.randomUUID(), "Leader");
        UUID nextId = UUID.randomUUID();
        Player next = player(nextId, "Next");
        Party party = fixture.service.createParty(leader, "Crew");
        party.invite(nextId, System.currentTimeMillis() + 60_000L);
        assertEquals(PartyService.JoinResult.JOINED, fixture.service.join(next));

        fixture.service.removeMember(leader.getUniqueId());

        assertEquals(nextId, party.getLeaderId());
        assertTrue(party.isMember(nextId));
        assertFalse(party.isMember(leader.getUniqueId()));
        assertSame(party, fixture.service.partyOf(nextId));
        assertNull(fixture.service.partyOf(leader.getUniqueId()));
    }

    @Test
    void cachesAreEmptyAfterLeaveRemoteDropAndShutdown() throws Exception {
        Fixture leave = new Fixture(temp.resolve("leave"));
        Player leaveLeader = player(UUID.randomUUID(), "Leader");
        UUID leaveId = UUID.randomUUID();
        Player leaveMember = player(leaveId, "Member");
        Party leaveParty = leave.service.createParty(leaveLeader, "Crew");
        leaveParty.invite(leaveId, System.currentTimeMillis() + 60_000L);
        assertEquals(PartyService.JoinResult.JOINED, leave.service.join(leaveMember));
        seedCaches(leave.service, leaveMember);
        assertFalse(allZero(leave.service.cacheSizes()));
        leave.service.removeMember(leaveId);
        assertNull(leave.service.partyOf(leaveId));
        assertArrayEquals(EMPTY_CACHES, leave.service.cacheSizes());

        Fixture drop = new Fixture(temp.resolve("drop"));
        UUID dropLeaderId = UUID.randomUUID();
        UUID dropId = UUID.randomUUID();
        Player dropLeader = player(dropLeaderId, "Leader");
        Player dropMember = player(dropId, "Member");
        Party dropParty = drop.service.createParty(dropLeader, "Crew");
        dropParty.invite(dropId, System.currentTimeMillis() + 60_000L);
        assertEquals(PartyService.JoinResult.JOINED, drop.service.join(dropMember));
        seedCaches(drop.service, dropMember);
        assertEquals(1, drop.service.cacheSizes()[1]);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenAnswer(invocation -> {
                UUID id = invocation.getArgument(0);
                return dropLeaderId.equals(id) ? dropLeader : null;
            });
            drop.service.applyRemoteRoster(roster(dropParty.getPartyId(), dropLeaderId, "Crew",
                    dropLeaderId + "~Leader~1"));
        }
        assertFalse(dropParty.isMember(dropId));
        assertNull(drop.service.partyOf(dropId));
        assertArrayEquals(EMPTY_CACHES, drop.service.cacheSizes());

        Fixture stop = new Fixture(temp.resolve("stop"));
        Player stopLeader = player(UUID.randomUUID(), "Leader");
        stop.service.createParty(stopLeader, "Crew");
        seedCaches(stop.service, stopLeader);
        assertEquals(1, stop.service.cacheSizes()[1]);
        stop.service.shutdown();
        assertArrayEquals(EMPTY_CACHES, stop.service.cacheSizes());
    }

    private static void seedCaches(PartyService service, Player member) throws Exception {
        World world = mock(World.class);
        when(member.getLocation()).thenReturn(new Location(world, 4, 70, 4));
        when(member.getHealth()).thenReturn(16.0);
        when(member.getName()).thenReturn("Member");
        PlayerProfile profile = mock(PlayerProfile.class);
        PlayerTextures textures = mock(PlayerTextures.class);
        when(member.getPlayerProfile()).thenReturn(profile);
        when(profile.getTextures()).thenReturn(textures);
        when(textures.getSkin()).thenReturn(URI.create("https://textures.example/skin.png").toURL());
        service.captureMember(member);
        put(service, "lastInviteAt", member.getUniqueId(), 10L);
        put(service, "lastPingAt", member.getUniqueId(), 20L);
        assertNotNull(world);
    }

    private static void put(PartyService service, String field, UUID id, Object value) throws Exception {
        Field declared = PartyService.class.getDeclaredField(field);
        declared.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<UUID, Object> map = (Map<UUID, Object>) declared.get(service);
        map.put(id, value);
    }

    private static boolean allZero(int[] sizes) {
        for (int size : sizes) {
            if (size != 0) return false;
        }
        return true;
    }

    private static Map<String, String> roster(UUID partyId, UUID leaderId, String title, String members) {
        return Map.of(
                "party", partyId.toString(),
                "leader", leaderId.toString(),
                "title", title,
                "origin", "remote",
                "members", members);
    }

    private static Player player(UUID id, String name) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn(name);
        return player;
    }

    private static final class Fixture {
        final AegisGuard plugin;
        final YamlConfiguration config;
        final PartyService service;

        Fixture(Path dir) {
            plugin = mock(AegisGuard.class);
            config = new YamlConfiguration();
            config.set("party.enabled", true);
            config.set("party.max_size", 8);
            config.set("party.network_sync", true);
            when(plugin.getConfig()).thenReturn(config);
            when(plugin.getDataFolder()).thenReturn(dir.toFile());
            when(plugin.scheduler()).thenReturn(mock(AegisScheduler.class));
            when(plugin.console()).thenReturn(mock(ConsoleMessages.class));
            service = new PartyService(plugin);
        }
    }
}
