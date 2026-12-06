package com.aegisguard.testkit;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.economy.CurrencyType;
import com.aegisguard.economy.ChargeMode;
import com.aegisguard.scheduler.AegisScheduler;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Keeps the #135 testkit honest: the fake store stores and removes, the
 * immediate scheduler really runs inline, the queued variant drains, the
 * fake economy fails when told to, and {@link TestPlugin} loads the real
 * production config defaults.
 */
class TestKitSmokeTest {

    @TempDir
    Path temp;

    @Test
    void fakeStoreStoresSavesAndRemoves() {
        FakeDataStore store = new FakeDataStore();
        Plot plot = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 16, 16);

        store.addPlot(plot);
        assertSame(plot, store.getPlotById(plot.getPlotId()));
        assertTrue(store.saved().isEmpty(), "addPlot is not a persist");

        store.savePlot(plot);
        store.setDirty(true);
        assertEquals(1, store.saved().size());
        assertEquals(1, store.dirtyMarks());

        store.removePlot(plot.getOwner(), plot.getPlotId());
        assertNull(store.getPlotById(plot.getPlotId()));
        assertEquals(1, store.removed().size());
    }

    @Test
    void immediateSchedulerRunsInline() {
        AegisScheduler scheduler = ImmediateScheduler.immediate();
        AtomicBoolean ran = new AtomicBoolean();
        assertTrue(scheduler.runGlobal(() -> ran.set(true)).accepted());
        assertTrue(ran.get(), "immediate dispatch must run the task now");
    }

    @Test
    void queuedSchedulerDrainsOnDemand() {
        ImmediateScheduler.Queued queued = ImmediateScheduler.queued();
        AtomicBoolean ran = new AtomicBoolean();
        queued.scheduler().runAsync(() -> ran.set(true));
        assertFalse(ran.get(), "queued tasks must wait for drain()");
        assertEquals(1, queued.pending());
        assertEquals(1, queued.drain());
        assertTrue(ran.get());
    }

    @Test
    void fakeEconomyHonorsBalancesAndFailureSwitches() {
        FakeEconomy economy = new FakeEconomy();
        Player player = TestPlayers.player("Rich");
        economy.setBalance(player, 100.0);

        assertTrue(economy.eco().withdraw(player, 40.0, CurrencyType.VAULT, ChargeMode.REFUNDABLE));
        assertEquals(60.0, economy.eco().getBalance(player, CurrencyType.VAULT));

        economy.failDeposits(true);
        assertFalse(economy.eco().depositChecked(player, 5.0, CurrencyType.VAULT));
        assertEquals(60.0, economy.eco().getBalance(player, CurrencyType.VAULT));

        assertEquals(2, economy.calls().size());
        assertTrue(economy.calls().get(0).startsWith("charge "));
    }

    @Test
    void testPluginLoadsProductionConfigDefaults() {
        AegisGuard plugin = TestPlugin.create(temp);
        assertTrue(plugin.getConfig().contains("party.max_size"),
                "the real config.yml ships party.max_size");
        assertNotNull(plugin.cfg());
        assertNotNull(plugin.scheduler());
        assertNotNull(plugin.console());
    }

    @Test
    void testPlayersHaveStableIdsAndPermissions() {
        Player ada = TestPlayers.player("Ada", "aegis.use");
        assertEquals(TestPlayers.player("Ada").getUniqueId(), ada.getUniqueId());
        assertTrue(ada.hasPermission("aegis.use"));
        assertFalse(ada.hasPermission("aegis.admin"));
    }
}
