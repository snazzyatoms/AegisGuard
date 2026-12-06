package com.aegisguard.data;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Concurrency contract for {@link PlotChunkIndex}. Mutators are lock-free;
 * a chunk set is never removed out from under a concurrent insert.
 */
class PlotChunkIndexTest {

    @Test
    void indexThenLookupFindsPlotInEveryCoveredChunk() {
        PlotChunkIndex index = new PlotChunkIndex();
        Plot plot = plot(0, 0, 47, 47);

        index.index(plot);

        for (int cx = 0; cx <= 2; cx++) {
            for (int cz = 0; cz <= 2; cz++) {
                Set<Plot> found = index.at("world", cx * 16, cz * 16);
                assertNotNull(found, "chunk " + cx + "," + cz);
                assertTrue(found.contains(plot), "chunk " + cx + "," + cz);
            }
        }
        assertNull(index.at("world", 48, 0));
        assertNull(index.at("world", 0, 48));
    }

    @Test
    void deindexRemovesOnlyThatPlot() {
        PlotChunkIndex index = new PlotChunkIndex();
        Plot keep = plot(0, 0, 15, 15);
        Plot drop = plot(0, 0, 15, 15);
        index.index(keep);
        index.index(drop);

        index.deindex(drop);

        Set<Plot> found = index.at("world", 0, 0);
        assertNotNull(found);
        assertTrue(found.contains(keep));
        assertFalse(found.contains(drop));
    }

    @Test
    void reboundDropsOldOnlyChunksAndKeepsOverlap() {
        PlotChunkIndex index = new PlotChunkIndex();
        Plot moving = plot(0, 0, 31, 15);
        Plot stays = plot(0, 0, 15, 15);
        index.index(moving);
        index.index(stays);

        index.rebound(moving, 16, 0, 31, 15);

        Set<Plot> oldOnly = index.at("world", 0, 0);
        Set<Plot> overlap = index.at("world", 16, 0);
        assertNotNull(oldOnly);
        assertFalse(oldOnly.contains(moving));
        assertTrue(oldOnly.contains(stays));
        assertNotNull(overlap);
        assertTrue(overlap.contains(moving));
        assertFalse(overlap.contains(stays));
    }

    @Test
    void deindexAfterInPlaceBoundsMutationStillRemovesEverything() {
        PlotChunkIndex index = new PlotChunkIndex();
        Plot plot = plot(0, 0, 31, 15);
        index.index(plot);

        // #50: the plot's live bounds shrink, but the index must forget the
        // footprint it actually recorded, not whatever the plot reports now.
        plot.setBounds(0, 0, 15, 15);
        index.deindex(plot);

        assertNull(index.at("world", 0, 0));
        assertNull(index.at("world", 16, 0));
    }

    @Test
    void reindexNeverLeavesAMissWindow() throws Exception {
        PlotChunkIndex index = new PlotChunkIndex();
        Plot plot = plot(0, 0, 15, 15);
        index.index(plot);

        AtomicBoolean stop = new AtomicBoolean();
        AtomicBoolean started = new AtomicBoolean();
        AtomicReference<String> miss = new AtomicReference<>();
        Thread reader = new Thread(() -> {
            while (!stop.get()) {
                started.set(true);
                Set<Plot> found = index.at("world", 0, 0);
                if (found == null || !found.contains(plot)) {
                    miss.compareAndSet(null, found == null ? "null" : "absent");
                    return;
                }
            }
        }, "chunk-reader");
        reader.start();
        while (!started.get()) Thread.onSpinWait();

        for (int i = 0; i < 100_000; i++) {
            index.reindex(plot);
            if ((i & 63) == 0) Thread.yield();
        }
        stop.set(true);
        reader.join(5_000);

        assertFalse(reader.isAlive(), "reader did not stop");
        assertNull(miss.get(), "lookup missed during reindex");
        assertTrue(index.at("world", 0, 0).contains(plot));
    }

    @Test
    void concurrentIndexAndDeindexOnSharedChunkLosesNothing() throws Exception {
        PlotChunkIndex index = new PlotChunkIndex();
        Plot sweeper = plot(0, 0, 47, 47);
        Plot[] plots = new Plot[50];
        for (int i = 0; i < plots.length; i++) plots[i] = plot(0, 0, 47, 47);

        int threads = 8;
        int iterations = 20_000;
        AtomicInteger losses = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            futures.add(pool.submit(() -> {
                start.await();
                ThreadLocalRandom random = ThreadLocalRandom.current();
                // Publish, observe, then remove. Leaving every plot indexed
                // would keep the chunk set occupied and hide the remove-if-empty race.
                for (int i = 0; i < iterations; i++) {
                    Plot plot = random.nextBoolean() ? sweeper : plots[random.nextInt(plots.length)];
                    synchronized (plot) {
                        index.index(plot);
                        if (!chunkContains(index, plot)) losses.incrementAndGet();
                        index.deindex(plot);
                    }
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<?> future : futures) future.get(60, TimeUnit.SECONDS);
        pool.shutdown();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals(0, losses.get(), "chunk entries dropped under concurrent index/deindex");

        index.clear();
        List<Plot> finalSet = List.of(plots[0], plots[1], plots[2]);
        for (Plot plot : finalSet) index.reindex(plot);
        Set<Plot> expected = Set.copyOf(finalSet);
        for (int cx = 0; cx <= 2; cx++) {
            for (int cz = 0; cz <= 2; cz++) {
                Set<Plot> found = index.at("world", cx * 16, cz * 16);
                assertNotNull(found, "chunk " + cx + "," + cz);
                assertEquals(expected, Set.copyOf(found), "chunk " + cx + "," + cz);
            }
        }
        assertNull(index.at("world", 64, 64));
    }

    private static boolean chunkContains(PlotChunkIndex index, Plot plot) {
        for (int cx = 0; cx <= 2; cx++) {
            for (int cz = 0; cz <= 2; cz++) {
                Set<Plot> found = index.at("world", cx * 16, cz * 16);
                if (found == null || !found.contains(plot)) return false;
            }
        }
        return true;
    }

    private static Plot plot(int x1, int z1, int x2, int z2) {
        return new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", x1, z1, x2, z2);
    }
}
