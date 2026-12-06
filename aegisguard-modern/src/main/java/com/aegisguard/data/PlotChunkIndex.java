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
 * keeps its own dirty tracking and persistence on top.
 *
 * <p>Footprints are recorded per plot id so de-indexing removes the chunks the
 * plot was actually indexed under, not whatever bounds it currently reports —
 * in-place bounds mutation (restores, expansions) must not leave stale entries.
 * Mutators are lock-free and individually atomic: each chunk update is one
 * {@code ConcurrentHashMap} compute, so a concurrent index cannot publish into
 * a set that a remover has already dropped. Readers run lock-free on the
 * concurrent maps.
 */
final class PlotChunkIndex {

    /** The world + block bounds a plot was indexed under. */
    record Footprint(String world, int x1, int z1, int x2, int z2) { }

    /** world name -> chunk key ("cx,cz") -> plots overlapping that chunk. */
    private final Map<String, Map<String, Set<Plot>>> byChunk = new ConcurrentHashMap<>();

    /** plot id -> footprint it was indexed under. */
    private final Map<UUID, Footprint> bounds = new ConcurrentHashMap<>();

    /** plot id -> instance currently stored in the chunk sets. */
    private final Map<UUID, Plot> indexedById = new ConcurrentHashMap<>();

    static String chunkKey(int blockX, int blockZ) {
        return (blockX >> 4) + "," + (blockZ >> 4);
    }

    void clear() {
        byChunk.clear();
        bounds.clear();
        indexedById.clear();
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

    boolean isIndexed(UUID plotId) {
        return plotId != null && bounds.containsKey(plotId);
    }

    /**
     * Index a plot under its current bounds. A plot that is already indexed is
     * refreshed through {@link #reindex(Plot)} so the previous instance is not
     * left behind in overlapping chunks.
     */
    void index(Plot plot) {
        if (plot == null || plot.getPlotId() == null) return;
        if (bounds.containsKey(plot.getPlotId())) {
            reindex(plot);
            return;
        }
        addChunks(plot, plot.getWorld(), plot.getX1(), plot.getZ1(), plot.getX2(), plot.getZ2());
        bounds.put(plot.getPlotId(),
                new Footprint(plot.getWorld(), plot.getX1(), plot.getZ1(), plot.getX2(), plot.getZ2()));
        indexedById.put(plot.getPlotId(), plot);
    }

    /**
     * De-index a plot using the footprint it was indexed under — not its
     * current bounds — so in-place mutation never leaves stale entries.
     */
    void deindex(Plot plot) {
        if (plot == null || plot.getPlotId() == null) return;
        Plot tracked = indexedById.remove(plot.getPlotId());
        Plot target = tracked != null ? tracked : plot;
        Footprint fp = bounds.remove(plot.getPlotId());
        String w = fp != null ? fp.world() : plot.getWorld();
        int x1 = fp != null ? fp.x1() : plot.getX1();
        int x2 = fp != null ? fp.x2() : plot.getX2();
        int z1 = fp != null ? fp.z1() : plot.getZ1();
        int z2 = fp != null ? fp.z2() : plot.getZ2();
        Map<String, Set<Plot>> world = w == null ? null : byChunk.get(w);
        if (world != null) {
            for (int x = x1 >> 4; x <= x2 >> 4; x++) {
                for (int z = z1 >> 4; z <= z2 >> 4; z++) {
                    world.computeIfPresent(x + "," + z, (k, set) -> {
                        set.remove(target);
                        if (target != plot) set.remove(plot);
                        return set.isEmpty() ? null : set;
                    });
                }
            }
            dropWorldIfEmpty(w);
        }
    }

    /**
     * Publish the plot's current footprint, then drop chunks only the previous
     * footprint covered. Lookups never miss: the new chunks are visible before
     * any old entry is removed.
     */
    public void reindex(Plot plot) {
        if (plot == null || plot.getPlotId() == null) return;
        rebound(plot, plot.getX1(), plot.getZ1(), plot.getX2(), plot.getZ2());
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
        Plot previous = indexedById.get(plot.getPlotId());
        String w = plot.getWorld();
        addChunks(plot, w, x1, z1, x2, z2);
        bounds.put(plot.getPlotId(), new Footprint(w, x1, z1, x2, z2));
        indexedById.put(plot.getPlotId(), plot);
        if (oldFp == null) return;
        boolean replaceInstance = previous != null && previous != plot;
        Plot stale = replaceInstance ? previous : plot;
        int nx1 = x1 >> 4, nx2 = x2 >> 4, nz1 = z1 >> 4, nz2 = z2 >> 4;
        Map<String, Set<Plot>> oldMap = oldFp.world() == null ? null : byChunk.get(oldFp.world());
        if (oldMap == null) {
            dropWorldIfEmpty(oldFp.world());
            return;
        }
        for (int x = oldFp.x1() >> 4; x <= oldFp.x2() >> 4; x++) {
            for (int z = oldFp.z1() >> 4; z <= oldFp.z2() >> 4; z++) {
                boolean overlap = w != null && w.equals(oldFp.world())
                        && x >= nx1 && x <= nx2 && z >= nz1 && z <= nz2;
                if (!replaceInstance && overlap) continue;
                oldMap.computeIfPresent(x + "," + z, (k, set) -> {
                    set.remove(stale);
                    return set.isEmpty() ? null : set;
                });
            }
        }
        dropWorldIfEmpty(oldFp.world());
    }

    /**
     * Install the world map and add the plot to every covered chunk as one
     * compute, so the set cannot be removed out from under the add.
     */
    private void addChunks(Plot plot, String worldName, int x1, int z1, int x2, int z2) {
        if (worldName == null) return;
        byChunk.compute(worldName, (name, world) -> {
            if (world == null) world = new ConcurrentHashMap<>();
            for (int x = x1 >> 4; x <= x2 >> 4; x++) {
                for (int z = z1 >> 4; z <= z2 >> 4; z++) {
                    world.compute(x + "," + z, (k, set) -> {
                        if (set == null) set = ConcurrentHashMap.newKeySet();
                        set.add(plot);
                        return set;
                    });
                }
            }
            return world;
        });
    }

    private void dropWorldIfEmpty(String worldName) {
        if (worldName == null) return;
        byChunk.computeIfPresent(worldName, (k, map) -> map.isEmpty() ? null : map);
    }
}
