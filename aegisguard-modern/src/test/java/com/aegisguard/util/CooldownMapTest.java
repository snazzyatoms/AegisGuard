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
        // Threshold of 4; base horizon 1 s, but the caller reads live with a
        // 60 s window — the observed window is what protects it.
        CooldownMap<UUID> map = new CooldownMap<>(4, 1_000L, clock);

        UUID live = UUID.randomUUID();
        map.mark(live);
        assertTrue(map.remaining(live, 60_000L) > 0L);
        for (int i = 0; i < 3; i++) {
            map.mark(UUID.randomUUID());
        }
        clock.advance(30_000L); // everything is 30 s in — live still cooling
        map.mark(UUID.randomUUID()); // size 5 > 4 — prune fires

        assertTrue(map.isCooling(live, 60_000L),
                "still-cooling marks survive pruning past the base horizon");
        assertEquals(5, map.size(), "nothing is old enough to drop yet");

        clock.advance(70_000L); // all marks now exceed the 60 s observed window
        map.mark(UUID.randomUUID()); // prune again
        assertEquals(1, map.size(), "every expired entry is dropped");
    }

    @Test
    void pruneNeverDropsAnEntryInsideItsObservedWindow() {
        ManualClock clock = new ManualClock();
        // Tiny default horizon of 10 s — the 30-minute caller window must win.
        CooldownMap<UUID> map = new CooldownMap<>(4, 10_000L, clock);

        UUID protected_ = UUID.randomUUID();
        map.mark(protected_);
        // The caller reads with its configured 30-minute window once — that
        // observation is what protects the mark for the full 30 minutes.
        assertTrue(map.remaining(protected_, 30 * 60_000L) > 0L);

        clock.advance(61_000L); // past the 10 s horizon, still inside 30 min
        for (int i = 0; i < 5; i++) {
            map.mark(UUID.randomUUID()); // fills past the threshold, triggers prune
        }

        assertTrue(map.remaining(protected_, 30 * 60_000L) > 0L,
                "observed-window marks survive pruning while still cooling");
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
