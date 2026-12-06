package com.aegisguard.util;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Bounded per-key cooldown state, replacing the copy-pasted {@code Map<UUID, Long>}
 * plus {@code pruneIfLarge}/{@code pruneDeadlines} helpers (#131).
 *
 * <p>Two conventions, chosen per call site — a map must use one consistently:
 * <ul>
 *   <li><b>Deadline</b> — {@link #stamp}/{@link #tryAcquire} store {@code now + duration};
 *       {@link #remaining(Object)} returns time until the deadline.</li>
 *   <li><b>Last-used</b> — {@link #mark} stores {@code now}; callers compare against
 *       their own window with {@link #remaining(Object, long)} so the window is read
 *       (and configurable) at check time.</li>
 * </ul>
 *
 * <p>Writes self-prune once the map exceeds its threshold: entries whose stored
 * value is older than {@code pruneHorizonMs} are indistinguishable from absent,
 * so dropping them is behavior-free.
 */
public final class CooldownMap<K> {

    public static final int DEFAULT_PRUNE_THRESHOLD = 256;

    private final ConcurrentHashMap<K, Long> entries = new ConcurrentHashMap<>();
    private final int pruneThreshold;
    private final long pruneHorizonMs;
    private final LongSupplier clock;

    /** Threshold 256; entries may drop once their stored value is 60 s old. */
    public CooldownMap() {
        this(DEFAULT_PRUNE_THRESHOLD, 60_000L);
    }

    public CooldownMap(int pruneThreshold, long pruneHorizonMs) {
        this(pruneThreshold, pruneHorizonMs, System::currentTimeMillis);
    }

    /** @param clock injectable for tests; production passes {@code System::currentTimeMillis} */
    public CooldownMap(int pruneThreshold, long pruneHorizonMs, LongSupplier clock) {
        this.pruneThreshold = Math.max(1, pruneThreshold);
        this.pruneHorizonMs = Math.max(0L, pruneHorizonMs);
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }

    /**
     * Atomically grants the cooldown: {@code true} and stamps a deadline of
     * {@code now + durationMs} only when no live deadline exists — concurrent
     * callers grant exactly once. {@code false} while still cooling.
     */
    public boolean tryAcquire(K id, long durationMs) {
        if (id == null || durationMs <= 0L) return true;
        long now = clock.getAsLong();
        boolean[] granted = {false};
        entries.compute(id, (key, until) -> {
            if (until != null && until > now) return until;
            granted[0] = true;
            return now + durationMs;
        });
        if (granted[0]) maybePrune();
        return granted[0];
    }

    /** Deadline convention: set the key's expiry to {@code now + durationMs}. */
    public void stamp(K id, long durationMs) {
        if (id == null) return;
        entries.put(id, clock.getAsLong() + Math.max(0L, durationMs));
        maybePrune();
    }

    /** Last-used convention: record {@code now}; pair with {@link #remaining(Object, long)}. */
    public void mark(K id) {
        if (id == null) return;
        entries.put(id, clock.getAsLong());
        maybePrune();
    }

    /** Deadline convention: ms until the stored deadline, {@code 0} when free. */
    public long remaining(K id) {
        if (id == null) return 0L;
        Long until = entries.get(id);
        if (until == null) return 0L;
        return Math.max(0L, until - clock.getAsLong());
    }

    /** Last-used convention: ms until {@code mark + windowMs}, {@code 0} when free. */
    public long remaining(K id, long windowMs) {
        if (id == null || windowMs <= 0L) return 0L;
        Long at = entries.get(id);
        if (at == null) return 0L;
        return Math.max(0L, at + windowMs - clock.getAsLong());
    }

    public boolean isCooling(K id) {
        return remaining(id) > 0L;
    }

    public boolean isCooling(K id, long windowMs) {
        return remaining(id, windowMs) > 0L;
    }

    public void clear(K id) {
        if (id != null) entries.remove(id);
    }

    public void clear() {
        entries.clear();
    }

    public int size() {
        return entries.size();
    }

    /** Test seam: raw backing map for white-box assertions. */
    public Map<K, Long> entries() {
        return entries;
    }

    private void maybePrune() {
        if (entries.size() <= pruneThreshold) return;
        long cutoff = clock.getAsLong() - pruneHorizonMs;
        entries.values().removeIf(value -> value == null || value <= cutoff);
    }
}
