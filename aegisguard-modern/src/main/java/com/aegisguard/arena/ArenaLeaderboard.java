package com.aegisguard.arena;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/**
 * In-memory leaderboard store with solo/party separation.
 *
 * <p>Board lists are copy-on-write: {@link #submit} mutates under the class
 * monitor while {@link #top}/{@link #asMap} iterate the same lists from
 * unsynchronized caller threads (GUI opens, persistence saves) — on Folia
 * those are different region threads.
 */
public final class ArenaLeaderboard {

    private final Map<String, List<ArenaLeaderboardRecord>> boards = new ConcurrentHashMap<>();

    private static String key(ArenaLeaderboardRecord.Board board, String arenaId, ArenaMode mode) {
        return board.name() + ":" + arenaId + ":" + (mode == null ? "PVE_WAVES" : mode.name());
    }

    public synchronized void submit(ArenaLeaderboardRecord record, int topN) {
        if (record == null) return;
        // Fastest boards only for successful clears (caller must pass CLEAR with time)
        String k = key(record.getBoard(), record.getArenaId(), record.getMode());
        List<ArenaLeaderboardRecord> list = boards.computeIfAbsent(k, x -> new CopyOnWriteArrayList<>());
        list.add(record);
        list.sort(comparatorFor(record.getBoard()));
        while (list.size() > Math.max(1, topN)) {
            list.remove(list.size() - 1);
        }
    }

    public List<ArenaLeaderboardRecord> top(ArenaLeaderboardRecord.Board board, String arenaId, ArenaMode mode, int n) {
        List<ArenaLeaderboardRecord> list = boards.getOrDefault(key(board, arenaId, mode), List.of());
        return list.stream().limit(Math.max(1, n)).collect(Collectors.toList());
    }

    public Map<String, List<ArenaLeaderboardRecord>> asMap() {
        return Map.copyOf(boards);
    }

    public void putAll(String key, List<ArenaLeaderboardRecord> records) {
        if (key == null) return;
        boards.put(key, records == null ? new CopyOnWriteArrayList<>() : new CopyOnWriteArrayList<>(records));
    }

    /**
     * Drop records older than {@code cutoffMillis} and boards that empty out.
     * Returns the number of records removed.
     */
    public synchronized int pruneOlderThan(long cutoffMillis) {
        int removed = 0;
        var it = boards.entrySet().iterator();
        while (it.hasNext()) {
            List<ArenaLeaderboardRecord> list = it.next().getValue();
            int before = list.size();
            list.removeIf(r -> r.getRecordedAt() < cutoffMillis);
            removed += before - list.size();
            if (list.isEmpty()) it.remove();
        }
        return removed;
    }

    private static Comparator<ArenaLeaderboardRecord> comparatorFor(ArenaLeaderboardRecord.Board board) {
        if (board == ArenaLeaderboardRecord.Board.SOLO_FASTEST
                || board == ArenaLeaderboardRecord.Board.PARTY_FASTEST) {
            return Comparator.comparingLong(ArenaLeaderboardRecord::getClearTimeMillis)
                    .thenComparing(ArenaLeaderboardRecord::getWave, Comparator.reverseOrder())
                    .thenComparing(ArenaLeaderboardRecord::getScore, Comparator.reverseOrder());
        }
        if (board == ArenaLeaderboardRecord.Board.PARTY_BOSS_KILLS
                || board == ArenaLeaderboardRecord.Board.GROUP_INDIVIDUAL_BOSS_KILLS) {
            return Comparator.comparingInt(ArenaLeaderboardRecord::getBossKills).reversed()
                    .thenComparingInt(ArenaLeaderboardRecord::getWave).reversed()
                    .thenComparingInt(ArenaLeaderboardRecord::getScore).reversed();
        }
        if (board == ArenaLeaderboardRecord.Board.GROUP_INDIVIDUAL_KILLS) {
            return Comparator.comparingInt(ArenaLeaderboardRecord::getScore).reversed()
                    .thenComparingInt(ArenaLeaderboardRecord::getWave).reversed();
        }
        // score / wave boards: wave → score → time
        return (a, b) -> ArenaScoreService.compareRecords(
                a.getWave(), a.getScore(), a.getClearTimeMillis(),
                b.getWave(), b.getScore(), b.getClearTimeMillis());
    }
}
