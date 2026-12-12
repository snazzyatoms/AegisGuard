package com.aegisguard.expansions;

import com.aegisguard.AegisGuard;
import com.aegisguard.claim.ClaimLocks;
import com.aegisguard.config.AGConfig;
import com.aegisguard.data.Plot;
import com.aegisguard.testkit.FakeDataStore;
import org.bukkit.configuration.file.FileConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #186 — {@code applyExpansion}'s re-check and bounds commit run under the
 * per-world claim lock, so a concurrent claim can't pass its own scan in
 * between (the pre-fix race).
 */
class ExpansionApplyLockTest {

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

    private ExpansionRequestManager manager;
    private MemStore store;

    @BeforeEach
    void setUp() {
        FileConfiguration raw = mock(FileConfiguration.class);
        when(raw.getInt(eq("expansions.buffer_zone"), anyInt())).thenReturn(0); // no buffer: tight race
        AGConfig cfg = mock(AGConfig.class);
        when(cfg.raw()).thenReturn(raw);

        AegisGuard plugin = mock(AegisGuard.class);
        store = new MemStore();
        when(plugin.store()).thenReturn(store);
        when(plugin.cfg()).thenReturn(cfg);
        when(plugin.claimBlocks()).thenReturn(null);

        manager = new ExpansionRequestManager(plugin);
    }

    private static boolean anyOverlap(MemStore store) {
        List<Plot> plots = new ArrayList<>(store.getAllPlots());
        for (int i = 0; i < plots.size(); i++) {
            for (int j = i + 1; j < plots.size(); j++) {
                Plot a = plots.get(i);
                Plot b = plots.get(j);
                if (a.getX1() <= b.getX2() && a.getX2() >= b.getX1()
                        && a.getZ1() <= b.getZ2() && a.getZ2() >= b.getZ1()) return true;
            }
        }
        return false;
    }

    @Test
    void applyExpansionAndClaimNeverOverlap() {
        for (int i = 0; i < 200; i++) {
            store = new MemStore();
            // rebuild the manager against the fresh store
            FileConfiguration raw = mock(FileConfiguration.class);
            when(raw.getInt(eq("expansions.buffer_zone"), anyInt())).thenReturn(0);
            AGConfig cfg = mock(AGConfig.class);
            when(cfg.raw()).thenReturn(raw);
            AegisGuard plugin = mock(AegisGuard.class);
            when(plugin.store()).thenReturn(store);
            when(plugin.cfg()).thenReturn(cfg);
            manager = new ExpansionRequestManager(plugin);

            // 0..10 plot expanding to radius 10 → -5..15; the claim box
            // intersects the grown ring only.
            Plot existing = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 10, 10);
            store.addPlot(existing);
            Plot incoming = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Other", "world", 11, 11, 20, 20);

            CountDownLatch start = new CountDownLatch(1);
            Thread expander = new Thread(() -> {
                await(start);
                manager.applyExpansion(existing, 10);
            });
            Thread claim = new Thread(() -> {
                await(start);
                ClaimLocks.withWorldLock("world", () -> {
                    if (store.isAreaOverlapping(incoming, "world", 11, 11, 20, 20)) return false;
                    store.addPlot(incoming);
                    return true;
                });
            });
            expander.start();
            claim.start();
            start.countDown();
            try {
                expander.join(5_000);
                claim.join(5_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            assertFalse(anyOverlap(store),
                    "iteration " + i + " produced overlapping plots — applyExpansion escaped the lock");
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
