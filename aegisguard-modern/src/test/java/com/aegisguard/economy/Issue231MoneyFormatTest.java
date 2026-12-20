package com.aegisguard.economy;

import com.aegisguard.AegisGuard;
import com.aegisguard.claimblocks.ClaimBlockManager;
import com.aegisguard.data.Plot;
import com.aegisguard.gui.GUIManager;
import com.aegisguard.routes.Route;
import com.aegisguard.routes.RouteAdminGUI;
import com.aegisguard.routes.RouteProgress;
import com.aegisguard.routes.RouteService;
import com.aegisguard.routes.RoutesGUI;
import com.aegisguard.snapshots.ClaimSnapshot;
import com.aegisguard.snapshots.RestoreOperation;
import com.aegisguard.snapshots.RestoreScope;
import com.aegisguard.snapshots.SnapshotManager;
import com.aegisguard.territory.TerritoryLifeService;
import com.aegisguard.testkit.FakeEconomy;
import com.aegisguard.testkit.TestPlugin;
import com.aegisguard.util.EffectUtil;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFactory;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #231 — money placeholders must never render a raw double: no scientific
 * notation for large values and no stray {@code .0} tail. {@code formatMoney}
 * is the Vault-aware entry point; {@code formatPlain} is the locale-neutral
 * fallback every wrapper shares.
 *
 * #276 — the leftover player-facing sites in market rent, routes, and snapshot
 * restore logs use that same pair, including values like {@code 10_000_000}
 * that {@code String.valueOf(double)} would print as {@code 1.0E7}.
 */
class Issue231MoneyFormatTest {

    private AegisGuard plugin;
    private VaultHook vault;
    private EconomyManager economy;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        vault = mock(VaultHook.class);
        economy = new EconomyManager(plugin);
        when(plugin.getLogger()).thenReturn(java.util.logging.Logger.getLogger("test"));
    }

    @Test
    void formatMoneyWithoutVaultNeverUsesScientificNotation() {
        assertEquals("1500", economy.formatMoney(1500.0));
        assertEquals("10000000", economy.formatMoney(1.0E7));
        assertEquals("0.5", economy.formatMoney(0.5));
    }

    @Test
    void formatMoneyWithVaultDelegatesToTheProvider() {
        when(plugin.vault()).thenReturn(vault);
        when(vault.format(anyDouble())).thenAnswer(inv -> "$" + (long) (double) inv.getArgument(0));
        assertEquals("$1500", economy.formatMoney(1500.0));
    }

    @Test
    void blankVaultProviderFormatFallsBackToPlain() {
        when(plugin.vault()).thenReturn(vault);
        when(vault.format(anyDouble())).thenReturn(null);
        assertEquals("1500", economy.formatMoney(1500.0));
        when(vault.format(anyDouble())).thenReturn("  ");
        assertEquals("1500", economy.formatMoney(1500.0));
    }

    @Test
    void formatPlainRoundsToCents() {
        assertEquals("1234.57", EconomyManager.formatPlain(1234.567));
        assertEquals("1234.5", EconomyManager.formatPlain(1234.5));
    }

    @Test
    void rawFormatFallbacksStayPlain() {
        assertEquals("1500", economy.format(1500.0, null));
        assertEquals("2500000", economy.format(2.5E6, CurrencyType.VAULT));
    }

    @Test
    void refundMathFallbackStaysPlain() {
        // An EconomyManager without Vault: RefundMath's catch and blank path
        // must still produce a readable number.
        assertFalse(RefundMath.format(plugin, 1.0E7, "VAULT").contains("E"));
    }

    @Test
    void issue276MarketRentFormatsLargeMoney(@TempDir Path dataFolder) throws Exception {
        try (Harness harness = Harness.market(dataFolder)) {
            harness.useVaultMoney();

            harness.rent("1");
            assertFormatted(harness.sent(), vault(LARGE), LARGE);
            assertFormatted(harness.sent(), vault(LARGER), LARGER);

            clearInvocations(harness.player);
            harness.rent("10000000", "0", "0");
            assertFormatted(harness.sent(), vault(LARGE), LARGE);

            clearInvocations(harness.player);
            harness.rent("10000000", "7", "0");
            assertFormatted(harness.sent(), vault(LARGE), LARGE);
            assertFormatted(harness.activityFallback(), vault(LARGE), LARGE);
            assertEquals(vault(LARGE), harness.activityVars().get("PRICE"));
            assertEquals(vault(0.0D), harness.activityVars().get("DEPOSIT"));
        }
    }

    @Test
    void issue276MarketRentFallsBackToPlainMoney(@TempDir Path dataFolder) throws Exception {
        try (Harness harness = Harness.market(dataFolder)) {
            when(harness.plugin.eco()).thenReturn(null);

            harness.rent("1");
            assertFormatted(harness.sent(), EconomyManager.formatPlain(LARGE), LARGE);
            assertFormatted(harness.sent(), EconomyManager.formatPlain(LARGER), LARGER);

            clearInvocations(harness.player);
            harness.rent("10000000", "0");
            assertFormatted(harness.sent(), EconomyManager.formatPlain(LARGE), LARGE);

            clearInvocations(harness.player);
            harness.rent("10000000", "7", "0");
            assertFormatted(harness.activityFallback(), EconomyManager.formatPlain(LARGE), LARGE);
            assertEquals(EconomyManager.formatPlain(LARGE), harness.activityVars().get("PRICE"));
            assertFalse(harness.activityFallback().contains(String.valueOf(LARGE)));
        }
    }

    @Test
    void issue276RoutesFormatLargeRewardMoney(@TempDir Path dataFolder) throws Exception {
        try (Harness harness = Harness.routes(dataFolder)) {
            harness.useVaultMoney();
            Route route = harness.routeWithLargeReward();

            assertFormatted(harness.routeScreens(route), vault(LARGE), LARGE);

            Map<String, String> rewarded = harness.completionReward(route);
            assertEquals(vault(LARGE), rewarded.get("MONEY"));
            assertEquals("1", rewarded.get("BLOCKS"));
            assertFalse(rewarded.get("MONEY").contains(String.valueOf(LARGE)));
        }
    }

    @Test
    void issue276RoutesFallBackToPlainRewardMoney(@TempDir Path dataFolder) throws Exception {
        try (Harness harness = Harness.routes(dataFolder)) {
            when(harness.plugin.eco()).thenReturn(null);
            Route route = harness.routeWithLargeReward();

            assertFormatted(harness.routeScreens(route), EconomyManager.formatPlain(LARGE), LARGE);

            Map<String, String> rewarded = harness.completionReward(route);
            assertEquals(EconomyManager.formatPlain(LARGE), rewarded.get("MONEY"));
            assertFalse(rewarded.get("MONEY").contains("E"));
            assertFalse(rewarded.get("MONEY").contains(String.valueOf(LARGE)));
        }
    }

    @Test
    void issue276SnapshotTreasuryLogFormatsLargeBalances(@TempDir Path dataFolder) throws Exception {
        try (Harness harness = Harness.snapshots(dataFolder)) {
            harness.useVaultMoney();

            String logged = harness.restoreTreasuryLog();
            assertFormatted(logged, vault(LARGE), LARGE);
            assertFormatted(logged, vault(LARGER), LARGER);
        }
    }

    @Test
    void issue276SnapshotTreasuryLogFallsBackToPlainMoney(@TempDir Path dataFolder) throws Exception {
        try (Harness harness = Harness.snapshots(dataFolder)) {
            when(harness.plugin.eco()).thenReturn(null);

            String logged = harness.restoreTreasuryLog();
            assertFormatted(logged, EconomyManager.formatPlain(LARGE), LARGE);
            assertFormatted(logged, EconomyManager.formatPlain(LARGER), LARGER);
            assertFalse(logged.contains(String.valueOf(LARGE)));
            assertFalse(logged.contains(String.valueOf(LARGER)));
        }
    }

    private static final double LARGE = 10_000_000.0D;
    private static final double LARGER = 20_000_000.0D;

    private static String vault(double amount) {
        return "\u00a4" + EconomyManager.formatPlain(amount);
    }

    private static void assertFormatted(String rendered, String expected, double raw) {
        assertTrue(rendered.contains(expected), () -> "expected [" + expected + "] in [" + rendered + "]");
        String scientific = String.valueOf(raw);
        if (!scientific.equals(expected)) {
            assertFalse(rendered.contains(scientific),
                    () -> "raw double [" + scientific + "] leaked into [" + rendered + "]");
        }
    }

    /**
     * Drives the #276 call sites. Market and route reward entry points are
     * package-private, and the treasury log sits inside restore, so the
     * harness calls those methods directly.
     */
    private static final Field BUKKIT_SERVER = bukkitServerField();

    private static Field bukkitServerField() {
        try {
            Field field = Bukkit.class.getDeclaredField("server");
            field.setAccessible(true);
            return field;
        } catch (NoSuchFieldException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static final class Harness implements AutoCloseable {
        private final AegisGuard plugin;
        private final FakeEconomy economy;
        private final Player player;
        private final Plot plot;
        private final TerritoryLifeService life;
        private Object marketCommands;
        private RouteService routes;
        private MockedStatic<Bukkit> bukkit;

        private Harness(AegisGuard plugin, FakeEconomy economy, Player player, Plot plot,
                        TerritoryLifeService life) {
            this.plugin = plugin;
            this.economy = economy;
            this.player = player;
            this.plot = plot;
            this.life = life;
        }

        static Harness market(Path dataFolder) throws Exception {
            FakeEconomy economy = new FakeEconomy();
            AegisGuard plugin = TestPlugin.create(dataFolder, economy);
            TerritoryLifeService life = mock(TerritoryLifeService.class);
            when(plugin.territoryLife()).thenReturn(life);

            UUID ownerId = UUID.randomUUID();
            World world = mock(World.class);
            when(world.getName()).thenReturn("world");
            Plot plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 15, 15);
            TestPlugin.store(plugin).addPlot(plot);

            Player player = mock(Player.class);
            when(player.getUniqueId()).thenReturn(ownerId);
            when(player.getName()).thenReturn("Owner");
            when(player.hasPermission(anyString())).thenReturn(true);
            when(player.getLocation()).thenReturn(new Location(world, 1, 64, 1));

            plugin.getConfig().set("full_plot_renting.enabled", true);
            plugin.getConfig().set("full_plot_renting.minimum_price", LARGE);
            plugin.getConfig().set("full_plot_renting.maximum_price", LARGER);
            plugin.getConfig().set("full_plot_renting.maximum_deposit", LARGE);

            Harness harness = new Harness(plugin, economy, player, plot, life);
            Constructor<?> ctor = Class.forName("com.aegisguard.commands.MarketCommands")
                    .getDeclaredConstructor(AegisGuard.class);
            ctor.setAccessible(true);
            harness.marketCommands = ctor.newInstance(plugin);
            return harness;
        }

        static Harness routes(Path dataFolder) throws Exception {
            // GUIManager's filler item calls Bukkit.getItemFactory during class init.
            MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
            try {
                ItemFactory items = mock(ItemFactory.class);
                bukkit.when(Bukkit::getItemFactory).thenReturn(items);
                Server server = mock(Server.class);
                when(server.getItemFactory()).thenReturn(items);
                BUKKIT_SERVER.set(null, server);

                FakeEconomy economy = new FakeEconomy();
                AegisGuard plugin = TestPlugin.create(dataFolder, economy);
                when(plugin.territoryLife()).thenReturn(mock(TerritoryLifeService.class));
                when(plugin.effects()).thenReturn(mock(EffectUtil.class));
                GUIManager gui = mock(GUIManager.class);
                when(plugin.gui()).thenReturn(gui);
                lenient().when(gui.tr(any(), anyString(), anyString())).thenAnswer(inv -> inv.getArgument(2));
                lenient().when(gui.title(any(), anyString(), anyString())).thenAnswer(inv -> inv.getArgument(2));
                lenient().when(gui.trList(any(), anyString(), anyList())).thenAnswer(inv -> inv.getArgument(2));
                when(plugin.getClaimBlockManager()).thenReturn(mock(ClaimBlockManager.class));
                plugin.getConfig().set("routes.enabled", true);
                plugin.getConfig().set("routes.rewards.enabled", true);

                Player player = mock(Player.class);
                when(player.getUniqueId()).thenReturn(UUID.randomUUID());
                when(player.getName()).thenReturn("Walker");
                when(player.hasPermission(anyString())).thenReturn(true);

                RouteService routes = new RouteService(plugin);
                routes.load();
                when(plugin.routes()).thenReturn(routes);
                Harness harness = new Harness(plugin, economy, player, null, null);
                harness.routes = routes;
                harness.bukkit = bukkit;
                return harness;
            } catch (RuntimeException | Error failure) {
                bukkit.close();
                clearBukkitServer();
                throw failure;
            }
        }

        static Harness snapshots(Path dataFolder) {
            FakeEconomy economy = new FakeEconomy();
            AegisGuard plugin = TestPlugin.create(dataFolder, economy);
            plugin.getConfig().set("snapshots.build_backup.engine", "none");
            Logger logger = Logger.getLogger("issue276-" + UUID.randomUUID());
            logger.setUseParentHandlers(false);
            logger.setLevel(Level.INFO);
            when(plugin.getLogger()).thenReturn(logger);
            when(plugin.scheduler().owns(any(Location.class))).thenReturn(true);
            UUID ownerId = UUID.randomUUID();
            Plot plot = new Plot(UUID.randomUUID(), ownerId, "Owner", "world", 0, 0, 10, 10);
            Player player = mock(Player.class);
            return new Harness(plugin, economy, player, plot, null);
        }

        void useVaultMoney() {
            doAnswer(inv -> vault(inv.getArgument(0)))
                    .when(economy.eco()).formatMoney(anyDouble());
        }

        void rent(String... tail) throws Exception {
            String[] args = new String[1 + tail.length];
            args[0] = "rent";
            System.arraycopy(tail, 0, args, 1, tail.length);
            invoke(marketCommands, "handleRentListing", new Class<?>[]{Player.class, String[].class}, player, args);
        }

        String sent() {
            ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
            verify(player, atLeastOnce()).sendMessage(captor.capture());
            return String.join("\n", captor.getAllValues());
        }

        String activityFallback() {
            return activity().getValue();
        }

        Map<String, String> activityVars() {
            return activity().getKey();
        }

        Route routeWithLargeReward() {
            Route route = routes.createRoute("Coast", player);
            route.setRewardMoney(LARGE);
            route.setRewardClaimBlocks(1);
            routes.saveRoute(route);
            return route;
        }

        String routeScreens(Route route) {
            List<String> shown = new ArrayList<>();
            bukkit.when(() -> Bukkit.createInventory(any(InventoryHolder.class), anyInt(), anyString()))
                    .thenReturn(mock(Inventory.class));
            try (MockedStatic<GUIManager> items = mockStatic(GUIManager.class, CALLS_REAL_METHODS)) {
                items.when(() -> GUIManager.hubOriginActive(any())).thenReturn(false);
                items.when(() -> GUIManager.createItem(any(Material.class), nullable(String.class), nullable(List.class)))
                        .thenAnswer(inv -> {
                            Object name = inv.getArgument(1);
                            shown.add(name == null ? "" : name.toString());
                            Object loreArg = inv.getArgument(2);
                            if (loreArg instanceof List<?> lore) {
                                for (Object line : lore) shown.add(line == null ? "" : line.toString());
                            }
                            return mock(ItemStack.class);
                        });
                new RoutesGUI(plugin).open(player);
                new RoutesGUI(plugin).openDetail(player, route);
                new RouteAdminGUI(plugin).openEdit(player, route);
            }
            return String.join("\n", shown);
        }

        Map<String, String> completionReward(Route route) throws Exception {
            RouteProgress progress = new RouteProgress(player.getUniqueId(), route.getId());
            invoke(routes, "grantCompletionReward",
                    new Class<?>[]{Player.class, Route.class, RouteProgress.class},
                    player, route, progress);
            @SuppressWarnings("unchecked")
            ArgumentCaptor<Map<String, String>> vars = ArgumentCaptor.forClass(Map.class);
            verify(plugin.msg()).send(eq(player), eq("route_completed_rewarded"), vars.capture());
            return vars.getValue();
        }

        String restoreTreasuryLog() throws Exception {
            Logger logger = plugin.getLogger();
            List<String> lines = new ArrayList<>();
            Handler handler = new Handler() {
                @Override public void publish(LogRecord record) {
                    if (record.getMessage() != null) lines.add(record.getMessage());
                }
                @Override public void flush() { }
                @Override public void close() { }
            };
            logger.addHandler(handler);
            try {
                plot.setTreasuryBalance(LARGE);
                ClaimSnapshot snapshot = new ClaimSnapshot(plot, ClaimSnapshot.SnapshotType.MANUAL, "before",
                        plot.getOwner());
                plot.setTreasuryBalance(LARGER);
                RestoreOperation operation = RestoreOperation.start(snapshot.getSnapshotId(), plot.getPlotId(),
                        plot.getOwner(), EnumSet.of(RestoreScope.IDENTITY_AND_BOUNDS), System.currentTimeMillis());
                World world = mock(World.class);
                when(world.getName()).thenReturn("world");
                SnapshotManager manager = new SnapshotManager(plugin);
                lines.clear();
                invoke(manager, "applyDataOnOwnedRegion",
                        new Class<?>[]{ClaimSnapshot.class, Plot.class, RestoreOperation.class,
                                CompletableFuture.class, Location.class, int.class},
                        snapshot, plot, operation, new CompletableFuture<>(),
                        new Location(world, 1, 64, 1), 0);
            } finally {
                logger.removeHandler(handler);
            }
            return String.join("\n", lines);
        }

        private Map.Entry<Map<String, String>, String> activity() {
            UUID plotId = plot.getPlotId();
            UUID playerId = player.getUniqueId();
            @SuppressWarnings("unchecked")
            ArgumentCaptor<Map<String, String>> vars = ArgumentCaptor.forClass(Map.class);
            ArgumentCaptor<String> fallback = ArgumentCaptor.forClass(String.class);
            verify(life).logKey(eq(plotId), eq(playerId), eq("RENTAL_LISTED"),
                    eq("activity_detail_rental_listed"), fallback.capture(), vars.capture());
            return Map.entry(vars.getValue(), fallback.getValue());
        }

        @Override
        public void close() {
            if (bukkit != null) bukkit.close();
            clearBukkitServer();
        }
    }

    private static void clearBukkitServer() {
        try {
            BUKKIT_SERVER.set(null, null);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void invoke(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        Method method = target.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        try {
            method.invoke(target, args);
        } catch (InvocationTargetException error) {
            if (error.getCause() instanceof Exception cause) throw cause;
            throw error;
        }
    }
}
