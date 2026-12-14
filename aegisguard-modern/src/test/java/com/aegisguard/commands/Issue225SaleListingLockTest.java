package com.aegisguard.commands;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.market.PlotAuctionService;
import com.aegisguard.testkit.FakeDataStore;
import com.aegisguard.testkit.FakeEconomy;
import com.aegisguard.testkit.TestPlugin;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #225 review — /ag sell and /ag unsell take the same plot lock as the buy
 * confirm, so a seller on another region cannot reprice between the price
 * check and the withdraw.
 */
class Issue225SaleListingLockTest {

    private Path temp;
    private AegisGuard plugin;
    private PlotAuctionService auctions;
    private Plot plot;
    private Player owner;
    private MarketCommands commands;

    @BeforeEach
    void setUp() throws Exception {
        temp = Files.createTempDirectory("sale-lock");
        plugin = TestPlugin.create(temp, new FakeEconomy());
        FakeDataStore store = new FakeDataStore();
        when(plugin.store()).thenReturn(store);
        auctions = new PlotAuctionService(plugin);
        when(plugin.auctions()).thenReturn(auctions);

        UUID ownerId = UUID.randomUUID();
        plot = new Plot(UUID.randomUUID(), ownerId, "Seller", "world", 0, 0, 15, 15);
        plot.setForSale(true, 100.0D);
        store.addPlot(plot);

        World world = mock(World.class);
        when(world.getName()).thenReturn("world");
        owner = mock(Player.class);
        when(owner.getUniqueId()).thenReturn(ownerId);
        when(owner.getLocation()).thenReturn(new Location(world, 1, 64, 1));
        commands = new MarketCommands(plugin);
    }

    @AfterEach
    void tearDown() {
        if (plot != null && auctions != null) auctions.unlockPlot(plot.getPlotId());
    }

    @Test
    void sellIsRefusedWhileThePlotLockIsHeld() throws Exception {
        assertTrue(auctions.tryLockPlot(plot.getPlotId()));
        try {
            runOnOtherThread(() -> commands.handleSell(owner, new String[]{"sell", "250"}));
            assertEquals(100.0D, plot.getSalePrice(), "a reprice must wait until the sale lock is free");
            assertTrue(plot.isForSale());
        } finally {
            auctions.unlockPlot(plot.getPlotId());
        }
        commands.handleSell(owner, new String[]{"sell", "250"});
        assertEquals(250.0D, plot.getSalePrice());
        assertTrue(plot.isForSale());
    }

    @Test
    void unsellIsRefusedWhileThePlotLockIsHeld() throws Exception {
        assertTrue(auctions.tryLockPlot(plot.getPlotId()));
        try {
            runOnOtherThread(() -> commands.handleUnsell(owner));
            assertTrue(plot.isForSale(), "unsell must not clear a listing while a purchase holds the lock");
            assertEquals(100.0D, plot.getSalePrice());
        } finally {
            auctions.unlockPlot(plot.getPlotId());
        }
        commands.handleUnsell(owner);
        assertFalse(plot.isForSale());
        assertEquals(0.0D, plot.getSalePrice());
    }

    private static void runOnOtherThread(Runnable body) throws Exception {
        ExecutorService one = Executors.newSingleThreadExecutor();
        try {
            one.submit(body).get(3, TimeUnit.SECONDS);
        } finally {
            one.shutdownNow();
        }
    }
}
