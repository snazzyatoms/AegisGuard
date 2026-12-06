package com.aegisguard.util;

import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #131 — the shared cooldown container replacing copy-pasted
 * {@code Map<UUID, Long>} plus {@code pruneIfLarge} helpers.
 */
class CooldownMapTest {

    private static final class ManualClock implements java.util.function.LongSupplier {
        private final AtomicLong now = new AtomicLong(1_000_000L);

        @Override
        public long getAsLong() {
            return now.get();
        }

        void advance(long ms) {
            now.addAndGet(ms);
        }
    }

    @Test
    void tryAcquireGrantsOnceThenDeniesUntilExpiry() {
        ManualClock clock = new ManualClock();
        CooldownMap<UUID> map = new CooldownMap<>(8, 60_000L, clock);
        UUID id = UUID.randomUUID();

        assertTrue(map.tryAcquire(id, 5_000L));
        assertFalse(map.tryAcquire(id, 5_000L));
        assertTrue(map.isCooling(id));

        clock.advance(4_000L);
        assertFalse(map.tryAcquire(id, 5_000L), "still inside the window");

        clock.advance(1_500L);
        assertTrue(map.tryAcquire(id, 5_000L), "expired — free again");
        assertTrue(map.isCooling(id), "the reacquire stamped a fresh deadline");
    }

    @Test
    void remainingReportsTimeLeftOnDeadline() {
        ManualClock clock = new ManualClock();
        CooldownMap<UUID> map = new CooldownMap<>(8, 60_000L, clock);
        UUID id = UUID.randomUUID();

        assertEquals(0L, map.remaining(id));
        map.stamp(id, 10_000L);
        assertEquals(10_000L, map.remaining(id));

        clock.advance(3_000L);
        assertEquals(7_000L, map.remaining(id));

        clock.advance(9_000L);
        assertEquals(0L, map.remaining(id), "past deadline clamps to zero");
        assertFalse(map.isCooling(id));
    }

    @Test
    void lastUsedConventionMeasuresFromMarkAgainstCallerWindow() {
        ManualClock clock = new ManualClock();
        CooldownMap<UUID> map = new CooldownMap<>(8, 60_000L, clock);
        UUID id = UUID.randomUUID();

        assertEquals(0L, map.remaining(id, 30_000L));
        map.mark(id);
        assertEquals(30_000L, map.remaining(id, 30_000L));
        assertTrue(map.isCooling(id, 30_000L));

        clock.advance(10_000L);
        assertEquals(20_000L, map.remaining(id, 30_000L));
        assertEquals(10_000L, map.remaining(id, 20_000L), "window is read-time configurable");

        clock.advance(25_000L);
        assertEquals(0L, map.remaining(id, 30_000L));
    }

    @Test
    void clearDropsOneKeyAndClearAllDropsEverything() {
        CooldownMap<UUID> map = new CooldownMap<>();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        map.stamp(a, 60_000L);
        map.stamp(b, 60_000L);

        map.clear(a);
        assertEquals(0L, map.remaining(a));
        assertTrue(map.isCooling(b));

        map.clear();
        assertEquals(0, map.size());
        assertEquals(0L, map.remaining(b));
    }

    @Test
    void differentKeysDoNotInterfere() {
        ManualClock clock = new ManualClock();
        CooldownMap<UUID> map = new CooldownMap<>(8, 60_000L, clock);
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();

        assertTrue(map.tryAcquire(a, 5_000L));
        assertTrue(map.tryAcquire(b, 20_000L), "other key unaffected");

        clock.advance(10_000L);
        assertTrue(map.tryAcquire(a, 5_000L));
        assertFalse(map.tryAcquire(b, 5_000L), "b still inside its own window");
    }

    @Test
    void pruneKeepsLiveEntriesAndDropsExpiredOnes() {
        ManualClock clock = new ManualClock();
        // Threshold of 4 so the fifth write prunes; horizon 1_000ms.
        CooldownMap<UUID> map = new CooldownMap<>(4, 1_000L, clock);

        UUID live = UUID.randomUUID();
        map.stamp(live, 60_000L);
        for (int i = 0; i < 4; i++) {
            map.stamp(UUID.randomUUID(), 500L); // all expire quickly
        }
        clock.advance(2_000L); // the four short entries are now past expiry + horizon

        map.stamp(UUID.randomUUID(), 60_000L); // triggers prune (size > 4)

        assertTrue(map.isCooling(live), "live deadline survives the prune");
        assertEquals(2, map.size(), "live + newest remain; expired four dropped");
    }

    @Test
    void concurrentTryAcquireGrantsExactlyOnce() throws InterruptedException {
        CooldownMap<UUID> map = new CooldownMap<>();
        UUID id = UUID.randomUUID();
        int threads = 32;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger granted = new AtomicInteger();
        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        go.await();
                        if (map.tryAcquire(id, 30_000L)) granted.incrementAndGet();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            assertTrue(ready.await(10L, TimeUnit.SECONDS));
            go.countDown();
            assertTrue(done.await(10L, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, granted.get(), "exactly one caller wins the window");
        assertTrue(map.isCooling(id));
    }

    @Test
    void nullAndZeroInputsAreNoOps() {
        CooldownMap<UUID> map = new CooldownMap<>();
        assertTrue(map.tryAcquire(null, 5_000L), "null key always free");
        assertEquals(0L, map.remaining(null));
        map.stamp(null, 5_000L);
        map.mark(null);
        map.clear(null);
        assertEquals(0, map.size());
        assertTrue(map.tryAcquire(UUID.randomUUID(), 0L), "non-positive duration grants without stamping");
        assertEquals(0, map.size());
    }
}
