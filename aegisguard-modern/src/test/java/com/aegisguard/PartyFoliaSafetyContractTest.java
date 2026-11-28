package com.aegisguard;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the Folia party fixes: sidebar lines are built on the viewer's entity
 * thread from snapshots, and cross-player chat is dispatched the same way.
 */
class PartyFoliaSafetyContractTest {

    private static final Path ROOT = Path.of("src/main/java/com/aegisguard");

    @Test
    void sidebarReadsOtherMembersFromCachesOnTheViewerThread() throws Exception {
        String sidebar = Files.readString(ROOT.resolve("groups/PartySidebarService.java"));
        assertFalse(sidebar.contains("getHealth("), "health is a snapshot, not a live entity read");
        assertFalse(sidebar.contains("getOfflinePlayer("));
        assertFalse(sidebar.contains("p.getLocation"));
        assertFalse(sidebar.contains("p.getName"));
        assertTrue(sidebar.contains("healthOf("));
        assertTrue(sidebar.contains("positionOf("));
        assertTrue(sidebar.contains("captureMember("));
        assertTrue(sidebar.contains("viewer.getLocation()"));
        int schedule = sidebar.indexOf("runEntity(target");
        int capture = sidebar.indexOf("captureMember(");
        int render = sidebar.indexOf("renderLines(target");
        assertTrue(schedule >= 0 && capture > schedule && render > capture,
                "snapshot and line text run inside the viewer's entity task");
        assertEquals(render, sidebar.lastIndexOf("renderLines(target"));
    }

    @Test
    void healthColorsFollowTheSameBuckets() {
        assertEquals(" §a❤20", com.aegisguard.groups.PartySidebarService.healthSuffix(20));
        assertEquals(" §a❤20", com.aegisguard.groups.PartySidebarService.healthSuffix(40));
        assertEquals(" §a❤15", com.aegisguard.groups.PartySidebarService.healthSuffix(14.1));
        assertEquals(" §e❤14", com.aegisguard.groups.PartySidebarService.healthSuffix(14));
        assertEquals(" §e❤8", com.aegisguard.groups.PartySidebarService.healthSuffix(7.1));
        assertEquals(" §c❤7", com.aegisguard.groups.PartySidebarService.healthSuffix(7));
        assertEquals(" §c❤0", com.aegisguard.groups.PartySidebarService.healthSuffix(0));
        assertEquals(" §c❤0", com.aegisguard.groups.PartySidebarService.healthSuffix(-4));
    }

    @Test
    void memberSnapshotIsTakenOnTheEntityThread() throws Exception {
        String service = Files.readString(ROOT.resolve("groups/PartyService.java"));
        int capture = service.indexOf("void captureMember");
        int health = service.indexOf(".getHealth()");
        assertTrue(capture >= 0 && health > capture);
        assertEquals(health, service.lastIndexOf(".getHealth()"));
        assertTrue(service.contains("memberHealth"));
        assertTrue(service.contains("runEntity(member, () -> tickMember("));
        assertTrue(service.contains("memberSkins.put(member.getUniqueId()"));
        assertTrue(service.contains("flushUnlocked(true)"),
                "disable flushes even when the module is off");
        assertTrue(service.contains("shouldWrite"));
        assertFalse(service.contains("loadConfiguration"));
        assertFalse(service.contains("out.save(storeFile)"));
    }

    @Test
    void rosterFileUsesAtomicMoveAndRejectsSwallowedYaml() throws Exception {
        String store = Files.readString(ROOT.resolve("groups/PartyRosterStore.java"));
        assertTrue(store.contains("ATOMIC_MOVE"));
        assertTrue(store.contains(".tmp"));
        assertTrue(store.contains(".bak"));
        assertTrue(store.contains(".corrupt-"));
        assertTrue(store.contains(".load("));
        assertFalse(store.contains("loadConfiguration"));
        assertTrue(store.contains("synchronized (ioLock)"));
    }

    @Test
    void crossPlayerPartyMessagesUseTheRecipientScheduler() throws Exception {
        String commands = Files.readString(ROOT.resolve("groups/PartyCommands.java"));
        int helper = commands.indexOf("void sendMember");
        int send = commands.indexOf("sendKey(member");
        assertTrue(helper >= 0 && send > helper);
        assertEquals(send, commands.lastIndexOf("sendKey(member"));
        assertFalse(commands.contains("sendKey(t"));
        assertTrue(commands.contains("runEntity(member"));
        assertTrue(commands.contains("sendMember(member, \"party_member_joined\""));
        assertTrue(commands.contains("sendMember(member, \"party_member_left\""));
        assertTrue(commands.contains("sendMember(member, \"party_rally_called\""));
        assertTrue(commands.contains("sendMember(member, \"party_ping_marked\""));
        assertTrue(commands.contains("sendMember(member, \"party_disbanded\""));
    }

    @Test
    void distanceCommentDoesNotClaimHealthIsASafeCrossRegionRead() throws Exception {
        String config = Files.readString(Path.of("src/main/resources/config.yml"));
        assertFalse(config.contains("health names still work"));
        assertTrue(config.contains("own region thread"));
    }
}
