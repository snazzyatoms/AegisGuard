package com.aegisguard.commands;

import com.aegisguard.AegisGuard;
import com.aegisguard.claimblocks.ClaimBlockExchangeService;
import com.aegisguard.claimblocks.ClaimBlockExchangeService.Result;
import com.aegisguard.claimblocks.ClaimBlockExchangeService.ResultType;
import com.aegisguard.claimblocks.ClaimBlockExchangeService.Side;
import com.aegisguard.claimblocks.ClaimBlockManager;
import com.aegisguard.claimblocks.ExchangeMessages;
import com.aegisguard.economy.EconomyManager;
import com.aegisguard.testkit.FakeEconomy;
import com.aegisguard.testkit.TestPlugin;
import com.aegisguard.util.EffectUtil;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #245 — /ag blocks rates|buy|sell and the exchange service speak through
 * language keys, and money uses {@code eco().formatMoney}.
 */
class Issue245ExchangeLocalizationTest {

    @TempDir
    Path dataFolder;

    private AegisGuard plugin;
    private FakeEconomy economy;
    private ClaimBlockManager blocks;
    private ClaimBlockExchangeService exchange;
    private EconomyCommands commands;
    private EffectUtil effects;

    @BeforeEach
    void setUp() {
        economy = new FakeEconomy();
        plugin = TestPlugin.create(dataFolder, economy);
        blocks = new ClaimBlockManager(plugin);
        when(plugin.getClaimBlockManager()).thenReturn(blocks);
        exchange = new ClaimBlockExchangeService(plugin);
        when(plugin.exchange()).thenReturn(exchange);
        effects = mock(EffectUtil.class);
        when(plugin.effects()).thenReturn(effects);
        commands = new EconomyCommands(plugin);
        doAnswer(inv -> "\u00a4" + EconomyManager.formatPlain(inv.getArgument(0)))
                .when(economy.eco()).formatMoney(anyDouble());
    }

    @Test
    void buyCommandSendsLocalizedReceiptUsingFormatMoney() {
        Player player = trader("buyer");
        economy.setBalance(player, 1_000_000);

        commands.handleBlocks(player, new String[]{"blocks", "buy", "10"});

        Map<String, String> vars = capture(player, "claimblocks_exchange_bought");
        assertEquals("10", vars.get("BLOCKS"));
        assertEquals("510", vars.get("AVAILABLE"));
        assertEquals("\u00a4" + EconomyManager.formatPlain(123.6), vars.get("AMOUNT"));
        verify(effects).playConfirm(player);
        verify(economy.eco(), atLeastOnce()).formatMoney(anyDouble());
    }

    @Test
    void sellCommandSendsLocalizedReceipt() {
        Player player = trader("seller");
        blocks.addEarned(player.getUniqueId(), 80);

        commands.handleBlocks(player, new String[]{"blocks", "sell", "50"});

        Map<String, String> vars = capture(player, "claimblocks_exchange_sold");
        assertEquals("50", vars.get("BLOCKS"));
        assertEquals("530", vars.get("AVAILABLE"));
        assertEquals("\u00a4" + EconomyManager.formatPlain(276.0), vars.get("AMOUNT"));
        verify(effects).playConfirm(player);
    }

    @Test
    void giftedBlocksStayUnsellableAndUseTheExistingKey() {
        Player player = trader("gifted");
        blocks.addGifted(player.getUniqueId(), 500);

        Result result = exchange.sellTrade(player, 500);
        assertEquals(ResultType.GIFTED_NOT_SELLABLE, result.type());

        commands.handleBlocks(player, new String[]{"blocks", "sell", "500"});

        verify(plugin.msg()).send(player, "claimblocks_exchange_gifted_not_sellable");
        verify(effects).playError(player);
        verify(effects, never()).playConfirm(player);
    }

    @Test
    void starterBlocksReportTheSellableRemainder() {
        Player player = trader("starter");

        commands.handleBlocks(player, new String[]{"blocks", "sell", "1"});

        Map<String, String> vars = capture(player, "claimblocks_exchange_sellable_left");
        assertEquals("0", vars.get("AMOUNT"));
        verify(effects).playError(player);
    }

    @Test
    void shutdownAndDisabledTradesUseTheirOwnKeys() {
        Player player = trader("closed");
        economy.setBalance(player, 1_000_000);

        plugin.getConfig().set("claim_blocks.exchange.enabled", false);
        commands.handleBlocks(player, new String[]{"blocks", "buy", "1"});
        verify(plugin.msg()).send(player, "claimblocks_exchange_disabled");

        plugin.getConfig().set("claim_blocks.exchange.enabled", true);
        exchange.shutdown();
        clearInvocations(plugin.msg(), effects);
        commands.handleBlocks(player, new String[]{"blocks", "buy", "1"});
        verify(plugin.msg()).send(player, "claimblocks_exchange_shutting_down");
        verify(effects).playError(player);
    }

    @Test
    void ratesSheetUsesLanguageKeysAndFormatMoney() {
        Player player = trader("rates");

        commands.handleBlocks(player, new String[]{"blocks", "rates"});

        assertEquals("\u00a4" + EconomyManager.formatPlain(12.0),
                capture(player, "claimblocks_rates_buy").get("PRICE"));
        assertEquals("\u00a4" + EconomyManager.formatPlain(6.0),
                capture(player, "claimblocks_rates_sell").get("PRICE"));
        assertEquals("3.0%", capture(player, "claimblocks_rates_buy_fee").get("FEE"));
        assertEquals("8.0%", capture(player, "claimblocks_rates_sell_fee").get("FEE"));
        assertEquals("2000", capture(player, "claimblocks_rates_max_trade").get("BUY_MAX"));
        assertEquals("1500", capture(player, "claimblocks_rates_max_trade").get("SELL_MAX"));
        assertEquals("5000", capture(player, "claimblocks_rates_daily").get("BUY_CAP"));
        assertEquals("2500", capture(player, "claimblocks_rates_daily").get("SELL_CAP"));
        assertEquals("60", capture(player, "claimblocks_rates_sell_lock").get("MINUTES"));
        verify(plugin.msg()).send(player, "claimblocks_rates_header");
        verify(plugin.msg()).send(player, "claimblocks_rates_limits");
        verify(plugin.msg(), never()).send(player, "claimblocks_rates_disabled");
        verify(economy.eco(), atLeastOnce()).formatMoney(anyDouble());
    }

    @Test
    void disabledRatesUseTheDisabledKey() {
        Player player = trader("quiet");
        plugin.getConfig().set("claim_blocks.exchange.enabled", false);

        commands.handleBlocks(player, new String[]{"blocks", "rates"});

        verify(plugin.msg()).send(player, "claimblocks_rates_disabled");
        verify(plugin.msg(), never()).send(player, "claimblocks_rates_header");
    }

    @Test
    void formatMoneyUsesTheEconomyManagerAndPlainFallbackOnlyWhenMissing() {
        assertEquals("\u00a4" + EconomyManager.formatPlain(10.5),
                ExchangeMessages.formatMoney(plugin, 10.5));

        doReturn("V-money").when(economy.eco()).formatMoney(anyDouble());
        assertEquals("V-money", ExchangeMessages.formatMoney(plugin, 10.5));

        when(plugin.eco()).thenReturn(null);
        assertEquals("10000000", ExchangeMessages.formatMoney(plugin, 1.0E7));
        assertEquals("0.5", ExchangeMessages.formatMoney(plugin, 0.5));
        assertFalse(ExchangeMessages.formatMoney(plugin, 12.5).startsWith("$"));

        Player player = trader("plain");
        commands.handleBlocks(player, new String[]{"blocks", "rates"});
        assertEquals(EconomyManager.formatPlain(12.0),
                capture(player, "claimblocks_rates_buy").get("PRICE"));
    }

    @Test
    void failedPaymentAndPayoutStayLocalizedWithoutLosingBlocks() {
        Player buyer = trader("payer");
        economy.setBalance(buyer, 1_000_000);
        economy.failCharges(true);

        commands.handleBlocks(buyer, new String[]{"blocks", "buy", "10"});

        verify(plugin.msg()).send(buyer, "claimblocks_exchange_payment_failed");
        verify(effects).playError(buyer);
        assertEquals(0L, blocks.getOrCreate(buyer.getUniqueId()).getBoughtBlocks());

        Player seller = trader("payee");
        blocks.addEarned(seller.getUniqueId(), 50);
        economy.failDeposits(true);
        commands.handleBlocks(seller, new String[]{"blocks", "sell", "50"});

        verify(plugin.msg()).send(seller, "claimblocks_exchange_payout_failed");
        assertEquals(50L, blocks.getOrCreate(seller.getUniqueId()).getEarnedBlocks());
        verify(effects).playError(seller);
    }

    @Test
    void secondSellInsideTheCooldownNamesTheWait() {
        Player player = trader("cool");
        blocks.addEarned(player.getUniqueId(), 100);

        commands.handleBlocks(player, new String[]{"blocks", "sell", "20"});
        clearInvocations(plugin.msg(), effects);
        commands.handleBlocks(player, new String[]{"blocks", "sell", "20"});

        Map<String, String> vars = capture(player, "claimblocks_exchange_cooldown");
        assertFalse(vars.get("SECONDS").isBlank());
        verify(effects).playError(player);
    }

    @Test
    void belowMinimumBuyNamesTheLimit() {
        Player player = trader("small");
        economy.setBalance(player, 1_000_000);
        plugin.getConfig().set("claim_blocks.exchange.profiles.safe_small.limits.buy.min_blocks", 20);

        commands.handleBlocks(player, new String[]{"blocks", "buy", "10"});

        assertEquals("20", capture(player, "claimblocks_exchange_min_buy").get("AMOUNT"));
        verify(effects).playError(player);
    }

    @Test
    void everyResultTypeMapsToALanguageKey() {
        Player player = trader("types");
        for (ResultType type : ResultType.values()) {
            clearInvocations(plugin.msg());
            Result result = switch (type) {
                case OK -> Result.ok(Side.SELL, 1, 2.5, 3);
                case BELOW_MINIMUM, ABOVE_MAXIMUM -> Result.limit(type, Side.BUY, 4);
                case COOLDOWN, SELL_LOCKED -> Result.seconds(type, 9);
                case DAILY_CAP, INSUFFICIENT_BLOCKS -> Result.remaining(type, 6);
                case INSUFFICIENT_FUNDS -> Result.money(type, 8.0);
                default -> Result.of(type);
            };
            ExchangeMessages.send(plugin, player, result);
            boolean sent = mockingDetails(plugin.msg()).getInvocations().stream()
                    .anyMatch(inv -> "send".equals(inv.getMethod().getName())
                            && inv.getArguments().length >= 2
                            && inv.getArguments()[1] instanceof String key
                            && key.startsWith("claimblocks_"));
            assertTrue(sent, type.name());
            if (type == ResultType.GIFTED_NOT_SELLABLE) {
                verify(plugin.msg()).send(player, "claimblocks_exchange_gifted_not_sellable");
            }
            if (type == ResultType.OK) {
                verify(plugin.msg()).send(eq(player), eq("claimblocks_exchange_sold"),
                        org.mockito.ArgumentMatchers.<Map<String, String>>any());
            }
        }
    }

    private Player trader(String name) {
        Player player = TestPlugin.onlinePlayer(UUID.randomUUID(), name);
        when(player.hasPermission(anyString())).thenReturn(false);
        when(player.hasPermission("aegis.claimblocks.exchange")).thenReturn(true);
        when(player.hasPermission("aegis.claimblocks.buy")).thenReturn(true);
        when(player.hasPermission("aegis.claimblocks.sell")).thenReturn(true);
        World world = mock(World.class);
        when(world.getName()).thenReturn("world");
        when(player.getWorld()).thenReturn(world);
        return player;
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> capture(Player player, String key) {
        ArgumentCaptor<Map<String, String>> vars = ArgumentCaptor.forClass(Map.class);
        verify(plugin.msg()).send(eq(player), eq(key), vars.capture());
        return vars.getValue();
    }
}
