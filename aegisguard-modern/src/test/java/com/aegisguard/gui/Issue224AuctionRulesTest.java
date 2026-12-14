package com.aegisguard.gui;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.data.YMLDataStore;
import com.aegisguard.gui.BidConfirmGUI.BidConfirmHolder;
import com.aegisguard.gui.PlotAuctionGUI.BidResult;
import com.aegisguard.market.PinnedQuote;
import com.aegisguard.market.PlotAuctionService;
import com.aegisguard.market.PlotAuctionService.CancelStatus;
import com.aegisguard.testkit.FakeDataStore;
import com.aegisguard.testkit.FakeEconomy;
import com.aegisguard.testkit.ImmediateScheduler;
import com.aegisguard.testkit.TestPlugin;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #224 — anti-snipe, cancel rules, fee disclosure, time limits, bid confirm,
 * concurrent bids, and a restart in the middle of an auction.
 */
class Issue224AuctionRulesTest {

    private static final long NOW = 1_700_000_000_000L;
    private static final long DAY = 86_400_000L;
    private static final Field BUKKIT_SERVER = bukkitServerField();

    private MockedStatic<Bukkit> bukkit;
    private Path temp;
    private FakeEconomy economy;
    private AegisGuard plugin;
    private FakeDataStore store;
    private PlotAuctionService auctions;
    private PlotAuctionGUI gui;
    private BidConfirmGUI confirm;
    private World world;

    private UUID sellerId;
    private UUID bidderId;
    private Player bidder;

    @BeforeEach
    void setUp() throws Exception {
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getItemFactory).thenReturn(mock(org.bukkit.inventory.ItemFactory.class));
        bukkit.when(Bukkit::getPluginManager).thenReturn(mock(PluginManager.class));
        bukkit.when(Bukkit::getBannedPlayers).thenReturn(Set.of());
        bukkit.when(() -> Bukkit.getOfflinePlayer(any(UUID.class))).thenAnswer(inv -> offline(inv.getArgument(0)));
        Server server = mock(Server.class);
        when(server.getItemFactory()).thenReturn(mock(org.bukkit.inventory.ItemFactory.class));
        when(server.getOfflinePlayer(any(UUID.class))).thenAnswer(inv -> offline(inv.getArgument(0)));
        when(server.getPluginManager()).thenReturn(mock(PluginManager.class));
        when(server.getBannedPlayers()).thenReturn(Set.of());
        BUKKIT_SERVER.set(null, server);

        temp = Files.createTempDirectory("auction224");
        economy = new FakeEconomy();
        plugin = TestPlugin.create(temp, economy);
        store = TestPlugin.store(plugin);
        auctions = new PlotAuctionService(plugin);
        when(plugin.auctions()).thenReturn(auctions);
        gui = new PlotAuctionGUI(plugin);
        confirm = new BidConfirmGUI(plugin);

        world = mock(World.class);
        when(world.getName()).thenReturn("auction-world");
        sellerId = UUID.randomUUID();
        bidderId = UUID.randomUUID();
        bidder = player(bidderId, "Bidder");
        economy.setBalance(bidder, 1_000);
    }

    @AfterEach
    void tearDown() throws Exception {
        BUKKIT_SERVER.set(null, null);
        if (bukkit != null) bukkit.close();
    }

    @Test
    void antiSnipeExtendsOncePerLateBidAndStopsAtMax() {
        plugin.getConfig().set("auction.anti_snipe.enabled", true);
        plugin.getConfig().set("auction.anti_snipe.window_seconds", 120);
        plugin.getConfig().set("auction.anti_snipe.extend_seconds", 120);
        plugin.getConfig().set("auction.anti_snipe.max_extensions", 2);

        Plot plot = auction(NOW + 60_000L);
        assertFalse(auctions.applyAntiSnipe(plot, NOW - DAY), "a bid outside the window does not extend");
        assertFalse(auctions.applyAntiSnipe(plot, plot.getAuctionEndTime() - 120_000L),
                "remaining equal to the window is not inside it");

        assertTrue(auctions.applyAntiSnipe(plot, plot.getAuctionEndTime() - 119_999L));
        assertEquals(NOW + 60_000L + 120_000L, plot.getAuctionEndTime());
        assertEquals(1, plot.getAuctionExtensions());
        long once = plot.getAuctionEndTime();
        assertFalse(auctions.applyAntiSnipe(plot, NOW), "the same instant is outside the new window");

        assertTrue(auctions.applyAntiSnipe(plot, once - 1_000L));
        assertEquals(2, plot.getAuctionExtensions());
        assertEquals(once + 120_000L, plot.getAuctionEndTime());
        long capped = plot.getAuctionEndTime();
        assertFalse(auctions.applyAntiSnipe(plot, capped - 1_000L));
        assertEquals(2, plot.getAuctionExtensions());
        assertEquals(capped, plot.getAuctionEndTime());

        plugin.getConfig().set("auction.anti_snipe.enabled", false);
        Plot quiet = auction(NOW + 1_000L);
        assertFalse(auctions.applyAntiSnipe(quiet, NOW));
        assertEquals(0, quiet.getAuctionExtensions());
    }

    @Test
    void lateBidPersistsTheExtensionBeforeTheOutbidRefund() {
        plugin.getConfig().set("auction.anti_snipe.window_seconds", 120);
        plugin.getConfig().set("auction.anti_snipe.extend_seconds", 90);
        plugin.getConfig().set("auction.anti_snipe.max_extensions", 10);
        UUID previousId = UUID.randomUUID();
        Plot plot = auction(NOW + 30_000L);
        plot.setCurrentBid(100, previousId);
        store.addPlot(plot);
        double balanceBeforeRefund = economy.balanceOf(previousId);

        PinnedQuote quote = PinnedQuote.pin(plot.getPlotId(), bidderId, 150, NOW, 60_000L);
        assertEquals(BidResult.ACCEPTED, gui.confirmBid(bidder, plot, quote, 100, previousId, true, NOW));

        assertEquals(150, plot.getCurrentBid());
        assertEquals(bidderId, plot.getCurrentBidder());
        assertEquals(1, plot.getAuctionExtensions());
        assertEquals(NOW + 30_000L + 90_000L, plot.getAuctionEndTime());
        assertTrue(store.saved().contains(plot.getPlotId()));
        assertEquals(balanceBeforeRefund + 100, economy.balanceOf(previousId));
        assertEquals(850, economy.balanceOf(bidderId));
        assertEquals(1, chargesOf(bidderId));
        assertEquals(1, depositsOf(previousId));
    }

    @Test
    void saveFailureRefundsTheNewBidderOnceAndRestoresTheClock() {
        Plot plot = auction(NOW + 30_000L);
        UUID previousId = UUID.randomUUID();
        plot.setCurrentBid(80, previousId);
        plot.setAuctionExtensions(2);
        BoomStore boom = new BoomStore();
        boom.addPlot(plot);
        when(plugin.store()).thenReturn(boom);

        PinnedQuote quote = PinnedQuote.pin(plot.getPlotId(), bidderId, 130, NOW, 60_000L);
        assertEquals(BidResult.FAILED, gui.confirmBid(bidder, plot, quote, 80, previousId, true, NOW));

        assertEquals(80, plot.getCurrentBid());
        assertEquals(previousId, plot.getCurrentBidder());
        assertEquals(NOW + 30_000L, plot.getAuctionEndTime());
        assertEquals(2, plot.getAuctionExtensions());
        assertEquals(1_000, economy.balanceOf(bidderId));
        assertEquals(0, depositsOf(previousId));
        assertEquals(PinnedQuote.State.CONSUMED, quote.state());
        assertEquals(BidResult.CANCELLED, gui.confirmBid(bidder, plot, quote, 80, previousId, true, NOW));
        assertEquals(1, chargesOf(bidderId));
    }

    @Test
    void rejectedWithdrawReopensAndChargesNothing() {
        Plot plot = auction(NOW + DAY);
        plot.setCurrentBid(100, UUID.randomUUID());
        store.addPlot(plot);
        economy.failCharges(true);
        PinnedQuote quote = PinnedQuote.pin(plot.getPlotId(), bidderId, 150, NOW, 60_000L);

        assertEquals(BidResult.REJECTED, gui.confirmBid(bidder, plot, quote, 100, plot.getCurrentBidder(), true, NOW));
        assertEquals(PinnedQuote.State.OPEN, quote.state());
        assertEquals(1_000, economy.balanceOf(bidderId));
        assertEquals(100, plot.getCurrentBid());

        economy.failCharges(false);
        assertEquals(BidResult.ACCEPTED, gui.confirmBid(bidder, plot, quote, 100, plot.getCurrentBidder(), true, NOW));
        assertEquals(850, economy.balanceOf(bidderId));
        assertEquals(150, plot.getCurrentBid());
    }

    @Test
    void confirmRefusesWhenTheBidChangedAndDoesNotCharge() {
        UUID previous = UUID.randomUUID();
        Plot plot = auction(NOW + DAY);
        plot.setCurrentBid(100, previous);
        store.addPlot(plot);
        PinnedQuote quote = PinnedQuote.pin(plot.getPlotId(), bidderId, 150, NOW, 60_000L);
        plot.setCurrentBid(150, UUID.randomUUID());

        assertEquals(BidResult.CHANGED, gui.confirmBid(bidder, null, quote, 100, previous, true, NOW));
        assertTrue(economy.calls().isEmpty());
        assertEquals(1_000, economy.balanceOf(bidderId));
        assertEquals(150, plot.getCurrentBid());
        assertEquals(PinnedQuote.State.CONSUMED, quote.state());
    }

    @Test
    void insufficientFundsLeavesTheQuoteOpen() {
        Plot plot = auction(NOW + DAY);
        plot.setCurrentBid(100, UUID.randomUUID());
        store.addPlot(plot);
        economy.setBalance(bidder, 10);
        PinnedQuote quote = PinnedQuote.pin(plot.getPlotId(), bidderId, 150, NOW, 60_000L);

        assertEquals(BidResult.INSUFFICIENT, gui.confirmBid(bidder, plot, quote, 100, plot.getCurrentBidder(), true, NOW));
        assertEquals(PinnedQuote.State.OPEN, quote.state());
        assertTrue(economy.calls().isEmpty());

        economy.setBalance(bidder, 1_000);
        assertEquals(BidResult.ACCEPTED, gui.confirmBid(bidder, plot, quote, 100, plot.getCurrentBidder(), true, NOW));
        assertEquals(850, economy.balanceOf(bidderId));
    }

    @Test
    void rightClickOpensConfirmAndDoesNotCharge() {
        Plot plot = auction(NOW + DAY);
        store.addPlot(plot);
        GUIManager menus = mock(GUIManager.class);
        BidConfirmGUI screen = mock(BidConfirmGUI.class);
        when(plugin.gui()).thenReturn(menus);
        when(menus.bidConfirm()).thenReturn(screen);

        gui.handleClick(bidder, rightClick(), new PlotAuctionGUI.PlotAuctionHolder(List.of(plot), 0));

        verify(screen).open(bidder, plot, 0);
        verify(economy.eco(), never()).withdraw(any(), anyDouble(), any(), any());
        assertEquals(1_000, economy.balanceOf(bidderId));
    }

    @Test
    void cancelRemovesTheQuoteFromTheOpenSet() {
        Plot plot = auction(NOW + DAY);
        PinnedQuote quote = PinnedQuote.pin(plot.getPlotId(), bidderId, 100, NOW, 60_000L);
        confirm.remember(quote);
        assertEquals(quote, confirm.tracked(bidderId));

        confirm.cancel(bidder, new BidConfirmHolder(quote, 0, null, 0), true);

        assertNull(confirm.tracked(bidderId));
        assertEquals(PinnedQuote.State.CANCELLED, quote.state());
        assertEquals(BidResult.CANCELLED, gui.confirmBid(bidder, plot, quote, 0, null, true, NOW));
        assertTrue(economy.calls().isEmpty());
    }

    @Test
    void scheduledExpiryDropsTheQuoteWithoutCharging() {
        ImmediateScheduler.Queued queued = ImmediateScheduler.queued();
        when(plugin.scheduler()).thenReturn(queued.scheduler());
        Plot plot = auction(NOW + DAY);
        PinnedQuote quote = PinnedQuote.pin(plot.getPlotId(), bidderId, 100, NOW, 60_000L);
        confirm.remember(quote);

        confirm.scheduleExpiry(bidder, quote);

        assertEquals(1, queued.pending());
        assertEquals(PinnedQuote.State.OPEN, quote.state());
        queued.drain();
        assertEquals(PinnedQuote.State.EXPIRED, quote.state());
        assertNull(confirm.tracked(bidderId));
        verify(queued.scheduler()).runEntityLater(eq(bidder), any(Runnable.class), any(Runnable.class), eq(1_200L));
        assertTrue(economy.calls().isEmpty());
    }

    @Test
    void ownerCannotCancelOnceABidExists() {
        Plot plot = auction(NOW + DAY);
        plot.setCurrentBid(40, bidderId);
        assertEquals(CancelStatus.HAS_BIDS, auctions.cancel(plot, false, NOW).status);
        assertTrue(plot.isForAuction());
        assertEquals(40, plot.getCurrentBid());
        assertTrue(economy.calls().isEmpty());
    }

    @Test
    void ownerCanCancelWithNoBidsAndCannotCancelNearTheEnd() {
        plugin.getConfig().set("auction.cancel.min_remaining_seconds", 120);
        Plot early = auction(NOW + 121_000L);
        assertEquals(CancelStatus.CLEARED, auctions.cancel(early, false, NOW).status);
        assertFalse(early.isForAuction());

        Plot exact = auction(NOW + 120_000L);
        assertEquals(CancelStatus.CLEARED, auctions.cancel(exact, false, NOW).status);

        Plot close = auction(NOW + 119_999L);
        assertEquals(CancelStatus.TOO_LATE, auctions.cancel(close, false, NOW).status);
        assertTrue(close.isForAuction());
        assertTrue(economy.calls().isEmpty());
    }

    @Test
    void ownerCannotCancelAfterTheAuctionHasEnded() {
        plugin.getConfig().set("auction.cancel.allow_with_bids", true);
        plugin.getConfig().set("auction.cancel.min_remaining_seconds", 0);
        economy.setBalance(bidder, 0);

        Plot ended = auction(NOW);
        ended.setCurrentBid(90, bidderId);
        assertEquals(CancelStatus.TOO_LATE, auctions.cancel(ended, false, NOW).status);

        Plot past = auction(NOW - 1_000L);
        past.setCurrentBid(90, bidderId);
        assertEquals(CancelStatus.TOO_LATE, auctions.cancel(past, false, NOW).status);
        assertTrue(past.isForAuction());
        assertEquals(90, past.getCurrentBid());
        assertTrue(economy.calls().isEmpty());

        assertEquals(CancelStatus.CLEARED, auctions.cancel(past, true, NOW).status);
        assertFalse(past.isForAuction());
        assertEquals(90, economy.balanceOf(bidderId));
        assertEquals(1, depositsOf(bidderId));
    }

    @Test
    void adminCancelRefundsABidNearTheEndExactlyOnce() {
        plugin.getConfig().set("auction.cancel.allow_with_bids", false);
        plugin.getConfig().set("auction.cancel.min_remaining_seconds", 600);
        economy.setBalance(bidder, 0);
        Plot plot = auction(NOW + 1_000L);
        plot.setCurrentBid(75, bidderId);

        assertEquals(CancelStatus.CLEARED, auctions.cancel(plot, true, NOW).status);
        assertEquals(CancelStatus.NOT_LISTED, auctions.cancel(plot, true, NOW).status);

        assertFalse(plot.isForAuction());
        assertEquals(0, plot.getCurrentBid());
        assertEquals(75, economy.balanceOf(bidderId));
        assertEquals(1, depositsOf(bidderId));
    }

    @Test
    void failedCancelSaveKeepsTheEscrow() {
        Plot plot = auction(NOW + DAY);
        plot.setCurrentBid(60, bidderId);
        plot.setAuctionExtensions(3);
        BoomStore boom = new BoomStore();
        boom.addPlot(plot);
        when(plugin.store()).thenReturn(boom);

        assertThrows(IllegalStateException.class, () -> auctions.cancel(plot, true, NOW));

        assertTrue(plot.isForAuction());
        assertEquals(60, plot.getCurrentBid());
        assertEquals(bidderId, plot.getCurrentBidder());
        assertEquals(3, plot.getAuctionExtensions());
        assertTrue(economy.calls().isEmpty());
    }

    @Test
    void feeOnTheHammerMatchesTheSellerPayout() {
        plugin.getConfig().set("auction.owner_cut_percent", 50);
        assertEquals(100, auctions.sellerProceeds(200), 0.0);
        assertEquals(100, auctions.houseFee(200), 0.0);
        assertEquals(200, auctions.sellerProceeds(200) + auctions.houseFee(200), 0.0);

        plugin.getConfig().set("auction.owner_cut_percent", 0);
        assertEquals(0, auctions.sellerProceeds(200), 0.0);
        assertEquals(200, auctions.houseFee(200), 0.0);

        plugin.getConfig().set("auction.owner_cut_percent", 100);
        assertEquals(200, auctions.sellerProceeds(200), 0.0);
        assertEquals(0, auctions.houseFee(200), 0.0);

        assertEquals(0, PlotAuctionService.sellerCut(Double.NaN, 50), 0.0);
        assertEquals(0, PlotAuctionService.houseFee(-5, 50), 0.0);
        assertEquals(200, PlotAuctionService.sellerCut(200, 150), 0.0);
    }

    @Test
    void timeLimitsClampTheDefaultAndRejectExplicitDays() {
        plugin.getConfig().set("auction.min_days", 2);
        plugin.getConfig().set("auction.max_days", 10);
        assertEquals(3, PlotAuctionService.resolveDays(plugin.getConfig(), null, 3 * DAY));
        assertEquals(10, PlotAuctionService.resolveDays(plugin.getConfig(), null, 30 * DAY));
        assertEquals(2, PlotAuctionService.resolveDays(plugin.getConfig(), null, DAY));
        assertEquals(-1, PlotAuctionService.resolveDays(plugin.getConfig(), 1, 3 * DAY));
        assertEquals(-1, PlotAuctionService.resolveDays(plugin.getConfig(), 11, 3 * DAY));
        assertEquals(10, PlotAuctionService.resolveDays(plugin.getConfig(), 10, 3 * DAY));
        plugin.getConfig().set("auction.min_start_price", 25);
        assertEquals(25, PlotAuctionService.minStartPrice(plugin.getConfig()), 0.0);
        assertTrue(24.9 < PlotAuctionService.minStartPrice(plugin.getConfig()));
    }

    @Test
    void listingLoreShowsTimeNextBidAndSellerCut() {
        plugin.getConfig().set("auction.owner_cut_percent", 50);
        plugin.getConfig().set("auction.min_bid_increase", 50);
        Plot plot = auction(NOW + DAY + 3_600_000L + 60_000L);
        plot.setCurrentBid(100, UUID.randomUUID());
        plot.setAuctionStartPrice(100);

        String lore = String.join("\n", gui.listingLore(bidder, plot, NOW, "Ada"));

        // #231: money renders without the raw-double ".0" tail.
        assertTrue(lore.contains("150"), lore);
        assertTrue(lore.contains("50%"), lore);
        assertTrue(lore.contains("75"), lore);
        assertTrue(!lore.contains("150.0"), lore);
        assertTrue(!lore.contains("75.0"), lore);
        assertTrue(lore.contains("1d"), lore);
        assertTrue(lore.contains("1h"), lore);
        assertTrue(lore.contains("1m"), lore);
    }

    @Test
    void listingsSortByEndingSoonest() {
        Plot later = auction(NOW + 3 * DAY);
        Plot sooner = auction(NOW + DAY);
        Plot none = auction(0);
        Plot middle = auction(NOW + 2 * DAY);
        List<Plot> plots = new ArrayList<>(List.of(later, none, sooner, middle));

        PlotAuctionGUI.sortEndingSoonest(plots);

        assertEquals(List.of(sooner, middle, later, none), plots);
    }

    @Test
    void concurrentPinnedBidsChargeOnlyOnce() throws Exception {
        Plot plot = auction(NOW + DAY);
        store.addPlot(plot);
        PinnedQuote first = PinnedQuote.pin(plot.getPlotId(), bidderId, 100, NOW, 60_000L);
        UUID otherId = UUID.randomUUID();
        Player other = player(otherId, "Other");
        economy.setBalance(other, 1_000);
        PinnedQuote second = PinnedQuote.pin(plot.getPlotId(), otherId, 100, NOW, 60_000L);

        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<BidResult> left = pool.submit(() -> {
                barrier.await(3, TimeUnit.SECONDS);
                return gui.confirmBid(bidder, plot, first, 0, null, true, NOW);
            });
            Future<BidResult> right = pool.submit(() -> {
                barrier.await(3, TimeUnit.SECONDS);
                return gui.confirmBid(other, plot, second, 0, null, true, NOW);
            });
            BidResult a = left.get(5, TimeUnit.SECONDS);
            BidResult b = right.get(5, TimeUnit.SECONDS);
            List<BidResult> results = List.of(a, b);
            assertTrue(results.contains(BidResult.ACCEPTED), results.toString());
            BidResult loser = a == BidResult.ACCEPTED ? b : a;
            PinnedQuote loserQuote = a == BidResult.ACCEPTED ? second : first;
            Player loserPlayer = a == BidResult.ACCEPTED ? other : bidder;
            assertTrue(loser == BidResult.CHANGED || loser == BidResult.BUSY, results.toString());
            if (loser == BidResult.BUSY) {
                assertEquals(BidResult.CHANGED,
                        gui.confirmBid(loserPlayer, plot, loserQuote, 0, null, true, NOW));
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(100, plot.getCurrentBid());
        assertEquals(1, chargesOf(bidderId) + chargesOf(otherId));
        double spent = (1_000 - economy.balanceOf(bidderId)) + (1_000 - economy.balanceOf(otherId));
        assertEquals(100, spent, 0.0);
    }

    @Test
    void restartMidAuctionKeepsTheBidTheEndAndTheExtensionCount() throws Exception {
        Path dir = Files.createTempDirectory("auction224-restart");
        AegisGuard storagePlugin = mock(AegisGuard.class);
        when(storagePlugin.getDataFolder()).thenReturn(dir.toFile());
        when(storagePlugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(storagePlugin.scheduler()).thenReturn(mock(com.aegisguard.scheduler.AegisScheduler.class));
        YMLDataStore writing = new YMLDataStore(storagePlugin);
        UUID owner = UUID.randomUUID();
        UUID high = UUID.randomUUID();
        Plot plot = new Plot(UUID.randomUUID(), owner, "Seller", "world", 0, 0, 15, 15);
        plot.setAuctionStartPrice(100);
        plot.setAuctionEndTime(424242L);
        plot.setForAuction(true);
        plot.setCurrentBid(180, high);
        plot.setAuctionExtensions(4);
        writing.addPlot(plot);
        writing.savePlotSync(plot);

        YMLDataStore loaded = new YMLDataStore(storagePlugin);
        loaded.load();
        Plot back = loaded.getPlot(owner, plot.getPlotId());
        assertTrue(back.isForAuction());
        assertEquals(424242L, back.getAuctionEndTime());
        assertEquals(180, back.getCurrentBid());
        assertEquals(high, back.getCurrentBidder());
        assertEquals(4, back.getAuctionExtensions());
    }

    @Test
    void listingWithNoEndTimeCountsAsEndedAndSettles() {
        Plot plot = auction(0L);
        store.addPlot(plot);

        assertTrue(auctions.isEnded(plot),
                "a listing with no end time counts as ended — no more bids");
        assertEquals(1, auctions.settleExpired(), "the sweep settles it");
        assertFalse(plot.isForAuction());
    }

    @Test
    void sweepRechecksTheEndTimeUnderThePlotLock() {
        // An anti-snipe extension landing between the sweep's check and the
        // lock must keep its extra time: the end is past on the first read
        // and in the future once the plot is locked.
        Plot plot = spy(auction(System.currentTimeMillis() - 1_000L));
        plot.setCurrentBid(50.0, bidderId);
        when(plot.getAuctionEndTime()).thenReturn(
                System.currentTimeMillis() - 1_000L,
                System.currentTimeMillis() + 120_000L);
        store.addPlot(plot);

        assertEquals(0, auctions.settleExpired(),
                "the extended end must not settle at the old time");
        assertTrue(plot.isForAuction());
    }

    @Test
    void sellerCutRoundsToCentsAndTheFeeTakesTheRest() {
        // 33.33 at 50% produces a fractional cent — the cut is rounded and
        // the fee is whatever is left, so the two displayed amounts always
        // sum exactly to the winning bid.
        double cut = PlotAuctionService.sellerCut(33.33, 50);
        double fee = PlotAuctionService.houseFee(33.33, 50);
        assertEquals(Math.round(cut * 100.0) / 100.0, cut, 0.0, "cut is cent-aligned");
        assertEquals(33.33, cut + fee, 1e-9, "cut + fee equals the hammer");
    }

    private Plot auction(long end) {
        Plot plot = new Plot(UUID.randomUUID(), sellerId, "Seller", "world", 0, 0, 15, 15);
        plot.setPlotName("Meadow");
        plot.setAuctionStartPrice(100);
        plot.setAuctionEndTime(end);
        plot.setForAuction(true);
        return plot;
    }

    private int chargesOf(UUID id) {
        return count("charge " + id + " ");
    }

    private int depositsOf(UUID id) {
        return count("deposit " + id + " ");
    }

    private int count(String prefix) {
        int n = 0;
        for (String call : economy.calls()) {
            if (call.startsWith(prefix)) n++;
        }
        return n;
    }

    private static Player player(UUID id, String name) {
        Player player = mock(Player.class);
        World world = mock(World.class);
        when(world.getName()).thenReturn("auction-world");
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn(name);
        when(player.isOnline()).thenReturn(true);
        when(player.getWorld()).thenReturn(world);
        return player;
    }

    private static OfflinePlayer offline(UUID id) {
        OfflinePlayer offline = mock(OfflinePlayer.class);
        when(offline.getUniqueId()).thenReturn(id);
        when(offline.getName()).thenReturn("Someone");
        when(offline.isOnline()).thenReturn(false);
        when(offline.getPlayer()).thenReturn(null);
        return offline;
    }

    private static InventoryClickEvent rightClick() {
        InventoryClickEvent click = mock(InventoryClickEvent.class);
        when(click.getCurrentItem()).thenReturn(new ItemStack(Material.PLAYER_HEAD));
        when(click.getSlot()).thenReturn(0);
        when(click.getClick()).thenReturn(ClickType.RIGHT);
        when(click.isRightClick()).thenReturn(true);
        when(click.isLeftClick()).thenReturn(false);
        when(click.isShiftClick()).thenReturn(false);
        return click;
    }

    private static Field bukkitServerField() {
        try {
            Field field = Bukkit.class.getDeclaredField("server");
            field.setAccessible(true);
            return field;
        } catch (NoSuchFieldException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static final class BoomStore extends FakeDataStore {
        @Override
        public void savePlotSync(Plot plot) {
            throw new IllegalStateException("disk");
        }
    }
}
