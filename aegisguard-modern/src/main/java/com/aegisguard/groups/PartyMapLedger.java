package com.aegisguard.groups;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;

/**
 * Pure decisions for the party map: which persistent id to keep, when the
 * hand-out cooldown is still open, and which tagged items are stale.
 * {@link PartyMapService} applies the result on the player's entity thread.
 */
public final class PartyMapLedger {

    /** Matches the previous command gate so repeat clicks do not allocate. */
    public static final long COOLDOWN_MILLIS = 10_000L;

    /** No reusable id is stored yet. Zero is a valid Bukkit map id. */
    public static final int UNASSIGNED = -1;

    private PartyMapLedger() {}

    /**
     * @param storedId id remembered for this player, or {@link #UNASSIGNED}
     * @param stillLoaded whether {@code Bukkit.getMap(storedId)} returned a view
     * @return that id when it can be reused, otherwise empty so the caller may
     *         allocate one new persistent map
     */
    public static OptionalInt reuse(int storedId, boolean stillLoaded) {
        if (storedId < 0 || !stillLoaded) return OptionalInt.empty();
        return OptionalInt.of(storedId);
    }

    /** True when a hand-out this recent must not allocate or replace an item. */
    public static boolean coolingDown(Long lastAtMillis, long nowMillis) {
        if (lastAtMillis == null) return false;
        long elapsed = nowMillis - lastAtMillis;
        return elapsed >= 0L && elapsed < COOLDOWN_MILLIS;
    }

    /**
     * Indexes in {@code partyMapIds} that should be cleared. A null entry is not
     * a party map. When {@code keepOneMatch} is set, the first slot whose id
     * equals {@code retainedId} stays; every other tagged map is stale.
     */
    public static List<Integer> staleIndexes(List<Integer> partyMapIds, int retainedId, boolean keepOneMatch) {
        List<Integer> stale = new ArrayList<>();
        boolean kept = false;
        for (int i = 0; i < partyMapIds.size(); i++) {
            Integer id = partyMapIds.get(i);
            if (id == null) continue;
            if (keepOneMatch && !kept && retainedId >= 0 && id == retainedId) {
                kept = true;
                continue;
            }
            stale.add(i);
        }
        return List.copyOf(stale);
    }
}
