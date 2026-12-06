package com.aegisguard.data;

import com.aegisguard.AegisGuard;
import com.aegisguard.scheduler.AegisScheduler;
import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * Plot deletion notifies listeners after the store has dropped the plot and
 * released {@code ioLock}, so a listener can re-enter the store.
 */
class YMLDataStoreRemoveEventTest {

    @TempDir Path temp;

    private MockedStatic<Bukkit> bukkit;
    private YMLDataStore store;
    private final AtomicInteger events = new AtomicInteger();
    private final AtomicBoolean blocked = new AtomicBoolean();

    @BeforeEach
    void setUp() {
        AegisGuard plugin = mock(AegisGuard.class);
        when(plugin.getDataFolder()).thenReturn(temp.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        AegisScheduler scheduler = mock(AegisScheduler.class);
        when(scheduler.runAsync(any(Runnable.class))).thenReturn(AegisScheduler.DispatchResult.ACCEPTED);
        when(plugin.scheduler()).thenReturn(scheduler);

        PluginManager plugins = mock(PluginManager.class);
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getPluginManager).thenReturn(plugins);
        doAnswer(invocation -> {
            Event event = invocation.getArgument(0);
            if (!(event instanceof com.aegisguard.api.events.PlotDeleteEvent)) return null;
            events.incrementAndGet();
            CountDownLatch entered = new CountDownLatch(1);
            Thread callback = new Thread(() -> {
                synchronized (store.ioLock) {
                    store.getAllPlots();
                }
                entered.countDown();
            }, "plot-delete-callback");
            callback.start();
            try {
                if (!entered.await(1, TimeUnit.SECONDS)) {
                    blocked.set(true);
                }
            } catch (InterruptedException interrupted) {
                blocked.set(true);
                Thread.currentThread().interrupt();
            }
            return null;
        }).when(plugins).callEvent(any(Event.class));

        store = new YMLDataStore(plugin, (cfg, file) -> { });
    }

    @AfterEach
    void tearDown() {
        bukkit.close();
    }

    @Test
    void removeAllPlotsFiresOneEventPerPlotOutsideIoLock() {
        UUID owner = UUID.randomUUID();
        store.addPlot(plot(owner, 0));
        store.addPlot(plot(owner, 32));
        store.addPlot(plot(owner, 64));

        store.removeAllPlots(owner);

        assertEquals(3, events.get());
        assertFalse(blocked.get(), "PlotDeleteEvent ran while ioLock was held");
        assertTrue(store.getPlots(owner).isEmpty());
    }

    @Test
    void removePlotFiresOneEventOutsideIoLock() {
        UUID owner = UUID.randomUUID();
        Plot plot = plot(owner, 0);
        store.addPlot(plot);

        store.removePlot(owner, plot.getPlotId());

        assertEquals(1, events.get());
        assertFalse(blocked.get(), "PlotDeleteEvent ran while ioLock was held");
        assertTrue(store.getPlots(owner).isEmpty());
    }

    private static Plot plot(UUID owner, int x) {
        return new Plot(UUID.randomUUID(), owner, "Owner", "world", x, 0, x + 15, 15);
    }
}
