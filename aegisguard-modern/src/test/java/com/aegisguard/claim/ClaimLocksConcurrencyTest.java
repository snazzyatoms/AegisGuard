package com.aegisguard.claim;

import com.aegisguard.data.Plot;
import com.aegisguard.testkit.FakeDataStore;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #186 — every land-taking path commits inside {@link ClaimLocks#withWorldLock},
 * so a cross-region claim can never slip its overlap scan between another
 * path's check and commit on Folia.
 */
class ClaimLocksConcurrencyTest {

    /** FakeDataStore with real bounds + overlap semantics for the race test. */
    private static final class MemStore extends FakeDataStore {
        @Override
        public void updatePlotBounds(Plot plot, int x1, int z1, int x2, int z2) {
            plot.setBounds(x1, z1, x2, z2);
        }

        @Override
        public boolean isAreaOverlapping(Plot ignore, String world, int x1, int z1, int x2, int z2) {
            for (Plot p : getAllPlots()) {
                if (p == ignore || !p.getWorld().equalsIgnoreCase(world)) continue;
                if (p.getX1() <= x2 && p.getX2() >= x1 && p.getZ1() <= z2 && p.getZ2() >= z1) return true;
            }
            return false;
        }
    }

    private static boolean anyOverlap(MemStore store) {
        List<Plot> plots = new ArrayList<>(store.getAllPlots());
        for (int i = 0; i < plots.size(); i++) {
            for (int j = i + 1; j < plots.size(); j++) {
                Plot a = plots.get(i);
                Plot b = plots.get(j);
                if (!a.getWorld().equalsIgnoreCase(b.getWorld())) continue;
                if (a.getX1() <= b.getX2() && a.getX2() >= b.getX1()
                        && a.getZ1() <= b.getZ2() && a.getZ2() >= b.getZ1()) return true;
            }
        }
        return false;
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Thread A runs the ascension locked-commit (grow 0..10 to -5..15);
     * thread B runs a locked claim insert for a box intersecting only the
     * grown ring. Whichever commits first must force the other to fail —
     * never both succeeding into an overlap.
     */
    @Test
    void lockedAscensionCommitAndClaimNeverOverlap() {
        for (int i = 0; i < 200; i++) {
            MemStore store = new MemStore();
            Plot existing = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 10, 10);
            store.addPlot(existing);
            Plot incoming = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Other", "world", 11, 11, 20, 20);

            CountDownLatch start = new CountDownLatch(1);
            Thread ascension = new Thread(() -> {
                await(start);
                ClaimLocks.withWorldLock("world", () -> {
                    if (store.isAreaOverlapping(existing, "world", -5, -5, 15, 15)) return false;
                    store.updatePlotBounds(existing, -5, -5, 15, 15);
                    return true;
                });
            });
            Thread claim = new Thread(() -> {
                await(start);
                ClaimLocks.withWorldLock("world", () -> {
                    if (store.isAreaOverlapping(incoming, "world", 11, 11, 20, 20)) return false;
                    store.addPlot(incoming);
                    return true;
                });
            });
            ascension.start();
            claim.start();
            start.countDown();
            try {
                ascension.join(5_000);
                claim.join(5_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            assertFalse(anyOverlap(store),
                    "iteration " + i + " produced overlapping plots — a commit escaped the world lock");
        }
    }

    /** Sanity: a claim outside the grown ring still succeeds under the lock. */
    @Test
    void nonIntersectingClaimStillLands() {
        MemStore store = new MemStore();
        Plot existing = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 10, 10);
        store.addPlot(existing);
        Plot far = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Other", "world", 100, 100, 110, 110);

        boolean claimed = ClaimLocks.withWorldLock("world", () -> {
            if (store.isAreaOverlapping(far, "world", 100, 100, 110, 110)) return false;
            store.addPlot(far);
            return true;
        });
        boolean grown = ClaimLocks.withWorldLock("world", () -> {
            if (store.isAreaOverlapping(existing, "world", -5, -5, 15, 15)) return false;
            store.updatePlotBounds(existing, -5, -5, 15, 15);
            return true;
        });

        assertTrue(claimed);
        assertTrue(grown);
        assertFalse(anyOverlap(store));
    }
}
