package com.aegisguard.horizons;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.scheduler.AegisScheduler;
import com.aegisguard.territory.PlotDeletionService;
import com.aegisguard.territory.PlotDeletionService.DeletionReason;
import com.aegisguard.testkit.FakeDataStore;
import com.aegisguard.testkit.TestPlugin;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * #247 — visit and like rows are marked dirty and flushed off the calling
 * thread. Expired visits and deleted plots are pruned; an unexpired visit
 * still blocks a second reward.
 */
class Issue247HorizonLedgerTest {

    private static final long DAY = 86_400_000L;

    @TempDir
    Path temp;

    private MockedStatic<Bukkit> bukkit;
    private AegisGuard plugin;
    private IndexStore store;
    private AegisScheduler scheduler;
    private Queue<Runnable> tasks;
    private GuardingWriter writer;
    private AtomicLong clock;

    @BeforeEach
    void setUp() {
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getItemFactory).thenReturn(mock(ItemFactory.class));
        bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);

        plugin = TestPlugin.create(temp);
        when(plugin.getName()).thenReturn("AegisGuard");
        store = new IndexStore();
        when(plugin.store()).thenReturn(store);

        tasks = new ConcurrentLinkedQueue<>();
        scheduler = mock(AegisScheduler.class);
        when(scheduler.isAccepting()).thenReturn(true);
        when(scheduler.runAsync(any(Runnable.class))).thenAnswer(invocation -> {
            tasks.add(invocation.getArgument(0));
            return AegisScheduler.DispatchResult.ACCEPTED;
        });
        when(plugin.scheduler()).thenReturn(scheduler);

        plugin.getConfig().set("expansions.horizons.enabled", true);
        plugin.getConfig().set("expansions.horizons.unlock_level", 1);
        plugin.getConfig().set("expansions.horizons.renown.unique_visit", 15);
        plugin.getConfig().set("expansions.horizons.renown.unique_like", 75);
        plugin.getConfig().set("expansions.horizons.renown.unique_visit_cooldown_days", 7);

        writer = new GuardingWriter(Thread.currentThread());
        clock = new AtomicLong(1_700_000_000_000L);
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    @Test
    void recordVisitAndRecordLikeNeverWriteOnTheCallingThread() throws Exception {
        HorizonService horizons = open();
        Plot plot = plot();
        UUID visitor = UUID.randomUUID();
        writer.arm();

        ExecutorService pool = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "horizon-ledger-flush");
            thread.setDaemon(true);
            return thread;
        });
        try {
            when(scheduler.runAsync(any(Runnable.class))).thenAnswer(invocation -> {
                pool.execute(invocation.getArgument(0));
                return AegisScheduler.DispatchResult.ACCEPTED;
            });

            AtomicInteger inFlight = new AtomicInteger();
            when(scheduler.runAsync(any(Runnable.class))).thenAnswer(invocation -> {
                Runnable task = invocation.getArgument(0);
                inFlight.incrementAndGet();
                pool.execute(() -> {
                    try {
                        task.run();
                    } finally {
                        inFlight.decrementAndGet();
                    }
                });
                return AegisScheduler.DispatchResult.ACCEPTED;
            });

            horizons.recordVisit(plot, visitor);
            horizons.recordLike(plot, UUID.randomUUID());
            assertEquals(90L, plot.getHorizonRenown());
            awaitIdle(inFlight);
        } finally {
            pool.shutdown();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }

        assertNull(writer.callerViolation.get(),
                "recordVisit/recordLike wrote the ledger on the calling thread");
        assertTrue(writer.calls.get() > 0);
        for (Thread thread : writer.threads) {
            assertEquals("horizon-ledger-flush", thread.getName());
        }
        assertTrue(horizons.containsVisit(plot.getPlotId(), visitor));
        assertEquals(1, readLikes().size());
        assertFalse(tempFile().exists());
    }

    @Test
    void mutationsCoalesceIntoOneAsyncFlush() throws Exception {
        HorizonService horizons = open();
        Plot first = plot();
        Plot second = plot();
        UUID visitor = UUID.randomUUID();
        UUID liker = UUID.randomUUID();
        writer.arm();

        horizons.recordVisit(first, visitor);
        horizons.recordLike(first, liker);
        horizons.recordVisit(second, visitor);

        assertEquals(0, writer.calls.get());
        assertNull(writer.callerViolation.get(),
                "a coalesced flush ran on the calling thread");
        assertEquals(1, tasks.size());
        assertFalse(ledgerFile().exists());

        writer.disarm();
        assertEquals(1, drain());
        assertEquals(1, writer.calls.get());
        assertTrue(horizons.containsVisit(first.getPlotId(), visitor));
        assertTrue(horizons.containsVisit(second.getPlotId(), visitor));
        assertTrue(horizons.containsLike(first.getPlotId(), liker));
        assertEquals(2, readVisits().getKeys(false).size());
        assertEquals(1, readLikes().size());
    }

    @Test
    void shutdownFlushPersistsEntriesTheAsyncFlushHasNotWritten() throws Exception {
        HorizonService horizons = open();
        Plot plot = plot();
        UUID visitor = UUID.randomUUID();
        UUID liker = UUID.randomUUID();
        writer.arm();

        horizons.recordVisit(plot, visitor);
        horizons.recordLike(plot, liker);
        assertEquals(0, writer.calls.get());
        assertEquals(1, tasks.size());
        assertNull(writer.callerViolation.get());

        writer.disarm();
        horizons.save();

        assertEquals(1, writer.calls.get());
        assertEquals(Thread.currentThread(), writer.threads.get(0));
        assertTrue(readVisits().contains(rewardKey(plot, visitor)));
        assertEquals(List.of(rewardKey(plot, liker)), readLikes());

        assertEquals(1, drain());
        assertEquals(1, writer.calls.get(), "the queued flush must not rewrite a clean ledger");

        HorizonService reloaded = open();
        assertTrue(reloaded.containsVisit(plot.getPlotId(), visitor));
        assertTrue(reloaded.containsLike(plot.getPlotId(), liker));
        reloaded.recordVisit(plot, visitor);
        assertEquals(15L + 75L, plot.getHorizonRenown(), "reloaded cooldown still blocks the visit");
    }

    @Test
    void flushPrunesExpiredVisitsAndKeepsActiveCooldowns() throws Exception {
        HorizonService horizons = open();
        Plot plot = plot();
        UUID expiredVisitor = UUID.randomUUID();
        UUID activeVisitor = UUID.randomUUID();

        horizons.recordVisit(plot, expiredVisitor);
        clock.addAndGet(2 * DAY);
        horizons.recordVisit(plot, activeVisitor);
        assertEquals(30L, plot.getHorizonRenown());
        writer.disarm();
        drain();
        assertTrue(readVisits().contains(rewardKey(plot, expiredVisitor)));

        clock.addAndGet(6 * DAY);
        horizons.save();

        assertFalse(horizons.containsVisit(plot.getPlotId(), expiredVisitor));
        assertTrue(horizons.containsVisit(plot.getPlotId(), activeVisitor));
        assertFalse(readVisits().contains(rewardKey(plot, expiredVisitor)));
        assertTrue(readVisits().contains(rewardKey(plot, activeVisitor)));

        horizons.recordVisit(plot, activeVisitor);
        assertEquals(30L, plot.getHorizonRenown(), "the unexpired visit still consumes its cooldown");
        horizons.recordVisit(plot, expiredVisitor);
        assertEquals(45L, plot.getHorizonRenown(), "a pruned visit can earn again");
        assertTrue(horizons.containsVisit(plot.getPlotId(), expiredVisitor));
    }

    @Test
    void loadDropsDeletedPlotEntriesWhenTheIndexIsComplete() throws Exception {
        Plot live = plot();
        UUID gone = UUID.randomUUID();
        UUID visitor = UUID.randomUUID();
        long now = clock.get();
        seed(
                java.util.Map.of(
                        rewardKey(live, visitor), now - DAY,
                        gone + ":" + visitor, now - DAY,
                        rewardKey(live, UUID.randomUUID()), now - (8 * DAY)),
                List.of(gone + ":" + visitor, rewardKey(live, visitor)));

        HorizonService horizons = open();

        assertTrue(horizons.containsVisit(live.getPlotId(), visitor));
        assertTrue(horizons.containsLike(live.getPlotId(), visitor));
        assertFalse(horizons.containsVisit(gone, visitor));
        assertFalse(horizons.containsLike(gone, visitor));

        writer.disarm();
        drain();
        assertTrue(readVisits().contains(rewardKey(live, visitor)));
        assertFalse(readVisits().contains(gone + ":" + visitor));
        assertEquals(List.of(rewardKey(live, visitor)), readLikes());
        assertEquals(1, readVisits().getKeys(false).size(), "the expired live visit is pruned on load");
    }

    @Test
    void loadKeepsDeletedPlotEntriesWhenTheIndexIsIncomplete() throws Exception {
        Plot live = plot();
        UUID gone = UUID.randomUUID();
        UUID visitor = UUID.randomUUID();
        long now = clock.get();
        store.complete = false;
        seed(
                java.util.Map.of(
                        rewardKey(live, visitor), now - DAY,
                        gone + ":" + visitor, now - DAY),
                List.of(gone + ":" + visitor, rewardKey(live, visitor)));

        HorizonService horizons = open();

        assertTrue(horizons.containsVisit(gone, visitor));
        assertTrue(horizons.containsLike(gone, visitor));
        assertTrue(horizons.containsVisit(live.getPlotId(), visitor));
        assertFalse(horizons.isDirty(), "an incomplete index must not rewrite the ledger");

        writer.disarm();
        horizons.save();
        assertTrue(readVisits().contains(gone + ":" + visitor));
        assertTrue(readLikes().contains(gone + ":" + visitor));
    }

    @Test
    void deletingAPlotDropsItsVisitAndLikeEntries() throws Exception {
        HorizonService horizons = open();
        when(plugin.horizons()).thenReturn(horizons);
        Plot kept = plot();
        Plot deleted = plot();
        UUID visitor = UUID.randomUUID();
        UUID liker = UUID.randomUUID();

        horizons.recordVisit(kept, visitor);
        horizons.recordVisit(deleted, visitor);
        horizons.recordLike(deleted, liker);
        horizons.recordLike(kept, liker);
        writer.disarm();
        drain();

        new PlotDeletionService(plugin).delete(deleted, DeletionReason.STAFF, deleted.getOwner());

        assertFalse(horizons.containsVisit(deleted.getPlotId(), visitor));
        assertFalse(horizons.containsLike(deleted.getPlotId(), liker));
        assertTrue(horizons.containsVisit(kept.getPlotId(), visitor));
        assertTrue(horizons.containsLike(kept.getPlotId(), liker));
        assertFalse(store.getAllPlots().contains(deleted));

        drain();
        assertFalse(readVisits().contains(rewardKey(deleted, visitor)));
        assertFalse(readLikes().contains(rewardKey(deleted, liker)));
        assertTrue(readVisits().contains(rewardKey(kept, visitor)));
        assertTrue(readLikes().contains(rewardKey(kept, liker)));
    }

    @Test
    void asyncFlushCannotClobberANewerShutdownSnapshot() throws Exception {
        HorizonService horizons = open();
        Plot plot = plot();
        UUID visitor = UUID.randomUUID();
        UUID liker = UUID.randomUUID();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger paused = new AtomicInteger();
        horizons.setBeforeDiskWrite(() -> {
            if (paused.getAndIncrement() != 0) return;
            entered.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("timed out waiting to resume the stale flush");
                }
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted waiting to resume the stale flush", error);
            }
        });

        ExecutorService pool = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "horizon-ledger-flush");
            thread.setDaemon(true);
            return thread;
        });
        try {
            when(scheduler.runAsync(any(Runnable.class))).thenAnswer(invocation -> {
                pool.execute(invocation.getArgument(0));
                return AegisScheduler.DispatchResult.ACCEPTED;
            });
            horizons.recordVisit(plot, visitor);
            assertTrue(entered.await(5, TimeUnit.SECONDS));

            horizons.recordLike(plot, liker);
            horizons.save();
            release.countDown();
        } finally {
            release.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }

        assertNull(writer.callerViolation.get());
        assertTrue(readVisits().contains(rewardKey(plot, visitor)));
        assertTrue(readLikes().contains(rewardKey(plot, liker)),
                "a stale async snapshot must not replace the shutdown flush");
        assertFalse(tempFile().exists());

        HorizonService reloaded = open();
        assertTrue(reloaded.containsVisit(plot.getPlotId(), visitor));
        assertTrue(reloaded.containsLike(plot.getPlotId(), liker));
    }

    private HorizonService open() {
        return new HorizonService(plugin, writer, clock::get);
    }

    private Plot plot() {
        Plot plot = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 8, 8);
        plot.setLevel(1);
        store.addPlot(plot);
        return plot;
    }

    private void seed(java.util.Map<String, Long> visits, List<String> likes) throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        visits.forEach((key, value) -> yaml.set("visit-rewards." + key, value));
        yaml.set("like-rewards", likes);
        HorizonService.writeAtomically(yaml, ledgerFile());
    }

    private int drain() {
        int ran = 0;
        int guard = 0;
        Runnable task;
        while ((task = tasks.poll()) != null) {
            task.run();
            ran++;
            if (++guard > 8) fail("flush rescheduled without bound");
        }
        return ran;
    }

    private File ledgerFile() {
        return new File(temp.toFile(), "horizon-rewards.yml");
    }

    private File tempFile() {
        return new File(temp.toFile(), "horizon-rewards.yml.tmp");
    }

    private org.bukkit.configuration.ConfigurationSection readVisits() {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(ledgerFile());
        org.bukkit.configuration.ConfigurationSection visits = yaml.getConfigurationSection("visit-rewards");
        assertTrue(visits != null, "visit-rewards missing from " + ledgerFile());
        return visits;
    }

    private List<String> readLikes() {
        return YamlConfiguration.loadConfiguration(ledgerFile()).getStringList("like-rewards");
    }

    private static String rewardKey(Plot plot, UUID playerId) {
        return plot.getPlotId() + ":" + playerId;
    }

    private static void awaitIdle(AtomicInteger inFlight) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (inFlight.get() != 0 && System.nanoTime() < deadline) {
            Thread.sleep(10L);
        }
        if (inFlight.get() != 0) fail("ledger flush did not finish");
    }

    private static final class IndexStore extends FakeDataStore {
        private boolean complete = true;

        @Override
        public boolean isPlotIndexComplete() {
            return complete;
        }
    }

    /**
     * Throws when a ledger write runs on the test thread while armed, which is
     * the window around {@code recordVisit} / {@code recordLike}.
     */
    private static final class GuardingWriter implements RewardLedgerWriter {
        private final Thread caller;
        private final AtomicBoolean armed = new AtomicBoolean();
        final AtomicInteger calls = new AtomicInteger();
        final AtomicReference<Throwable> callerViolation = new AtomicReference<>();
        final List<Thread> threads = java.util.Collections.synchronizedList(new ArrayList<>());

        private GuardingWriter(Thread caller) {
            this.caller = caller;
        }

        void arm() {
            armed.set(true);
        }

        void disarm() {
            armed.set(false);
        }

        @Override
        public void write(YamlConfiguration yaml, File destination) throws IOException {
            threads.add(Thread.currentThread());
            if (armed.get() && Thread.currentThread() == caller) {
                IllegalStateException error = new IllegalStateException(
                        "Horizon reward ledger write on the calling thread");
                callerViolation.compareAndSet(null, error);
                throw error;
            }
            calls.incrementAndGet();
            HorizonService.writeAtomically(yaml, destination);
        }
    }
}
