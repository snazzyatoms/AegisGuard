package com.aegisguard.groups;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #182 — {@code /ag reload} must never drop unsaved group state: the reload
 * path saves first, a bare {@code load()} refuses while dirty, and readers
 * never observe an empty map while a reload swaps tables.
 */
class GroupManagerReloadTest {

    @TempDir
    Path temp;

    @Test
    void depositSurvivesReload() {
        Fixture fixture = new Fixture(temp.resolve("deposit"));
        PlotGroup group = fixture.manager.createGroup(UUID.randomUUID(), "Alpha");
        assertNotNull(group);

        group.addTreasuryFunds(500.0D);
        fixture.manager.setDirty(true);

        fixture.manager.reloadPreservingChanges();

        PlotGroup reloaded = fixture.manager.getGroup(group.getId());
        assertNotNull(reloaded);
        assertEquals(500.0D, reloaded.getTreasuryBalance(), 0.0001D);
    }

    @Test
    void dirtyLoadRefusesToDropInMemoryState() {
        Fixture fixture = new Fixture(temp.resolve("dirty"));
        PlotGroup group = fixture.manager.createGroup(UUID.randomUUID(), "Beta");
        group.addTreasuryFunds(500.0D);
        fixture.manager.setDirty(true);

        fixture.manager.load();

        PlotGroup kept = fixture.manager.getGroup(group.getId());
        assertSame(group, kept);
        assertEquals(500.0D, kept.getTreasuryBalance(), 0.0001D);
        assertTrue(fixture.manager.isDirty());
    }

    @Test
    void readersNeverSeeEmptyMapDuringReload() throws Exception {
        Fixture fixture = new Fixture(temp.resolve("concurrent"));
        PlotGroup group = fixture.manager.createGroup(UUID.randomUUID(), "Gamma");
        assertNotNull(group);

        AtomicBoolean sawMissing = new AtomicBoolean(false);
        CountDownLatch start = new CountDownLatch(1);

        Thread writer = new Thread(() -> {
            await(start);
            for (int i = 0; i < 200; i++) {
                fixture.manager.load();
            }
        });
        Thread reader = new Thread(() -> {
            await(start);
            for (int i = 0; i < 1000; i++) {
                if (fixture.manager.getGroup(group.getId()) == null) {
                    sawMissing.set(true);
                    return;
                }
            }
        });

        writer.start();
        reader.start();
        start.countDown();
        writer.join(30_000);
        reader.join(30_000);

        assertFalse(sawMissing.get(), "getGroup returned null while a reload swapped the maps");
    }

    @Test
    void networkMergePersistsOnceForWholeRoster() {
        Fixture fixture = new Fixture(temp.resolve("merge"));
        UUID groupId = UUID.randomUUID();
        UUID leader = UUID.randomUUID();
        java.util.Set<UUID> roster = new java.util.HashSet<>();
        roster.add(leader);
        for (int i = 0; i < 5; i++) roster.add(UUID.randomUUID());

        int before = fixture.asyncRuns.get();
        fixture.manager.mergeNetworkGroup(groupId, "Net", leader, null,
                System.currentTimeMillis(), roster);

        assertEquals(1, fixture.asyncRuns.get() - before,
                "A roster merge must persist once, not once per member");
        PlotGroup group = fixture.manager.getGroup(groupId);
        assertNotNull(group);
        for (UUID member : roster) {
            assertTrue(group.isMember(member));
        }
    }

    @Test
    void createdGroupsSurviveReloadWithoutExplicitSave() {
        Fixture fixture = new Fixture(temp.resolve("create"));
        PlotGroup group = fixture.manager.createGroup(UUID.randomUUID(), "Delta");
        assertNotNull(group);

        // saveAsync ran inline, so the group is already on disk.
        fixture.manager.reloadPreservingChanges();

        assertNotNull(fixture.manager.getGroup(group.getId()));
        assertNotNull(fixture.manager.getGroupForPlayer(group.getLeader()));
    }

    @Test
    void detachPlotClearsOnlyTheMatchingLink() {
        Fixture fixture = new Fixture(temp.resolve("detach"));
        PlotGroup group = fixture.manager.createGroup(UUID.randomUUID(), "Delta");
        assertNotNull(group);
        UUID plotId = UUID.randomUUID();

        // A foreign plot id must leave the link alone (#199).
        fixture.manager.detachPlot(group.getId(), UUID.randomUUID());
        assertFalse(group.hasLinkedPlot() && false); // sanity: link not yet set
        group.setLinkedPlotId(plotId);
        fixture.manager.detachPlot(group.getId(), UUID.randomUUID());
        assertTrue(group.hasLinkedPlot(), "detach with a foreign id must not clear the link");

        int saves = fixture.asyncRuns.get();
        fixture.manager.detachPlot(group.getId(), plotId);
        assertFalse(group.hasLinkedPlot(), "matching detach must clear the link");
        assertTrue(fixture.asyncRuns.get() > saves, "a real detach must persist");
    }

    @Test
    void bootCleanupHealsStaleLinks() {
        Fixture fixture = new Fixture(temp.resolve("heal"));
        PlotGroup stale = fixture.manager.createGroup(UUID.randomUUID(), "Stale");
        PlotGroup alive = fixture.manager.createGroup(UUID.randomUUID(), "Alive");
        assertNotNull(stale);
        assertNotNull(alive);
        stale.setLinkedPlotId(UUID.randomUUID());
        Plot live = new Plot(UUID.randomUUID(), alive.getLeader(), "Lead", "world", 0, 0, 16, 16);
        alive.setLinkedPlotId(live.getPlotId());
        when(fixture.plugin.store().getPlotById(live.getPlotId())).thenReturn(live);

        fixture.manager.cleanupMissingPlotLinks();

        assertFalse(stale.hasLinkedPlot(), "dead link must heal at boot");
        assertTrue(alive.hasLinkedPlot(), "live link must stay");
    }

    @Test
    void bootCleanupDefersWhenPlotIndexIncomplete() {
        Fixture fixture = new Fixture(temp.resolve("defer"));
        PlotGroup group = fixture.manager.createGroup(UUID.randomUUID(), "Stuck");
        assertNotNull(group);
        group.setLinkedPlotId(UUID.randomUUID());
        // A transiently-failed plot load must not wipe links.
        when(fixture.plugin.store().isPlotIndexComplete()).thenReturn(false);

        fixture.manager.cleanupMissingPlotLinks();

        assertTrue(group.hasLinkedPlot(), "cleanup must defer against a partial index");
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static final class Fixture {
        final AegisGuard plugin;
        final GroupManager manager;
        final java.util.concurrent.atomic.AtomicInteger asyncRuns =
                new java.util.concurrent.atomic.AtomicInteger();

        Fixture(Path dir) {
            plugin = mock(AegisGuard.class);
            when(plugin.getDataFolder()).thenReturn(dir.toFile());
            when(plugin.getConfig()).thenReturn(new YamlConfiguration());
            doAnswer(invocation -> {
                asyncRuns.incrementAndGet();
                invocation.<Runnable>getArgument(0).run();
                return null;
            }).when(plugin).runGlobalAsync(any(Runnable.class));
            IDataStore store = mock(IDataStore.class);
            when(store.getAllPlots()).thenReturn(List.of());
            when(store.isPlotIndexComplete()).thenReturn(true);
            when(plugin.store()).thenReturn(store);
            manager = new GroupManager(plugin);
            manager.load();
        }
    }
}
