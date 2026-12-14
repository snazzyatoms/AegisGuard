package com.aegisguard.data;

import com.aegisguard.AegisGuard;
import com.aegisguard.flags.TriState;
import com.aegisguard.scheduler.AegisScheduler;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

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
 * YML mutators mark the store dirty and coalesce onto one async flush.
 * {@link YMLDataStore#flushNow()} is the only synchronous write these tests call.
 *
 * <p>{@link #noMutatorWritesOnCallerThread} is the recurrence guard: a new
 * {@link IDataStore} mutator has to be added here or the guard does not see it.
 */
class YMLDataStoreFlushTest {

    @TempDir Path temp;

    private MockedStatic<Bukkit> bukkit;
    private RecordingWriter writer;
    private Queue<Runnable> tasks;
    private AegisScheduler scheduler;
    private YMLDataStore store;
    private Plot plot;
    private UUID owner;

    @BeforeEach
    void setUp() {
        AegisGuard plugin = mock(AegisGuard.class);
        when(plugin.getDataFolder()).thenReturn(temp.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());

        scheduler = mock(AegisScheduler.class);
        tasks = new ConcurrentLinkedQueue<>();
        when(scheduler.runAsync(any(Runnable.class))).thenAnswer(invocation -> {
            tasks.add(invocation.getArgument(0));
            return AegisScheduler.DispatchResult.ACCEPTED;
        });
        when(plugin.scheduler()).thenReturn(scheduler);

        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getPluginManager).thenReturn(mock(PluginManager.class));
        bukkit.when(Bukkit::getBannedPlayers).thenReturn(Set.of());
        OfflinePlayer offline = mock(OfflinePlayer.class);
        when(offline.getName()).thenReturn("Owner");
        bukkit.when(() -> Bukkit.getOfflinePlayer(any(UUID.class))).thenReturn(offline);

        writer = new RecordingWriter();
        store = new YMLDataStore(plugin, writer);
        owner = UUID.randomUUID();
        plot = plot(owner, 0);
        store.addPlot(plot);
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    @Test
    void removePlotDoesNotWriteOnCallingThread() {
        int scheduled = tasks.size();
        store.removePlot(owner, plot.getPlotId());

        assertEquals(0, writer.calls.get());
        assertNull(store.getPlot(owner, plot.getPlotId()));
        assertTrue(tasks.size() >= scheduled);
        runQueued();
        assertEquals(1, writer.calls.get());
    }

    @Test
    void removeAllPlotsDoesNotWriteOnCallingThread() {
        store.addPlot(plot(owner, 32));
        store.removeAllPlots(owner);

        assertEquals(0, writer.calls.get());
        assertTrue(store.getPlots(owner).isEmpty());
        runQueued();
        assertEquals(1, writer.calls.get());
    }

    @Test
    void rapidMutationsCoalesceIntoOneFlush() {
        for (int i = 1; i <= 8; i++) {
            Plot extra = plot(owner, i * 64);
            extra.setLevel(i);
            store.addPlot(extra);
        }

        assertEquals(0, writer.calls.get());
        assertEquals(1, tasks.size());
        runQueued();
        assertEquals(1, writer.calls.get());
        assertEquals(9, store.getPlots(owner).size());
    }

    @Test
    void reloadedFileOmitsRemovedPlot() {
        Plot kept = plot(owner, 128);
        store.addPlot(kept);
        store.removePlot(owner, plot.getPlotId());
        runQueued();
        assertEquals(1, writer.calls.get());

        AegisGuard plugin = mock(AegisGuard.class);
        when(plugin.getDataFolder()).thenReturn(temp.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.scheduler()).thenReturn(mock(AegisScheduler.class));
        YMLDataStore loaded = new YMLDataStore(plugin);
        loaded.load();

        assertNull(loaded.getPlot(owner, plot.getPlotId()));
        assertEquals(kept.getPlotId(), loaded.getPlot(owner, kept.getPlotId()).getPlotId());
        assertEquals(1, loaded.getPlots(owner).size());
    }

    @Test
    void failedAsyncDispatchDoesNotStickTheFlushGate() {
        runQueued();
        writer.calls.set(0);
        tasks.clear();

        AtomicInteger attempts = new AtomicInteger();
        when(scheduler.runAsync(any(Runnable.class))).thenAnswer(invocation -> {
            if (attempts.getAndIncrement() == 0) {
                return AegisScheduler.DispatchResult.FAILED;
            }
            tasks.add(invocation.getArgument(0));
            return AegisScheduler.DispatchResult.ACCEPTED;
        });

        store.savePlot(plot);
        assertEquals(0, writer.calls.get());
        assertTrue(tasks.isEmpty());

        store.savePlot(plot);
        assertEquals(1, tasks.size());
        runQueued();
        assertEquals(1, writer.calls.get());
    }

    @Test
    void flushNowWritesSynchronously() {
        assertEquals(0, writer.calls.get());

        store.flushNow();

        assertEquals(1, writer.calls.get());
        assertEquals(Thread.currentThread(), writer.threads.get(0));
        assertTrue(tasks.isEmpty() || tasks.size() == 1);
    }

    /**
     * Every public mutator that is allowed to return before disk I/O.
     * {@code save}, {@code saveSync} and {@code savePlotSync} are the durable
     * paths and are intentionally absent.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "add", "save", "remove", "removeAll", "addRole", "removeRole",
            "ownerChange", "ownerRename", "zones", "bounds", "roleFlag",
            "reindex", "create", "removeBanned", "setDirty", "wilderness"
    })
    void noMutatorWritesOnCallerThread(String mutator) {
        int before = writer.calls.get();
        switch (mutator) {
            case "add" -> store.addPlot(plot(owner, 256));
            case "save" -> store.savePlot(plot);
            case "remove" -> store.removePlot(owner, plot.getPlotId());
            case "removeAll" -> store.removeAllPlots(owner);
            case "addRole" -> store.addPlayerRole(plot, UUID.randomUUID(), "farmer");
            case "removeRole" -> {
                UUID member = UUID.randomUUID();
                store.addPlayerRole(plot, member, "farmer");
                store.removePlayerRole(plot, member);
            }
            case "ownerChange" -> store.changePlotOwner(plot, UUID.randomUUID(), "Buyer");
            case "ownerRename" -> store.changePlotOwner(plot, owner, "Renamed");
            case "zones" -> {
                plot.addZone(new Zone(plot, "inn", 0, 64, 0, 4, 70, 4));
                store.savePlot(plot);
            }
            case "bounds" -> store.updatePlotBounds(plot, 0, 0, 31, 31);
            case "roleFlag" -> store.setRoleFlagState(plot, "farmer", "build", TriState.ALLOW);
            case "reindex" -> store.reindexPlot(plot);
            case "create" -> {
                World world = mock(World.class);
                when(world.getName()).thenReturn("world");
                store.createPlot(UUID.randomUUID(),
                        new Location(world, 0, 64, 200),
                        new Location(world, 10, 64, 210));
            }
            case "removeBanned" -> {
                OfflinePlayer banned = mock(OfflinePlayer.class);
                when(banned.getUniqueId()).thenReturn(owner);
                bukkit.when(Bukkit::getBannedPlayers).thenReturn(Set.of(banned));
                store.removeBannedPlots();
            }
            case "setDirty" -> store.setDirty(true);
            case "wilderness" -> {
                store.logWildernessBlock(null, "STONE", "AIR", owner);
                store.revertWildernessBlocks(0L, 1);
            }
            default -> fail("unknown mutator " + mutator);
        }
        assertEquals(before, writer.calls.get(), mutator);
    }

    // ---------------------------------------------------------------
    // #212 — the payer column round-trips through disk
    // ---------------------------------------------------------------

    @Test
    void purchasePayerRoundTripsThroughDisk() {
        UUID payer = UUID.randomUUID();
        plot.recordPurchase(200.0, "VAULT", payer);
        store.savePlot(plot);
        runQueued();

        AegisGuard plugin2 = mock(AegisGuard.class);
        when(plugin2.getDataFolder()).thenReturn(temp.toFile());
        when(plugin2.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin2.scheduler()).thenReturn(mock(AegisScheduler.class));
        YMLDataStore loaded = new YMLDataStore(plugin2);
        loaded.load();

        Plot back = loaded.getPlot(owner, plot.getPlotId());
        assertEquals(payer, back.getPurchasePayer());
        assertEquals(200.0, back.getPurchasePrice());
        assertEquals("VAULT", back.getPurchaseCurrency());
    }

    @Test
    void legacyRecordWithoutPayerLoadsUnboundThenMigrationBinds() {
        // A pre-#212 file has price/currency but no purchase-payer: it must
        // load unbound, and the boot migration binds it to the current owner
        // when no recorded sale proves a handoff.
        plot.restorePurchaseRecord(new Plot.PurchaseRecord(200.0, "VAULT", null));
        store.savePlot(plot);
        runQueued();

        AegisGuard plugin2 = mock(AegisGuard.class);
        when(plugin2.getDataFolder()).thenReturn(temp.toFile());
        when(plugin2.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin2.scheduler()).thenReturn(mock(AegisScheduler.class));
        com.aegisguard.territory.TerritoryLifeService life =
                mock(com.aegisguard.territory.TerritoryLifeService.class);
        when(plugin2.territoryLife()).thenReturn(life);
        YMLDataStore loaded = new YMLDataStore(plugin2);
        loaded.load();

        Plot back = loaded.getPlot(owner, plot.getPlotId());
        assertEquals(200.0, back.getPurchasePrice());
        assertNull(back.getPurchasePayer(), "legacy rows load with no payer bound");

        when(plugin2.store()).thenReturn(loaded);
        when(plugin2.console()).thenReturn(mock(com.aegisguard.util.ConsoleMessages.class));
        com.aegisguard.economy.RefundPayerMigration.run(plugin2);

        assertEquals(owner, back.getPurchasePayer(), "migration binds the legacy row to its owner");
    }

    // ---------------------------------------------------------------
    // #222 — auction listing state round-trips through disk
    // ---------------------------------------------------------------

    private YMLDataStore reloadStore() {
        AegisGuard plugin2 = mock(AegisGuard.class);
        when(plugin2.getDataFolder()).thenReturn(temp.toFile());
        when(plugin2.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin2.scheduler()).thenReturn(mock(AegisScheduler.class));
        YMLDataStore loaded = new YMLDataStore(plugin2);
        loaded.load();
        return loaded;
    }

    @Test
    void auctionListingRoundTripsThroughDisk() {
        UUID bidder = UUID.randomUUID();
        plot.setAuctionStartPrice(100.0);
        plot.setAuctionEndTime(123456789L);
        plot.setForAuction(true);
        plot.setCurrentBid(150.0, bidder);
        plot.setAuctionExtensions(3);
        store.savePlot(plot);
        runQueued();

        YMLDataStore loaded = reloadStore();
        Plot back = loaded.getPlot(owner, plot.getPlotId());
        assertTrue(back.isForAuction());
        assertEquals(100.0, back.getAuctionStartPrice());
        assertEquals(123456789L, back.getAuctionEndTime());
        assertEquals(150.0, back.getCurrentBid());
        assertEquals(bidder, back.getCurrentBidder());
        assertEquals(3, back.getAuctionExtensions());
        assertTrue(loaded.getPlotsForAuction().contains(back),
                "getPlotsForAuction lists live auctions");
    }

    @Test
    void legacyBidWithoutListingLoadsAsStrandedEscrow() {
        // Pre-#222 files wrote only the bid: it must come back as stranded
        // escrow (recoverStrandedEscrow refunds it), not a live auction.
        UUID bidder = UUID.randomUUID();
        plot.setCurrentBid(150.0, bidder);
        store.savePlot(plot);
        runQueued();

        YMLDataStore loaded = reloadStore();
        Plot back = loaded.getPlot(owner, plot.getPlotId());
        assertFalse(back.isForAuction());
        assertEquals(150.0, back.getCurrentBid());
        assertEquals(bidder, back.getCurrentBidder());
        assertTrue(loaded.getPlotsForAuction().isEmpty(),
                "stranded escrow is not a live auction");
    }

    private void runQueued() {
        Runnable task;
        int guard = 0;
        while ((task = tasks.poll()) != null) {
            task.run();
            if (++guard > 8) fail("flush rescheduled without bound");
        }
    }

    private static Plot plot(UUID owner, int x) {
        return new Plot(UUID.randomUUID(), owner, "Owner", "world", x, 0, x + 15, 15);
    }

    private static final class RecordingWriter implements DiskWriter {
        final AtomicInteger calls = new AtomicInteger();
        final List<Thread> threads = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void write(YamlConfiguration cfg, File file) throws IOException {
            calls.incrementAndGet();
            threads.add(Thread.currentThread());
            YMLDataStore.writeAtomically(cfg, file);
        }
    }
}
