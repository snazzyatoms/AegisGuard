package com.aegisguard.claim;

import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;

import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Per-world monitor serializing every check-then-commit path that makes a
 * plot take land (#58, #186). On Folia two regions can otherwise both pass
 * their overlap scans before either plot lands, producing overlapping
 * claims.
 *
 * <p>Holders: {@code SelectionService} claims, {@code ExpansionRequestManager}
 * approvals, and {@code LevelingGUI} ascension growth. {@code ClaimMergeGUI}
 * and {@code AdminCommand.handleServerMerge} union two existing adjacent
 * plots — they take no new land and deliberately do not lock.
 *
 * <p>Lock discipline: hold only across in-memory index work — the overlap
 * scan plus the store's index-then-flip bounds update. No I/O or scheduling
 * inside the lock; the YML flush is async since #123.
 */
public final class ClaimLocks {

    private static final ConcurrentHashMap<String, Object> LOCKS = new ConcurrentHashMap<>();

    private ClaimLocks() { }

    public static <T> T withWorldLock(String world, Supplier<T> body) {
        synchronized (lockFor(world)) {
            return body.get();
        }
    }

    public static void withWorldLock(String world, Runnable body) {
        synchronized (lockFor(world)) {
            body.run();
        }
    }

    /**
     * Overlap probe inflated by the configured {@code expansions.buffer_zone}
     * margin so a new plot can't be wedged hard against the grown footprint.
     */
    public static boolean overlapsWithBuffer(IDataStore store, Plot plot, String world,
                                             int x1, int z1, int x2, int z2, int buffer) {
        return store.isAreaOverlapping(plot, world,
                x1 - buffer, z1 - buffer, x2 + buffer, z2 + buffer);
    }

    private static Object lockFor(String world) {
        return LOCKS.computeIfAbsent(
                world == null ? "" : world.toLowerCase(Locale.ROOT), k -> new Object());
    }
}
