package com.aegisguard.data;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Shared per-world chunk index for the plot stores.
 *
 * <p>Both {@link YMLDataStore} and {@link SQLDataStore} used to carry their own
 * copy of this logic — the same map shapes, chunk-key math, bounds-flip and
 * de-index rules — which meant a fix applied to one store could silently miss
 * the other. The index now lives here once; each store owns an instance and
 * keeps its own locking, dirty tracking and persistence on top.
 *
 * <p>Footprints are recorded per plot id so de-indexing removes the chunks the
 * plot was actually indexed under, not whatever bounds it currently reports —
 * in-place bounds mutation (restores, expansions) must not leave stale entries.
 * All mutating methods are safe to call under the owning store's mutation lock;
 * readers run lock-free on the concurrent maps.
 */
final class PlotChunkIndex {

    /** The world + block bounds a plot was indexed under. */
    record Footprint(String world, int x1, int z1, int x2, int z2) { }

    /** world name -> chunk key ("cx,cz") -> plots overlapping that chunk. */
    private final Map<String, Map<String, Set<Plot>>> byChunk = new ConcurrentHashMap<>();

    /** plot id -> footprint it was indexed under. */
    private final Map<UUID, Footprint> bounds = new ConcurrentHashMap<>();

    static String chunkKey(int blockX, int blockZ) {
        return (blockX >> 4) + "," + (blockZ >> 4);
    }

    void clear() {
        byChunk.clear();
        bounds.clear();
    }

    /** Chunk sets for a world, or null — used by overlap scans. */
    Map<String, Set<Plot>> worldMap(String world) {
        return byChunk.get(world);
    }

    /** Plots indexed in the chunk containing the block position, or null. */
    Set<Plot> at(String world, int blockX, int blockZ) {
        Map<String, Set<Plot>> chunks = byChunk.get(world);
        return chunks == null ? null : chunks.get(chunkKey(blockX, blockZ));
    }

    /** Index a plot under its current bounds. */
    void index(Plot plot) {
        if (plot == null || plot.getPlotId() == null) return;
        String w = plot.getWorld();
        Map<String, Set<Plot>> world = byChunk.computeIfAbsent(w, k -> new ConcurrentHashMap<>());
        for (int x = plot.getX1() >> 4; x <= plot.getX2() >> 4; x++) {
            for (int z = plot.getZ1() >> 4; z <= plot.getZ2() >> 4; z++) {
                world.computeIfAbsent(x + "," + z, k -> ConcurrentHashMap.newKeySet()).add(plot);
            }
        }
        bounds.put(plot.getPlotId(),
                new Footprint(w, plot.getX1(), plot.getZ1(), plot.getX2(), plot.getZ2()));
    }

    /**
     * De-index a plot using the footprint it was indexed under — not its
     * current bounds — so in-place mutation never leaves stale entries.
     */
    void deindex(Plot plot) {
        if (plot == null || plot.getPlotId() == null) return;
        Footprint fp = bounds.remove(plot.getPlotId());
        String w = fp != null ? fp.world() : plot.getWorld();
        Map<String, Set<Plot>> world = byChunk.get(w);
        if (world == null) return;
        int x1 = fp != null ? fp.x1() : plot.getX1();
        int x2 = fp != null ? fp.x2() : plot.getX2();
        int z1 = fp != null ? fp.z1() : plot.getZ1();
        int z2 = fp != null ? fp.z2() : plot.getZ2();
        for (int x = x1 >> 4; x <= x2 >> 4; x++) {
            for (int z = z1 >> 4; z <= z2 >> 4; z++) {
                String k = x + "," + z;
                Set<Plot> set = world.get(k);
                if (set != null) {
                    set.remove(plot);
                    if (set.isEmpty()) world.remove(k);
                }
            }
        }
        if (world.isEmpty()) byChunk.remove(w);
    }

    /**
     * Move a plot's index to new bounds: index the new chunks and record the
     * new footprint first — the new footprint is live before the caller mutates
     * the plot, so there is no window where lookups miss — then drop the
     * old-only chunk entries, which also repairs stale entries left by in-place
     * bounds mutation elsewhere. Does not touch the plot itself; the caller
     * applies {@code setBounds} and persistence under its own lock.
     */
    void rebound(Plot plot, int x1, int z1, int x2, int z2) {
        if (plot == null || plot.getPlotId() == null) return;
        Footprint oldFp = bounds.get(plot.getPlotId());
        String w = plot.getWorld();
        Map<String, Set<Plot>> world = byChunk.computeIfAbsent(w, k -> new ConcurrentHashMap<>());
        int nx1 = x1 >> 4, nx2 = x2 >> 4, nz1 = z1 >> 4, nz2 = z2 >> 4;
        for (int x = nx1; x <= nx2; x++) {
            for (int z = nz1; z <= nz2; z++) {
                world.computeIfAbsent(x + "," + z, k -> ConcurrentHashMap.newKeySet()).add(plot);
            }
        }
        bounds.put(plot.getPlotId(), new Footprint(w, x1, z1, x2, z2));
        if (oldFp == null) return;
        Map<String, Set<Plot>> oldMap = byChunk.get(oldFp.world());
        if (oldMap == null) return;
        for (int x = oldFp.x1() >> 4; x <= oldFp.x2() >> 4; x++) {
            for (int z = oldFp.z1() >> 4; z <= oldFp.z2() >> 4; z++) {
                if (w.equals(oldFp.world())
                        && x >= nx1 && x <= nx2 && z >= nz1 && z <= nz2) continue;
                String k = x + "," + z;
                Set<Plot> set = oldMap.get(k);
                if (set != null) {
                    set.remove(plot);
                    if (set.isEmpty()) oldMap.remove(k);
                }
            }
        }
        if (oldMap.isEmpty()) byChunk.remove(oldFp.world());
    }
}
