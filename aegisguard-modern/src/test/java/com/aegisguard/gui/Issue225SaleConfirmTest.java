package com.aegisguard.gui;

import com.aegisguard.AegisGuard;
import com.aegisguard.claimblocks.ClaimBlockManager;
import com.aegisguard.data.Plot;
import com.aegisguard.economy.ChargeMode;
import com.aegisguard.economy.CurrencyType;
import com.aegisguard.gui.PlotMarketGUI.BuyResult;
import com.aegisguard.gui.SaleConfirmGUI.SaleConfirmHolder;
import com.aegisguard.market.PinnedQuote;
import com.aegisguard.market.PlotAuctionService;
import com.aegisguard.testkit.FakeDataStore;
import com.aegisguard.testkit.FakeEconomy;
import com.aegisguard.testkit.ImmediateScheduler;
import com.aegisguard.testkit.TestPlugin;
import com.aegisguard.util.EffectUtil;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #225 — a market buy confirms the price the buyer saw, and the debit is
 * refused when that price, the listing, or the balance is no longer valid.
 */
class Issue225SaleConfirmTest {

    private static final long NOW = 1_700_000_000_000L;
    private static final double PRICE = 100.0D;
    /** Real {@code Bukkit.getOfflinePlayer} reads this field. Worker threads do not see a thread-local static mock. */
    private static final Field BUKKIT_SERVER = bukkitServerField();

    private Path temp;
    private FakeEconomy economy;
    private FakeDataStore store;
    private AegisGuard plugin;
    private PlotAuctionService auctions;
    private PlotMarketGUI market;
    private SaleConfirmGUI confirm;
    private GUIManager guis;
    private MockedStatic<Bukkit> bukkit;

    private UUID plotId;
    private UUID sellerId;
    private UUID buyerId;
    private Plot plot;
    private Player buyer;

    @BeforeEach
    void setUp() throws Exception {
        // GUIManager's static filler touches Bukkit.getItemFactory during <clinit>.
        // The static mock has to be in place before that class is loaded.
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getItemFactory).thenReturn(mock(org.bukkit.inventory.ItemFactory.class));
        bukkit.when(() -> Bukkit.getOfflinePlayer(any(UUID.class))).thenAnswer(inv -> offlinePlayer(inv.getArgument(0)));
        Server server = mock(Server.class);
        when(server.getItemFactory()).thenReturn(mock(org.bukkit.inventory.ItemFactory.class));
        when(server.getOfflinePlayer(any(UUID.class))).thenAnswer(inv -> offlinePlayer(inv.getArgument(0)));
        try {
            BUKKIT_SERVER.set(null, server);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }

        temp = Files.createTempDirectory("sale225");
        economy = new FakeEconomy();
        plugin = TestPlugin.create(temp, economy);
        store = new FakeDataStore();
        when(plugin.store()).thenReturn(store);
        auctions = new PlotAuctionService(plugin);
        when(plugin.auctions()).thenReturn(auctions);
        when(plugin.effects()).thenReturn(mock(EffectUtil.class));
        when(plugin.isAdmin(any())).thenReturn(false);
        when(economy.eco().format(anyDouble(), any())).thenAnswer(inv -> "¤" + inv.getArgument(0));

        guis = mock(GUIManager.class);
        when(plugin.gui()).thenReturn(guis);
        when(guis.tr(any(), anyString(), anyString())).thenAnswer(inv -> inv.getArgument(2));
        when(guis.tr(any(), anyString(), anyString(), any())).thenAnswer(inv -> {
            String text = inv.getArgument(2);
            @SuppressWarnings("unchecked")
            java.util.Map<String, String> vars = inv.getArgument(3);
            if (vars != null) {
                for (var entry : vars.entrySet()) {
                    text = text.replace("{" + entry.getKey() + "}", entry.getValue());
                }
            }
            return text;
        });

        sellerId = UUID.randomUUID();
        buyerId = UUID.randomUUID();
        plotId = UUID.randomUUID();
        plot = new Plot(plotId, sellerId, "Seller", "world", 0, 0, 15, 15);
        plot.setPlotName("Meadow");
        plot.setForSale(true, PRICE);
        store.addPlot(plot);

        buyer = player(buyerId, "Buyer");
        economy.setBalance(buyer, 500);
        market = new PlotMarketGUI(plugin);
        confirm = new SaleConfirmGUI(plugin);
    }

    @AfterEach
    void tearDown() throws IllegalAccessException {
        BUKKIT_SERVER.set(null, null);
        if (bukkit != null) bukkit.close();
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

    private static OfflinePlayer offlinePlayer(UUID id) {
        OfflinePlayer offline = mock(OfflinePlayer.class);
        when(offline.getUniqueId()).thenReturn(id);
        when(offline.getName()).thenReturn("Seller");
        when(offline.isOnline()).thenReturn(false);
        when(offline.getPlayer()).thenReturn(null);
        return offline;
    }

    @Test
    void rightClickOpensConfirmAndDoesNotBuy() {
        SaleConfirmGUI screen = mock(SaleConfirmGUI.class);
        when(guis.saleConfirm()).thenReturn(screen);

        market.handleClick(buyer, rightClick(), new PlotMarketGUI.PlotMarketHolder(List.of(plot), 0));

        verify(screen).open(buyer, plot, 0, null);
        verify(economy.eco(), never()).withdraw(any(), anyDouble(), any(), any());
        assertEquals(sellerId, plot.getOwner());
        assertTrue(plot.isForSale());
        assertEquals(500.0D, economy.balanceOf(buyerId));
    }

    @Test
    void confirmDisabledChargesTheLivePrice() {
        plugin.getConfig().set("market.require_sale_confirm", false);
        SaleConfirmGUI screen = mock(SaleConfirmGUI.class);
        when(guis.saleConfirm()).thenReturn(screen);

        market.handleClick(buyer, rightClick(), new PlotMarketGUI.PlotMarketHolder(List.of(plot), 0));

        verify(screen, never()).open(any(), any(), anyInt());
        assertEquals(BuyResult.SUCCESS, lastResultFromOwner());
        assertChargedExactly(PRICE);
    }

    @Test
    void confirmChargesExactlyThePinnedPrice() {
        assertEquals(BuyResult.SUCCESS, market.confirmPurchase(buyer, pin(PRICE), sellerId, NOW));
        assertChargedExactly(PRICE);
        verify(plugin.msg()).send(eq(buyer), eq("market-buy-success"),
                org.mockito.ArgumentMatchers.<java.util.Map<String, String>>argThat(vars ->
                        ("¤" + PRICE).equals(vars.get("PRICE"))));
    }

    @Test
    void secondConfirmOnTheSameQuoteDoesNotChargeAgain() {
        PinnedQuote quote = pin(PRICE);
        assertEquals(BuyResult.SUCCESS, market.confirmPurchase(buyer, quote, sellerId, NOW));
        assertEquals(BuyResult.ALREADY_SETTLED, market.confirmPurchase(buyer, quote, sellerId, NOW));
        assertEquals(1, chargesOf(buyerId));
        assertEquals(400.0D, economy.balanceOf(buyerId));
    }

    @Test
    void priceChangeRefusesWithoutCharging() {
        plot.setSalePrice(180.0D);
        PinnedQuote quote = pin(PRICE);
        assertEquals(BuyResult.PRICE_CHANGED, market.confirmPurchase(buyer, quote, sellerId, NOW));
        assertTrue(economy.calls().isEmpty());
        assertEquals(500.0D, economy.balanceOf(buyerId));
        assertEquals(sellerId, plot.getOwner());
        assertEquals(PinnedQuote.State.CONSUMED, quote.state());
        verify(plugin.msg()).send(eq(buyer), eq("market_price_changed"),
                org.mockito.ArgumentMatchers.<java.util.Map<String, String>>argThat(vars ->
                        ("¤" + PRICE).equals(vars.get("OLD")) && "¤180.0".equals(vars.get("NEW"))));

        plot.setSalePrice(PRICE);
        assertEquals(BuyResult.ALREADY_SETTLED, market.confirmPurchase(buyer, quote, sellerId, NOW));
        assertTrue(economy.calls().isEmpty());
    }

    @Test
    void delistedOrTransferredListingDoesNotCharge() {
        plot.setForSale(false);
        PinnedQuote removed = pin(PRICE);
        assertEquals(BuyResult.UNAVAILABLE, market.confirmPurchase(buyer, removed, sellerId, NOW));
        assertTrue(economy.calls().isEmpty());

        plot.setForSale(true, PRICE);
        plot.internalSetOwner(UUID.randomUUID(), "Other");
        PinnedQuote moved = pin(PRICE);
        assertEquals(BuyResult.UNAVAILABLE, market.confirmPurchase(buyer, moved, sellerId, NOW));
        assertTrue(economy.calls().isEmpty());
        assertEquals(500.0D, economy.balanceOf(buyerId));
    }

    @Test
    void insufficientFundsLeavesTheQuoteOpenAndChargesNothing() {
        economy.setBalance(buyer, 40);
        PinnedQuote quote = pin(PRICE);
        assertEquals(BuyResult.INSUFFICIENT, market.confirmPurchase(buyer, quote, sellerId, NOW));
        assertEquals(PinnedQuote.State.OPEN, quote.state());
        assertTrue(economy.calls().isEmpty());
        assertEquals(40.0D, economy.balanceOf(buyerId));

        economy.setBalance(buyer, 500);
        assertEquals(BuyResult.SUCCESS, market.confirmPurchase(buyer, quote, sellerId, NOW));
        assertChargedExactly(PRICE);
    }

    @Test
    void claimLimitRefusesWithoutCharging() {
        store.addPlot(new Plot(UUID.randomUUID(), buyerId, "Buyer", "world", 64, 0, 80, 16));
        store.addPlot(new Plot(UUID.randomUUID(), buyerId, "Buyer", "world", 128, 0, 144, 16));
        PinnedQuote quote = pin(PRICE);
        assertEquals(BuyResult.CLAIM_LIMIT, market.confirmPurchase(buyer, quote, sellerId, NOW));
        assertEquals(PinnedQuote.State.OPEN, quote.state());
        assertTrue(economy.calls().isEmpty());
        assertEquals(sellerId, plot.getOwner());
    }

    @Test
    void cancelDoesNotCharge() {
        PinnedQuote quote = pin(PRICE);
        confirm.cancel(buyer, new SaleConfirmHolder(quote, sellerId, 0, null), true);
        assertEquals(BuyResult.CANCELLED, market.confirmPurchase(buyer, quote, sellerId, NOW));
        assertTrue(economy.calls().isEmpty());
        assertEquals(500.0D, economy.balanceOf(buyerId));
        verify(plugin.msg()).send(buyer, "market_sale_confirm_cancelled");
    }

    @Test
    void clickAfterTheDeadlineDoesNotCharge() {
        PinnedQuote quote = PinnedQuote.pin(plotId, buyerId, PRICE, NOW, 1_000L);
        assertEquals(BuyResult.EXPIRED, market.confirmPurchase(buyer, quote, sellerId, NOW + 1_000L));
        assertTrue(economy.calls().isEmpty());
        assertEquals(PinnedQuote.State.EXPIRED, quote.state());
        verify(plugin.msg()).send(buyer, "market_sale_confirm_expired");
    }

    @Test
    void scheduledTimeoutExpiresTheQuoteWithoutCharging() {
        ImmediateScheduler.Queued queued = ImmediateScheduler.queued();
        when(plugin.scheduler()).thenReturn(queued.scheduler());
        PinnedQuote quote = pin(PRICE);

        confirm.scheduleExpiry(buyer, quote);

        assertEquals(1, queued.pending());
        assertEquals(PinnedQuote.State.OPEN, quote.state());
        queued.drain();
        assertEquals(PinnedQuote.State.EXPIRED, quote.state());
        assertEquals(BuyResult.EXPIRED, market.confirmPurchase(buyer, quote, sellerId, NOW));
        assertTrue(economy.calls().isEmpty());
        verify(plugin.msg()).send(buyer, "market_sale_confirm_expired");
        verify(queued.scheduler()).runEntityLater(eq(buyer), any(Runnable.class), any(Runnable.class), eq(1_200L));
    }

    @Test
    void heldPlotLockRefusesWithoutChargingUntilTheLockIsReleased() throws Exception {
        PinnedQuote quote = pin(PRICE);
        assertTrue(auctions.tryLockPlot(plotId));
        ExecutorService one = Executors.newSingleThreadExecutor();
        try {
            BuyResult busy = one.submit(() -> market.confirmPurchase(buyer, quote, sellerId, NOW))
                    .get(3, TimeUnit.SECONDS);
            assertEquals(BuyResult.BUSY, busy);
            assertEquals(PinnedQuote.State.OPEN, quote.state());
            assertTrue(economy.calls().isEmpty());
        } finally {
            auctions.unlockPlot(plotId);
            one.shutdownNow();
        }
        assertEquals(BuyResult.SUCCESS, market.confirmPurchase(buyer, quote, sellerId, NOW));
        assertChargedExactly(PRICE);
    }

    @Test
    void concurrentConfirmsChargeOnce() throws Exception {
        UUID secondId = UUID.randomUUID();
        Player second = player(secondId, "Second");
        economy.setBalance(second, 500);
        PinnedQuote first = pin(PRICE);
        PinnedQuote other = PinnedQuote.pin(plotId, secondId, PRICE, NOW, 60_000L);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CyclicBarrier barrier = new CyclicBarrier(2);
            var left = pool.submit(() -> {
                barrier.await();
                return market.confirmPurchase(buyer, first, sellerId, NOW);
            });
            var right = pool.submit(() -> {
                barrier.await();
                return market.confirmPurchase(second, other, sellerId, NOW);
            });
            BuyResult a = left.get(5, TimeUnit.SECONDS);
            BuyResult b = right.get(5, TimeUnit.SECONDS);
            long wins = List.of(a, b).stream().filter(result -> result == BuyResult.SUCCESS).count();
            assertEquals(1, wins);
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, chargesOf(buyerId) + chargesOf(secondId));
        assertEquals(1, depositsOf(sellerId));
        assertFalse(plot.isForSale());
        UUID owner = plot.getOwner();
        assertTrue(owner.equals(buyerId) || owner.equals(secondId));
        UUID loser = owner.equals(buyerId) ? secondId : buyerId;
        assertEquals(400.0D, economy.balanceOf(owner));
        assertEquals(500.0D, economy.balanceOf(loser));
        assertEquals(PRICE, economy.balanceOf(sellerId));
    }

    @Test
    void transferFailureRefundsTheBuyerAndRestoresTheListing() {
        FlakyStore flaky = new FlakyStore();
        flaky.addPlot(plot);
        when(plugin.store()).thenReturn(flaky);

        assertEquals(BuyResult.PAYMENT_FAILED, market.confirmPurchase(buyer, pin(PRICE), sellerId, NOW));

        assertEquals(500.0D, economy.balanceOf(buyerId));
        assertEquals(0.0D, economy.balanceOf(sellerId));
        assertEquals(1, chargesOf(buyerId));
        assertEquals(1, chargesOf(sellerId));
        assertEquals(sellerId, plot.getOwner());
        assertTrue(plot.isForSale());
        assertEquals(PRICE, plot.getSalePrice());
    }

    @Test
    void sellerDepositFailureRefundsTheBuyer() {
        economy.failDepositsFor(sellerId);
        assertEquals(BuyResult.PAYMENT_FAILED, market.confirmPurchase(buyer, pin(PRICE), sellerId, NOW));
        assertEquals(500.0D, economy.balanceOf(buyerId));
        assertEquals(0.0D, economy.balanceOf(sellerId));
        assertEquals(1, chargesOf(buyerId));
        assertEquals(0, chargesOf(sellerId));
        assertEquals(sellerId, plot.getOwner());
        assertTrue(plot.isForSale());
        assertEquals(PRICE, plot.getSalePrice());
    }

    @Test
    void failedWithdrawReopensTheQuoteWithoutRefunding() {
        economy.failCharges(true);
        PinnedQuote quote = pin(PRICE);
        assertEquals(BuyResult.INSUFFICIENT, market.confirmPurchase(buyer, quote, sellerId, NOW));
        assertEquals(PinnedQuote.State.OPEN, quote.state());
        assertEquals(500.0D, economy.balanceOf(buyerId));
        assertEquals(0, depositsOf(buyerId));
        assertEquals(0, depositsOf(sellerId));
        assertEquals(sellerId, plot.getOwner());
        verify(plugin.msg()).send(buyer, "market_sale_charge_rejected");

        economy.failCharges(false);
        assertEquals(BuyResult.SUCCESS, market.confirmPurchase(buyer, quote, sellerId, NOW));
        assertEquals(buyerId, plot.getOwner());
        assertEquals(400.0D, economy.balanceOf(buyerId));
        assertEquals(PRICE, economy.balanceOf(sellerId));
        assertEquals(0, depositsOf(buyerId), "a rejected withdraw must not be refunded, and the retry must not refund either");
        assertEquals(1, depositsOf(sellerId));
    }

    @Test
    void quoteThatDiesAroundWithdrawIsNotChargedTwice() {
        PinnedQuote quote = pin(PRICE);
        java.util.concurrent.atomic.AtomicInteger withdraws = new java.util.concurrent.atomic.AtomicInteger();
        when(economy.eco().withdraw(any(), anyDouble(), any(), any())).thenAnswer(inv -> {
            withdraws.incrementAndGet();
            // The scheduler may try to expire the quote while the debit runs.
            // Consume already won, so the quote cannot die and this charge stands.
            assertFalse(quote.tryExpire(NOW + 120_000L));
            assertFalse(quote.expireFromScheduler());
            return economy.vault().charge(inv.getArgument(0), inv.getArgument(1));
        });

        assertEquals(BuyResult.SUCCESS, market.confirmPurchase(buyer, quote, sellerId, NOW));
        assertEquals(1, withdraws.get());
        assertEquals(PinnedQuote.State.CONSUMED, quote.state());
        assertEquals(400.0D, economy.balanceOf(buyerId));
        assertEquals(PRICE, economy.balanceOf(sellerId));
        assertEquals(0, depositsOf(buyerId));

        assertEquals(BuyResult.ALREADY_SETTLED, market.confirmPurchase(buyer, quote, sellerId, NOW));
        assertEquals(1, withdraws.get());
        assertEquals(400.0D, economy.balanceOf(buyerId));
        assertEquals(0, depositsOf(buyerId));
    }

    @Test
    void auctionListingIsNotPurchasable() {
        plot.setForAuction(true);
        assertEquals(BuyResult.UNAVAILABLE, market.confirmPurchase(buyer, pin(PRICE), sellerId, NOW));
        assertTrue(economy.calls().isEmpty());
        assertEquals(500.0D, economy.balanceOf(buyerId));
        assertEquals(sellerId, plot.getOwner());
        assertTrue(plot.isForSale());
    }

    @Test
    void closeDropsAConsumedQuoteFromTheOpenSet() {
        PinnedQuote quote = pin(PRICE);
        assertTrue(quote.tryConsume(NOW));
        confirm.remember(quote);
        assertEquals(quote, confirm.tracked(buyerId));

        confirm.onClose(buyer, new SaleConfirmHolder(quote, sellerId, 0, null));

        assertEquals(null, confirm.tracked(buyerId));
        assertEquals(PinnedQuote.State.CONSUMED, quote.state());
        verify(plugin.msg(), never()).send(buyer, "market_sale_confirm_cancelled");
    }

    @Test
    void confirmKeepsTheLocalMarketReturnPlot() {
        UUID origin = UUID.randomUUID();
        SaleConfirmGUI screen = mock(SaleConfirmGUI.class);
        when(guis.saleConfirm()).thenReturn(screen);

        market.handleClick(buyer, rightClick(), new PlotMarketGUI.PlotMarketHolder(List.of(plot), 0, origin));

        verify(screen).open(buyer, plot, 0, origin);

        PlotMarketGUI listings = mock(PlotMarketGUI.class);
        when(guis.market()).thenReturn(listings);
        PinnedQuote quote = pin(PRICE);
        confirm.returnToMarket(buyer, new SaleConfirmHolder(quote, sellerId, 2, origin));
        verify(listings).open(buyer, 2, origin);
        assertEquals(PinnedQuote.State.CANCELLED, quote.state());
        assertTrue(economy.calls().isEmpty());
    }

    @Test
    void confirmScreenShowsPinnedPriceSizeOwnerAndClaimConsequences() {
        ClaimBlockManager blocks = mock(ClaimBlockManager.class);
        when(blocks.getAvailableBlocks(buyerId)).thenReturn(1_000L);
        when(plugin.claimBlocks()).thenReturn(blocks);

        String lore = String.join("\n", confirm.confirmationLore(buyer, plot, PRICE));
        assertTrue(lore.contains("¤" + PRICE), lore);
        assertTrue(lore.contains("Meadow"), lore);
        assertTrue(lore.contains("Seller"), lore);
        assertTrue(lore.contains("16x16"), lore);
        assertTrue(lore.contains("1"), lore);
        assertTrue(lore.contains("2"), lore);
        assertTrue(lore.contains("256"), lore);
        assertTrue(lore.contains("744"), lore);
    }

    @Test
    void configDeclaresSaleConfirmDefaults() throws Exception {
        String config = Files.readString(Path.of("src/main/resources/config.yml"));
        assertTrue(config.contains("require_sale_confirm: true"));
        assertTrue(config.contains("sale_confirm_timeout_seconds: 60"));
        assertTrue(plugin.getConfig().getBoolean("market.require_sale_confirm"));
        assertEquals(60, plugin.getConfig().getInt("market.sale_confirm_timeout_seconds"));
    }

    private BuyResult lastResultFromOwner() {
        return plot.getOwner().equals(buyerId) ? BuyResult.SUCCESS : BuyResult.PAYMENT_FAILED;
    }

    private void assertChargedExactly(double price) {
        assertEquals(buyerId, plot.getOwner());
        assertFalse(plot.isForSale());
        assertEquals(500.0D - price, economy.balanceOf(buyerId));
        assertEquals(price, economy.balanceOf(sellerId));
        assertEquals(1, chargesOf(buyerId));
        assertEquals(1, depositsOf(sellerId));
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

    private PinnedQuote pin(double price) {
        return PinnedQuote.pin(plotId, buyerId, price, NOW, 60_000L);
    }

    private static Player player(UUID id, String name) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn(name);
        when(player.isOnline()).thenReturn(true);
        return player;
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

    /** First ownership hand-off throws after it has already moved the plot. */
    private static final class FlakyStore extends FakeDataStore {
        private int handoffs;

        @Override
        public void changePlotOwner(Plot plot, UUID newOwner, String newOwnerName) {
            super.changePlotOwner(plot, newOwner, newOwnerName);
            if (++handoffs == 1) throw new IllegalStateException("disk");
        }
    }
}
