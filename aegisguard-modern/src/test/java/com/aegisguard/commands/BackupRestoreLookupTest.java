package com.aegisguard.commands;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aegisguard.snapshots.ClaimSnapshot;
import com.aegisguard.snapshots.ClaimSnapshot.SnapshotType;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * #48 — a short id that prefixes several snapshots must be reported as
 * ambiguous, never silently resolved to the first match.
 */
class BackupRestoreLookupTest {

    private static ClaimSnapshot snap(String uuid) {
        return new ClaimSnapshot(UUID.fromString(uuid), UUID.randomUUID(), UUID.randomUUID(),
                "world", 0, 0, 64, 64, 0L, SnapshotType.MANUAL, null, null,
                null, null, null, null, null, null, null, null, null, false, false,
                0.0, null, null, Map.of(), Map.of(), List.of());
    }

    private static final ClaimSnapshot A = snap("aaaa0000-0000-0000-0000-000000000001");
    private static final ClaimSnapshot B = snap("aaaa0000-0000-0000-0000-000000000002");
    private static final ClaimSnapshot C = snap("bbbb0000-0000-0000-0000-000000000001");

    @Test
    void exactIdWinsOverPrefixCollisions() {
        List<ClaimSnapshot> out = BackupCommands.matchingSnapshots(
                List.of(A, B, C), "aaaa0000-0000-0000-0000-000000000002");
        assertEquals(1, out.size());
        assertSame(B, out.get(0));
    }

    @Test
    void uniquePrefixResolves() {
        List<ClaimSnapshot> out = BackupCommands.matchingSnapshots(List.of(A, B, C), "bbbb");
        assertEquals(1, out.size());
        assertSame(C, out.get(0));
    }

    @Test
    void collidingPrefixReturnsEveryMatch() {
        List<ClaimSnapshot> out = BackupCommands.matchingSnapshots(List.of(A, B, C), "aaaa");
        assertEquals(2, out.size());
        assertTrue(out.contains(A) && out.contains(B));
    }

    @Test
    void noMatchIsEmptyNotNull() {
        assertTrue(BackupCommands.matchingSnapshots(List.of(A, B, C), "ffff").isEmpty());
        assertTrue(BackupCommands.matchingSnapshots(null, "aaaa").isEmpty());
        assertTrue(BackupCommands.matchingSnapshots(List.of(A), "  ").isEmpty());
    }

    @Test
    void matchingIsCaseAndWhitespaceInsensitive() {
        List<ClaimSnapshot> out = BackupCommands.matchingSnapshots(List.of(A), "  AAAA0000  ");
        assertEquals(1, out.size());
        assertSame(A, out.get(0));
    }
}
