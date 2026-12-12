package com.aegisguard.groups;

import com.aegisguard.AegisGuard;
import com.aegisguard.gui.GUIManager;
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
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.map.MapCanvas;
import org.bukkit.map.MapView;
import org.bukkit.profile.PlayerTextures;
import org.bukkit.scoreboard.Scoreboard;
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
import java.util.Set;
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
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Behavioral coverage for party membership: remote mirrors, the size cap,
 * offline roster changes, tracker HUD, and per-member cache cleanup.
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

    @Test
    void offlineMemberProducesNoTrackerEntry() {
        Fixture fixture = new Fixture(temp.resolve("hud-off"));
        Player ada = player(UUID.randomUUID(), "Ada");
        UUID beaId = UUID.randomUUID();
        Player bea = player(beaId, "Bea");
        Party party = grouped(fixture, ada, bea);
        World world = mock(World.class);
        captureAt(fixture.service, ada, world, 0, 64, 0);
        captureAt(fixture.service, bea, world, 0, 64, 120);
        assertNotNull(fixture.service.positionOf(beaId));

        fixture.service.onQuit(quitEvent(bea));

        assertNull(fixture.service.positionOf(beaId));
        assertNull(fixture.service.healthOf(beaId));
        assertTrue(party.isMember(beaId));
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            playersOnline(bukkit, ada);
            assertNull(fixture.service.trackerHud(party, ada));
        }
    }

    @Test
    void onlineMemberStillShowsInTracker() {
        Fixture fixture = new Fixture(temp.resolve("hud-on"));
        Player ada = player(UUID.randomUUID(), "Ada");
        Player bea = player(UUID.randomUUID(), "Bea");
        Party party = grouped(fixture, ada, bea);
        World world = mock(World.class);
        captureAt(fixture.service, ada, world, 0, 64, 0);
        captureAt(fixture.service, bea, world, 0, 64, 120);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            playersOnline(bukkit, ada, bea);
            String hud = fixture.service.trackerHud(party, ada);
            assertNotNull(hud);
            assertTrue(hud.contains("Bea"), hud);
            assertFalse(hud.contains("Ada"), hud);
        }
    }

    @Test
    void quitKeepsNameButDropsPosition() throws Exception {
        Fixture fixture = new Fixture(temp.resolve("hud-name"));
        Player ada = player(UUID.randomUUID(), "Ada");
        UUID beaId = UUID.randomUUID();
        Player bea = player(beaId, "Bea");
        Party party = grouped(fixture, ada, bea);
        stubSkin(bea);
        World world = mock(World.class);
        captureAt(fixture.service, bea, world, 3, 70, 9);
        put(fixture.service, "lastInviteAt", beaId, 10L);
        put(fixture.service, "lastPingAt", beaId, 20L);
        assertEquals("Bea", fixture.service.displayName(beaId));
        assertArrayEquals(new int[] {1, 1, 1, 1, 1, 1}, fixture.service.cacheSizes());

        fixture.service.onQuit(quitEvent(bea));

        assertEquals("Bea", fixture.service.displayName(beaId));
        assertEquals("Bea", fixture.service.nameOf(beaId));
        assertNotNull(fixture.service.skinUrlOf(beaId));
        assertNull(fixture.service.positionOf(beaId));
        assertNull(fixture.service.healthOf(beaId));
        assertArrayEquals(new int[] {1, 1, 0, 0, 1, 0}, fixture.service.cacheSizes());
        assertTrue(party.isMember(beaId));
        assertSame(party, fixture.service.partyOf(beaId));
    }

    @Test
    void offlineMemberWithStalePositionProducesNoTrackerEntry() {
        Fixture fixture = new Fixture(temp.resolve("hud-stale"));
        Player ada = player(UUID.randomUUID(), "Ada");
        UUID beaId = UUID.randomUUID();
        Player bea = player(beaId, "Bea");
        Party party = grouped(fixture, ada, bea);
        World world = mock(World.class);
        captureAt(fixture.service, ada, world, 0, 64, 0);
        captureAt(fixture.service, bea, world, 10, 64, 10);
        assertNotNull(fixture.service.positionOf(beaId));

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            playersOnline(bukkit, ada);
            assertNull(fixture.service.trackerHud(party, ada));
        }
        assertNotNull(fixture.service.positionOf(beaId));
    }

    @Test
    void offlineMemberIsNotDrawnOnThePartyMap() {
        Fixture fixture = new Fixture(temp.resolve("map-off"));
        when(fixture.plugin.getLogger()).thenReturn(java.util.logging.Logger.getLogger("party-map-test"));
        Player ada = player(UUID.randomUUID(), "Ada");
        UUID beaId = UUID.randomUUID();
        Player bea = player(beaId, "Bea");
        grouped(fixture, ada, bea);
        World world = mock(World.class);
        captureAt(fixture.service, ada, world, 0, 64, 0);
        captureAt(fixture.service, bea, world, 40, 64, 40);
        MapView view = mock(MapView.class);
        when(view.getScale()).thenReturn(MapView.Scale.NORMAL);
        when(view.getCenterX()).thenReturn(0);
        when(view.getCenterZ()).thenReturn(0);
        MapCanvas canvas = mock(MapCanvas.class);
        PartyMapRenderer renderer = new PartyMapRenderer(fixture.plugin, fixture.service);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            playersOnline(bukkit, ada);
            renderer.render(view, canvas, ada);
        } finally {
            renderer.close();
        }
        verify(canvas, times(1)).drawImage(anyInt(), anyInt(), any());
    }

    @Test
    void quitDropsPerViewerSessionMaps() throws Exception {
        Fixture fixture = new Fixture(temp.resolve("session"));
        fixture.config.set("party.sidebar.enabled", false);
        when(fixture.plugin.getName()).thenReturn("aegisguard");
        Player ada = player(UUID.randomUUID(), "Ada");
        UUID beaId = UUID.randomUUID();
        Player bea = player(beaId, "Bea");
        grouped(fixture, ada, bea);
        PartySidebarService sidebar = new PartySidebarService(fixture.plugin, fixture.service);
        fixture.service.setSidebar(sidebar);
        @SuppressWarnings("unchecked")
        Map<UUID, Scoreboard> boards = (Map<UUID, Scoreboard>) field(sidebar, "ourBoards");
        @SuppressWarnings("unchecked")
        Map<UUID, Scoreboard> previous = (Map<UUID, Scoreboard>) field(sidebar, "previousBoards");
        @SuppressWarnings("unchecked")
        Set<UUID> hidden = (Set<UUID>) field(sidebar, "hidden");
        boards.put(beaId, mock(Scoreboard.class));
        previous.put(beaId, mock(Scoreboard.class));
        hidden.add(beaId);

        PartyMapService maps = new PartyMapService(fixture.plugin, fixture.service);
        try {
            @SuppressWarnings("unchecked")
            Map<UUID, Integer> mapIds = (Map<UUID, Integer>) field(maps, "mapIds");
            @SuppressWarnings("unchecked")
            com.aegisguard.util.CooldownMap<UUID> lastMapAt =
                    (com.aegisguard.util.CooldownMap<UUID>) field(maps, "lastMapAt");
            mapIds.put(beaId, 7);
            lastMapAt.entries().put(beaId, 11L);

            PlayerQuitEvent quit = quitEvent(bea);
            fixture.service.onQuit(quit);
            maps.onQuit(quit);

            assertFalse(boards.containsKey(beaId));
            assertFalse(previous.containsKey(beaId));
            assertTrue(hidden.contains(beaId));
            assertFalse(mapIds.containsKey(beaId));
            assertFalse(lastMapAt.entries().containsKey(beaId));
        } finally {
            maps.shutdown();
        }
    }

    // ------------------------------------------------------------------
    // #135 — behavioral replacements for PartyFoliaSafetyContractTest and
    // PartyRadarContractTest (source-text greps). Roster atomic save and
    // corrupt-file quarantine are covered by PartyRosterStoreTest.
    // ------------------------------------------------------------------

    @Test
    void inviteNotifiesTargetThroughTheRecipientScheduler() {
        Fixture fixture = new Fixture(temp.resolve("invite-dispatch"));
        AegisScheduler scheduler = com.aegisguard.testkit.ImmediateScheduler.immediate();
        when(fixture.plugin.scheduler()).thenReturn(scheduler);
        when(fixture.plugin.parties()).thenReturn(fixture.service);
        Player leader = player(UUID.randomUUID(), "Leader");
        Player target = player(UUID.randomUUID(), "Invitee");
        when(target.isOnline()).thenReturn(true);
        fixture.service.createParty(leader, "Crew");
        PartyCommands commands = new PartyCommands(fixture.plugin);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayer("Invitee")).thenReturn(target);
            commands.handleParty(leader, new String[] {"party", "invite", "Invitee"});
        }

        verify(scheduler).runEntity(eq(target), any(Runnable.class), any(Runnable.class));
        verify(target).sendMessage(org.mockito.ArgumentMatchers.contains("invited you to their party"));
    }

    /**
     * Every member-facing notice in {@link PartyCommands} must reach the
     * member through {@code sendMember}'s entity-thread dispatch — a direct
     * {@code sendKey(member, ...)} would read/write that member's state on the
     * sender's thread, which Folia forbids. The queued scheduler makes the
     * routing observable: a wrongly-direct send would fire {@code sendMessage}
     * before {@code drain()}, a dispatched one only lands after it.
     */
    @Test
    void memberNoticesOnlyArriveViaEntityDispatch() {
        Fixture fixture = new Fixture(temp.resolve("notify-paths"));
        com.aegisguard.testkit.ImmediateScheduler.Queued queued =
                com.aegisguard.testkit.ImmediateScheduler.queued();
        AegisScheduler scheduler = queued.scheduler();
        when(fixture.plugin.scheduler()).thenReturn(scheduler);
        when(fixture.plugin.parties()).thenReturn(fixture.service);
        PartyCommands commands = new PartyCommands(fixture.plugin);
        Player ada = player(UUID.randomUUID(), "Ada");
        Player bea = player(UUID.randomUUID(), "Bea");
        Player cay = player(UUID.randomUUID(), "Cay");
        Party party = fixture.service.createParty(ada, "Crew");
        long expiry = System.currentTimeMillis() + 60_000L;
        party.invite(bea.getUniqueId(), expiry);
        party.invite(cay.getUniqueId(), expiry);
        assertEquals(PartyService.JoinResult.JOINED, fixture.service.join(cay));
        World world = mock(World.class);
        captureAt(fixture.service, ada, world, 0, 64, 0);
        captureAt(fixture.service, bea, world, 10, 64, 10);
        captureAt(fixture.service, cay, world, 20, 64, 20);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            playersOnline(bukkit, ada, bea, cay);

            // join — the roster hears about the new member on their own threads
            org.mockito.Mockito.clearInvocations(scheduler, ada, bea, cay);
            commands.handleParty(bea, new String[] {"party", "accept"});
            verify(ada, never()).sendMessage(org.mockito.ArgumentMatchers.anyString());
            verify(cay, never()).sendMessage(org.mockito.ArgumentMatchers.anyString());
            verify(scheduler).runEntity(eq(ada), any(Runnable.class), any(Runnable.class));
            verify(scheduler).runEntity(eq(cay), any(Runnable.class), any(Runnable.class));
            queued.drain();
            verify(ada).sendMessage(org.mockito.ArgumentMatchers.contains("joined the party"));
            verify(cay).sendMessage(org.mockito.ArgumentMatchers.contains("joined the party"));

            // ping — the pinger hears it directly; members get it dispatched
            org.mockito.Mockito.clearInvocations(scheduler, ada, bea, cay);
            commands.handleParty(bea, new String[] {"party", "ping"});
            verify(bea).sendMessage(org.mockito.ArgumentMatchers.contains("marked a spot"));
            verify(ada, never()).sendMessage(org.mockito.ArgumentMatchers.anyString());
            verify(cay, never()).sendMessage(org.mockito.ArgumentMatchers.anyString());
            verify(scheduler).runEntity(eq(ada), any(Runnable.class), any(Runnable.class));
            verify(scheduler).runEntity(eq(cay), any(Runnable.class), any(Runnable.class));
            queued.drain();
            verify(ada).sendMessage(org.mockito.ArgumentMatchers.contains("marked a spot"));
            verify(cay).sendMessage(org.mockito.ArgumentMatchers.contains("marked a spot"));

            // rally — the leader's summon reaches members via their schedulers
            org.mockito.Mockito.clearInvocations(scheduler, ada, bea, cay);
            commands.handleParty(ada, new String[] {"party", "rally"});
            verify(ada).sendMessage(org.mockito.ArgumentMatchers.contains("Rally point set"));
            verify(bea, never()).sendMessage(org.mockito.ArgumentMatchers.anyString());
            verify(scheduler).runEntity(eq(bea), any(Runnable.class), any(Runnable.class));
            verify(scheduler).runEntity(eq(cay), any(Runnable.class), any(Runnable.class));
            queued.drain();
            verify(bea).sendMessage(org.mockito.ArgumentMatchers.contains("called a rally"));

            // leave — remaining members are told on their own threads
            org.mockito.Mockito.clearInvocations(scheduler, ada, bea, cay);
            commands.handleParty(bea, new String[] {"party", "leave"});
            verify(bea).sendMessage(org.mockito.ArgumentMatchers.contains("left the party"));
            verify(ada, never()).sendMessage(org.mockito.ArgumentMatchers.anyString());
            verify(scheduler).runEntity(eq(ada), any(Runnable.class), any(Runnable.class));
            verify(scheduler).runEntity(eq(cay), any(Runnable.class), any(Runnable.class));
            queued.drain();
            verify(ada).sendMessage(org.mockito.ArgumentMatchers.contains("left the party"));
            verify(cay).sendMessage(org.mockito.ArgumentMatchers.contains("left the party"));

            // disband — every member except the leader is dispatched the news
            org.mockito.Mockito.clearInvocations(scheduler, ada, bea, cay);
            commands.handleParty(ada, new String[] {"party", "disband"});
            verify(ada).sendMessage(org.mockito.ArgumentMatchers.contains("disbanded"));
            verify(cay, never()).sendMessage(org.mockito.ArgumentMatchers.anyString());
            verify(scheduler).runEntity(eq(cay), any(Runnable.class), any(Runnable.class));
            queued.drain();
            verify(cay).sendMessage(org.mockito.ArgumentMatchers.contains("disbanded"));
        }
    }

    @Test
    void sidebarAndTrackerReadCapturedSnapshotsNeverTheLiveEntity() {
        Fixture fixture = new Fixture(temp.resolve("snapshot-only"));
        Player ada = player(UUID.randomUUID(), "Ada");
        UUID beaId = UUID.randomUUID();
        Player bea = player(beaId, "Bea");
        Party party = grouped(fixture, ada, bea);
        World world = mock(World.class);
        captureAt(fixture.service, ada, world, 0, 64, 0);
        captureAt(fixture.service, bea, world, 10, 64, 10);
        assertEquals("Bea", fixture.service.displayName(beaId));

        org.mockito.Mockito.clearInvocations(bea);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            playersOnline(bukkit, ada, bea);
            assertNotNull(fixture.service.trackerHud(party, ada));
        }

        verify(bea, never()).getHealth();
        verify(bea, never()).getLocation();
        verify(bea, never()).getPlayerProfile();
    }

    @Test
    void memberWithoutSkinStillRendersOnThePartyMap() {
        Fixture fixture = new Fixture(temp.resolve("map-fallback"));
        when(fixture.plugin.getLogger()).thenReturn(java.util.logging.Logger.getLogger("party-map-test"));
        Player ada = player(UUID.randomUUID(), "Ada");
        UUID beaId = UUID.randomUUID();
        Player bea = player(beaId, "Bea");
        grouped(fixture, ada, bea);
        World world = mock(World.class);
        captureAt(fixture.service, ada, world, 0, 64, 0);
        // capture bea with a position but no skin — the fallback icon must draw
        captureAt(fixture.service, bea, world, 40, 64, 40);
        MapView view = mock(MapView.class);
        when(view.getScale()).thenReturn(MapView.Scale.NORMAL);
        when(view.getCenterX()).thenReturn(0);
        when(view.getCenterZ()).thenReturn(0);
        MapCanvas canvas = mock(MapCanvas.class);
        PartyMapRenderer renderer = new PartyMapRenderer(fixture.plugin, fixture.service);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            playersOnline(bukkit, ada, bea);
            renderer.render(view, canvas, ada);
        } finally {
            renderer.close();
        }
        verify(canvas, org.mockito.Mockito.atLeast(2)).drawImage(anyInt(), anyInt(), any());
    }

    @Test
    void failedFaceFetchBacksOffInsteadOfRetryingPerFrame() throws Exception {
        Fixture fixture = new Fixture(temp.resolve("face-backoff"));
        when(fixture.plugin.getLogger()).thenReturn(java.util.logging.Logger.getLogger("party-map-test"));
        AegisScheduler scheduler = com.aegisguard.testkit.ImmediateScheduler.immediate();
        when(fixture.plugin.scheduler()).thenReturn(scheduler);
        Player ada = player(UUID.randomUUID(), "Ada");
        UUID beaId = UUID.randomUUID();
        Player bea = player(beaId, "Bea");
        grouped(fixture, ada, bea);
        World world = mock(World.class);
        captureAt(fixture.service, ada, world, 0, 64, 0);
        // no skin stubbed — skinUrlOf returns null, so the fetch fails fast
        captureAt(fixture.service, bea, world, 40, 64, 40);
        // ignore saveAsync dispatches from party setup; only the face fetch counts
        org.mockito.Mockito.clearInvocations(scheduler);
        MapView view = mock(MapView.class);
        when(view.getScale()).thenReturn(MapView.Scale.NORMAL);
        when(view.getCenterX()).thenReturn(0);
        when(view.getCenterZ()).thenReturn(0);
        MapCanvas canvas = mock(MapCanvas.class);
        PartyMapRenderer renderer = new PartyMapRenderer(fixture.plugin, fixture.service);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            playersOnline(bukkit, ada, bea);
            renderer.render(view, canvas, ada);
            renderer.render(view, canvas, ada);
            // close() wipes the caches — assert before it runs
            verify(scheduler, times(1)).runAsync(any(Runnable.class));
            @SuppressWarnings("unchecked")
            com.aegisguard.util.CooldownMap<UUID> retryAt =
                    (com.aegisguard.util.CooldownMap<UUID>) field(renderer, "faceRetryAt");
            assertTrue(retryAt.isCooling(beaId), "a failed fetch must back off, not retry per frame");
        } finally {
            renderer.close();
        }
    }

    @Test
    void rendererNeverReadsLiveMemberProfiles() {
        Fixture fixture = new Fixture(temp.resolve("no-live-profile"));
        when(fixture.plugin.getLogger()).thenReturn(java.util.logging.Logger.getLogger("party-map-test"));
        Player ada = player(UUID.randomUUID(), "Ada");
        Player bea = player(UUID.randomUUID(), "Bea");
        grouped(fixture, ada, bea);
        World world = mock(World.class);
        captureAt(fixture.service, ada, world, 0, 64, 0);
        captureAt(fixture.service, bea, world, 40, 64, 40);
        // captureMember legitimately reads the profile once, on the entity
        // thread; only the render pass must never touch the live entity
        org.mockito.Mockito.clearInvocations(bea);
        MapView view = mock(MapView.class);
        when(view.getScale()).thenReturn(MapView.Scale.NORMAL);
        when(view.getCenterX()).thenReturn(0);
        when(view.getCenterZ()).thenReturn(0);
        MapCanvas canvas = mock(MapCanvas.class);
        PartyMapRenderer renderer = new PartyMapRenderer(fixture.plugin, fixture.service);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            playersOnline(bukkit, ada, bea);
            renderer.render(view, canvas, ada);
        } finally {
            renderer.close();
        }
        verify(bea, never()).getPlayerProfile();
    }

    @Test
    void configDocumentsHealthCaptureOnTheOwnRegionThread() throws Exception {
        // resource lint (allowed): the config comment must not claim health is
        // a safe cross-region read — it is captured on the member's own thread.
        String config = java.nio.file.Files.readString(
                java.nio.file.Path.of("src/main/resources/config.yml"));
        assertFalse(config.contains("health names still work"));
        assertTrue(config.contains("own region thread"));
    }


    /**
     * #189: a party with no custom name must render its default title in the
     * viewing player's language and must never be persisted into the party data.
     */
    @Test
    void defaultPartyTitleRendersInEachViewersLanguage() {
        Fixture fixture = new Fixture(temp.resolve("i18n-title"));
        Player englishViewer = player(UUID.randomUUID(), "Leader");
        Player frenchViewer = player(UUID.randomUUID(), "Frenchie");
        Party party = fixture.service.createParty(englishViewer, null);
        assertNotNull(party);
        assertNull(party.getName());
        // Both viewers must be members — viewFor returns null for outsiders.
        party.invite(frenchViewer.getUniqueId(), System.currentTimeMillis() + 60_000L);
        assertEquals(PartyService.JoinResult.JOINED, fixture.service.join(frenchViewer));

        // GUIManager's static init touches Bukkit.getItemFactory() — hold a
        // static Bukkit mock open while the class is instrumented.
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getItemFactory)
                    .thenReturn(mock(org.bukkit.inventory.ItemFactory.class));
            org.bukkit.OfflinePlayer offline = mock(org.bukkit.OfflinePlayer.class);
            when(offline.getName()).thenReturn("Leader");
            bukkit.when(() -> Bukkit.getOfflinePlayer(englishViewer.getUniqueId()))
                    .thenReturn(offline);
            GUIManager gui = mock(GUIManager.class);
            when(gui.tr(any(Player.class), eq("party_default_name"), anyString(), anyMap()))
                    .thenAnswer(invocation -> {
                        Map<String, String> vars = invocation.getArgument(3);
                        return invocation.getArgument(0) == frenchViewer
                                ? "Groupe de " + vars.get("PLAYER")
                                : vars.get("PLAYER") + "'s Party";
                    });
            when(fixture.plugin.gui()).thenReturn(gui);

            assertEquals("Groupe de Leader", fixture.service.viewFor(frenchViewer).title());
            assertEquals("Leader's Party", fixture.service.viewFor(englishViewer).title());
        }
        assertNull(party.getName());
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
        Object holder = declared.get(service);
        if (holder instanceof Map<?, ?> map) {
            @SuppressWarnings("unchecked")
            Map<UUID, Object> writable = (Map<UUID, Object>) map;
            writable.put(id, value);
        } else if (holder instanceof com.aegisguard.util.CooldownMap<?> cooldowns) {
            @SuppressWarnings("unchecked")
            com.aegisguard.util.CooldownMap<UUID> writable =
                    (com.aegisguard.util.CooldownMap<UUID>) cooldowns;
            writable.entries().put(id, ((Number) value).longValue());
        }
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

    private static Party grouped(Fixture fixture, Player leader, Player... members) {
        Party party = fixture.service.createParty(leader, "Crew");
        long expiry = System.currentTimeMillis() + 60_000L;
        for (Player member : members) {
            party.invite(member.getUniqueId(), expiry);
            assertEquals(PartyService.JoinResult.JOINED, fixture.service.join(member));
        }
        return party;
    }

    private static void captureAt(PartyService service, Player member, World world,
                                  double x, double y, double z) {
        when(member.getLocation()).thenReturn(new Location(world, x, y, z));
        when(member.getHealth()).thenReturn(18.0);
        service.captureMember(member);
    }

    private static void stubSkin(Player member) throws Exception {
        PlayerProfile profile = mock(PlayerProfile.class);
        PlayerTextures textures = mock(PlayerTextures.class);
        when(member.getPlayerProfile()).thenReturn(profile);
        when(profile.getTextures()).thenReturn(textures);
        when(textures.getSkin()).thenReturn(URI.create("https://textures.example/bea.png").toURL());
    }

    private static void playersOnline(MockedStatic<Bukkit> bukkit, Player... online) {
        bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenAnswer(invocation -> {
            UUID id = invocation.getArgument(0);
            for (Player player : online) {
                if (id.equals(player.getUniqueId())) return player;
            }
            return null;
        });
    }

    private static PlayerQuitEvent quitEvent(Player player) {
        PlayerQuitEvent event = mock(PlayerQuitEvent.class);
        when(event.getPlayer()).thenReturn(player);
        return event;
    }

    private static Object field(Object target, String name) throws Exception {
        Field declared = target.getClass().getDeclaredField(name);
        declared.setAccessible(true);
        return declared.get(target);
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
