package com.aegisguard.arena;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ArenaLeaderboardPruneTest {

    private static ArenaLeaderboardRecord record(String arenaId) {
        return new ArenaLeaderboardRecord(ArenaLeaderboardRecord.Board.SOLO_SCORE, arenaId,
                ArenaMode.PVE_WAVES, "default", 1, null, 100, 3, 0L, 0,
                UUID.randomUUID(), "lifetime");
    }

    @Test
    void pruneKeepsFreshRecords() {
        ArenaLeaderboard lb = new ArenaLeaderboard();
        lb.submit(record("arena_a"), 10);
        assertEquals(0, lb.pruneOlderThan(System.currentTimeMillis() - 60_000));
        assertFalse(lb.top(ArenaLeaderboardRecord.Board.SOLO_SCORE, "arena_a", ArenaMode.PVE_WAVES, 10).isEmpty());
    }

    @Test
    void pruneDropsAgedRecordsOnly() {
        ArenaLeaderboard lb = new ArenaLeaderboard();
        lb.submit(record("arena_a"), 10);
        lb.submit(record("arena_b"), 10);
        long futureCutoff = System.currentTimeMillis() + 86_400_000L;
        assertEquals(2, lb.pruneOlderThan(futureCutoff));
        assertTrue(lb.top(ArenaLeaderboardRecord.Board.SOLO_SCORE, "arena_a", ArenaMode.PVE_WAVES, 10).isEmpty());
        assertTrue(lb.top(ArenaLeaderboardRecord.Board.SOLO_SCORE, "arena_b", ArenaMode.PVE_WAVES, 10).isEmpty());
    }
}
