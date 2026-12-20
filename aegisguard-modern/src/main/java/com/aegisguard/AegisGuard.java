package com.aegisguard;

import com.aegisguard.util.Log;
import com.aegisguard.api.AegisGuardAPI;
import com.aegisguard.api.internal.DefaultAegisGuardAPI;
import com.aegisguard.admin.AdminCommand;
import com.aegisguard.audit.AuditService;
import com.aegisguard.claimblocks.ClaimBlockExchangeService;
import com.aegisguard.claimblocks.ClaimBlockManager;
import com.aegisguard.claimblocks.ClaimBlockTask;
import com.aegisguard.commands.AegisCommand;
import com.aegisguard.config.AGConfig;
import com.aegisguard.config.ConfigMigrationService;
import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.data.SQLDataStore;
import com.aegisguard.data.YMLDataStore;
import com.aegisguard.economy.ClaimPricingCalculator;
import com.aegisguard.economy.EconomyManager;
import com.aegisguard.economy.VaultHook;
import com.aegisguard.expansions.ExpansionRequestManager;
import com.aegisguard.gui.GUIListener;
import com.aegisguard.gui.GUIManager;
import com.aegisguard.groups.GroupManager;
import com.aegisguard.hooks.AegisPAPIExpansion;
import com.aegisguard.hooks.DiscordWebhook;
import com.aegisguard.hooks.MapHookManager;
import com.aegisguard.hooks.MobBarrierTask;
import com.aegisguard.hooks.WildernessRevertTask;
import com.aegisguard.hooks.market.MarketBridgeManager;
import com.aegisguard.hooks.protection.ProtectionHookManager;
import com.aegisguard.horizons.HorizonService;
import com.aegisguard.language.CodexEngine;
import com.aegisguard.language.LanguageResourceSynchronizer;
import com.aegisguard.listeners.BannedPlayerListener;
import com.aegisguard.listeners.LevelingListener;
import com.aegisguard.listeners.MarketStallListener;
import com.aegisguard.listeners.PlotGreetingListener;
import com.aegisguard.listeners.StarterKitListener;
import com.aegisguard.migration.MigrationManager;
import com.aegisguard.market.TradeStallService;
import com.aegisguard.notify.NotificationManager;
import com.aegisguard.protection.BlockProtectionListener;
import com.aegisguard.protection.ProtectionManager;
import com.aegisguard.selection.SelectionService;
import com.aegisguard.listeners.WandSafetyListener;
import com.aegisguard.scheduler.AegisScheduler;
import com.aegisguard.snapshots.SnapshotManager;
import com.aegisguard.territory.TerritoryLifeService;
import com.aegisguard.util.ConsoleMessages;
import com.aegisguard.util.EffectUtil;
import com.aegisguard.util.MessagesUtil;
import com.aegisguard.visualization.WandEquipListener;
import com.aegisguard.world.WorldRulesManager;
import com.aegisguard.util.Safe;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

public class AegisGuard extends JavaPlugin {
    private Log log;

    // --- SINGLETON PATTERN ---
    private static AegisGuard instance;

    public static AegisGuard getInstance() {
        return instance;
    }

    // --- MANAGERS ---
    private volatile AGConfig configMgr;
    private final AtomicBoolean reloading = new AtomicBoolean();
    private ConfigMigrationService configMigration;
    private IDataStore plotStore;
    private GUIManager gui;
    private ProtectionManager protection;
    private SelectionService selection;
    private com.aegisguard.onboarding.WelcomeService welcomeService;
    private com.aegisguard.admin.ServerZoneStewardship serverZoneStewardship;
    private VaultHook vault;
    private EconomyManager ecoManager;
    private AegisGuardAPI api;

    // Compatibility layer for other protection plugins (WorldGuard, etc.)
    private ProtectionHookManager protectionHooks;

    /** Optional CoreProtect logger. Inactive unless the hook is enabled and bound. */
    private com.aegisguard.hooks.BlockChangeLogger blockChanges =
            com.aegisguard.hooks.BlockChangeLogger.inactive();

    // Localized console / operational log helper (default language)
    private ConsoleMessages console;

    // Aegis Codex language engine (1.2.4+)
    private CodexEngine codex;
    private LanguageResourceSynchronizer languageSynchronizer;

    // Claim Block Manager (1.2.4+)
    private ClaimBlockManager claimBlockManager;
    private com.aegisguard.claimblocks.LevelBonusLedger levelBonusLedger;

    // Claim Block Exchange Service (1.2.5+)
    private ClaimBlockExchangeService claimBlockExchange;

    // Snapshot Manager (1.2.5+) - Rollback system for claims
    private SnapshotManager snapshotManager;

    // Fair Pricing Calculator (1.2.6+)
    private ClaimPricingCalculator pricingCalculator;

    // Migration Manager (1.2.6+) - Import claims from other plugins
    private MigrationManager migrationManager;

    // Notification Manager (1.2.6+) - Player notification preferences
    private NotificationManager notificationManager;
    private GroupManager groupManager;
    private MarketBridgeManager marketBridgeManager;
    private TradeStallService tradeStallService;
    private com.aegisguard.market.PlotAuctionService plotAuctionService;
    private com.aegisguard.territory.PlotEscrow plotEscrow;
    private com.aegisguard.territory.OwnershipChange ownershipChange;
    private TerritoryLifeService territoryLifeService;
    private com.aegisguard.territory.PlotDeletionService plotDeletionService;
    private com.aegisguard.claim.PlotMutationService plotMutationService;
    private HorizonService horizonService;
    private LevelingListener levelingListener;

    /**
     * MessagesUtil now acts as:
     * - legacy msg().get(...) compatibility bridge over CodexEngine
     * - one-time importer for legacy playerdata.yml language prefs
     *
     * IMPORTANT: This class must NOT depend on messages.yml anymore.
     */
    private MessagesUtil messages;
    private com.aegisguard.util.PlayerText playerText;

    private WorldRulesManager worldRules;
    private EffectUtil effectUtil;
    private ExpansionRequestManager expansionManager;

    // Staff Audit Ledger (1.3.0+)
    private AuditService auditService;
    private com.aegisguard.snapshots.RestoreRequestService restoreRequestService;
    private com.aegisguard.guestpass.GuestPassService guestPassService;
    private com.aegisguard.lockdown.LockdownService lockdownService;
    private com.aegisguard.routes.RouteService routeService;
    private com.aegisguard.arena.ArenaService arenaService;
    private com.aegisguard.groups.PartyService partyService;
    private com.aegisguard.groups.PartySidebarService partySidebarService;
    private com.aegisguard.groups.PartyMapService partyMapService;
    private com.aegisguard.arena.ArenaWorldService arenaWorldService;
    private com.aegisguard.arena.ArenaStagingService arenaStagingService;
    private com.aegisguard.arena.ArenaQueueService arenaQueueService;
    private com.aegisguard.arena.ArenaSchematicService arenaSchematicService;
    private com.aegisguard.alliance.AllianceManager allianceManager;
    private com.aegisguard.alliance.AllianceService allianceService;
    private com.aegisguard.travel.SafeTravelService safeTravelService;
    private com.aegisguard.beacon.BeaconService beaconService;
    private com.aegisguard.succession.SuccessionService successionService;
    private com.aegisguard.caravans.CaravanService caravanService;
    private com.aegisguard.gatherings.GatheringService gatheringService;
    private com.aegisguard.chat.PlotChatService plotChatService;
    private com.aegisguard.chat.HearthService hearthService;

    // Network (BungeeCord cross-server)
    private com.aegisguard.network.NetworkService networkService;
    private com.aegisguard.network.NetworkTravelService networkTravelService;
    private com.aegisguard.network.NetworkChatService networkChatService;
    private com.aegisguard.network.NetworkPlayerDataService networkPlayerDataService;
    private com.aegisguard.network.NetworkSocialSync networkSocialSync;
    private Object hearthVoicechatHook;
    private com.aegisguard.protection.FlightSkillService flightSkillService;
    private com.aegisguard.season.SeasonService seasonService;
    private com.aegisguard.biomes.BiomeService biomeService;

    // --- HOOKS ---
    private MapHookManager mapHookManager;
    private DiscordWebhook discord;
    private com.aegisguard.hooks.DiscordLinkManager discordLinkManager;
    private com.aegisguard.admin.WebAdminService webAdminService;

    private boolean isFolia = false;
    private AegisScheduler platformScheduler;

    // Task Objects
    private Object autoSaveTask;
    private Object upkeepTask;
    // Throttles "upkeep due" notices to once per interval per plot — a failed
    // charge is retried every check but the owner is not spammed each time.
    private Object wildernessRevertTask;
    private Object mobBarrierTask;
    private Object claimBlockTask;
    private Object rentalExpiryTask;
    private Object auctionSweepTask;
    private Object guestPassExpiryTask;
    private Object lockdownSweepTask;
    private Object scheduledSnapshotTask;
    private Object automaticPlayerBackupTask;
    private Object arenaTickTask;
    private Object caravanTickTask;
    private Object gatheringTickTask;
    private Object restoreRequestSweepTask;
    private Object bannedSweepTask;
    private BannedPlayerListener bannedPlayerListener;
    private ClaimBlockTask claimBlockTaskLogic;
    private AegisCommand playerCommand;

    // --- 1.2.6 QoL: runtime bypass toggle ("Master Key Mode") ---
    private final Set<UUID> bypassMode = ConcurrentHashMap.newKeySet();

    // --- GETTERS ---
    public AGConfig cfg() { return configMgr; }
    public com.aegisguard.config.Modules modules() {
        return com.aegisguard.config.Modules.of(getConfig());
    }
    public IDataStore store() { return plotStore; }
    public IDataStore getDataStore() { return plotStore; }
    public GUIManager gui() { return gui; }
    public GUIManager getGuiManager() { return gui; }
    public ProtectionManager protection() { return protection; }
    public ProtectionManager getProtectionManager() { return protection; }
    public SelectionService selection() { return selection; }
    public com.aegisguard.onboarding.WelcomeService onboarding() { return welcomeService; }
    public com.aegisguard.admin.ServerZoneStewardship serverZoneStewardship() { return serverZoneStewardship; }
    public SelectionService getSelection() { return selection; }
    public AegisCommand playerCommand() { return playerCommand; }
    public VaultHook vault() { return vault; }
    public EconomyManager eco() { return ecoManager; }
    public EconomyManager getEconomy() { return ecoManager; }
    public AegisGuardAPI api() { return api; }
    public AegisGuardAPI getApi() { return api; }

    public ProtectionHookManager protectionHooks() { return protectionHooks; }

    public com.aegisguard.hooks.BlockChangeLogger blockChanges() {
        return blockChanges == null ? com.aegisguard.hooks.BlockChangeLogger.inactive() : blockChanges;
    }
    public CodexEngine codex() { return codex; }

    public ClaimBlockManager getClaimBlockManager() { return claimBlockManager; }

    /**
     * Alias for getClaimBlockManager() - compatibility method
     */
    public ClaimBlockManager claimBlocks() { return claimBlockManager; }

    /** #239: per-player ledger of ascension levels whose bonus was already paid. */
    public com.aegisguard.claimblocks.LevelBonusLedger levelBonusLedger() { return levelBonusLedger; }

    // Exchange service getter
    public ClaimBlockExchangeService exchange() { return claimBlockExchange; }
    public ClaimBlockExchangeService getClaimBlockExchangeService() { return claimBlockExchange; }

    // Snapshot Manager getter
    public SnapshotManager getSnapshotManager() { return snapshotManager; }
    public SnapshotManager snapshots() { return snapshotManager; }

    // Fair Pricing Calculator getter (1.2.6+)
    public ClaimPricingCalculator getPricingCalculator() { return pricingCalculator; }
    public ClaimPricingCalculator pricing() { return pricingCalculator; }

    // Migration Manager getter (1.2.6+)
    public MigrationManager getMigrationManager() { return migrationManager; }
    public MigrationManager migration() { return migrationManager; }

    // Notification Manager getter (1.2.6+)
    public NotificationManager getNotificationManager() { return notificationManager; }
    public NotificationManager notifications() { return notificationManager; }
    public GroupManager getGroupManager() { return groupManager; }
    public GroupManager groups() { return groupManager; }
    private com.aegisguard.groups.GroupTreasury groupTreasury;
    public com.aegisguard.groups.GroupTreasury groupTreasury() {
        if (groupTreasury == null) groupTreasury = new com.aegisguard.groups.GroupTreasury(this);
        return groupTreasury;
    }
    private com.aegisguard.tasks.UpkeepPrepay upkeepPrepay;
    public com.aegisguard.tasks.UpkeepPrepay upkeepPrepay() {
        if (upkeepPrepay == null) {
            long intervalMs = Math.max(1L, getConfig().getLong("upkeep.check_interval_hours",
                    getConfig().getLong("economy.upkeep.interval_hours", 24L))) * 3_600_000L;
            upkeepPrepay = new com.aegisguard.tasks.UpkeepPrepay(plotStore,
                    com.aegisguard.tasks.PluginTaskPorts.upkeepSettings(this, intervalMs),
                    com.aegisguard.tasks.PluginTaskPorts.upkeepPorts(this),
                    this,
                    () -> getConfig().getBoolean("upkeep.allow_manager_prepay", false),
                    () -> Math.max(1, getConfig().getInt("upkeep.max_prepaid_periods", 1)));
        }
        return upkeepPrepay;
    }
    public MarketBridgeManager marketBridges() { return marketBridgeManager; }
    public MarketBridgeManager getMarketBridgeManager() { return marketBridgeManager; }
    public TradeStallService tradeStalls() { return tradeStallService; }
    public TradeStallService getTradeStallService() { return tradeStallService; }
    public TerritoryLifeService territoryLife() { return territoryLifeService; }
    public com.aegisguard.territory.PlotDeletionService plotDeletion() { return plotDeletionService; }
    public com.aegisguard.claim.PlotMutationService plotMutations() { return plotMutationService; }

    public com.aegisguard.market.PlotAuctionService auctions() { return plotAuctionService; }
    public com.aegisguard.territory.PlotEscrow plotEscrow() { return plotEscrow; }
    public com.aegisguard.territory.OwnershipChange ownershipChange() { return ownershipChange; }
    public HorizonService horizons() { return horizonService; }
    public LevelingListener ascensionEffects() { return levelingListener; }
    public ConfigMigrationService configMigration() { return configMigration; }

    /**
     * Legacy access (compat bridge).
     * This must NOT read messages.yml anymore.
     */
    public MessagesUtil msg() { return messages; }

    /** Player-authored text sanitizer (length caps + colour/format permission gating). */
    public com.aegisguard.util.PlayerText playerText() { return playerText; }

    /** Localized console logging using localization.default_language. */
    public ConsoleMessages console() {
        if (console == null) console = new ConsoleMessages(this);
        return console;
    }

    public WorldRulesManager worldRules() { return worldRules; }
    public EffectUtil effects() { return effectUtil; }
    public ExpansionRequestManager getExpansionRequestManager() { return expansionManager; }
    public ExpansionRequestManager expansions() { return expansionManager; }
    public AuditService audit() { return auditService; }
    public com.aegisguard.snapshots.RestoreRequestService restoreRequests() { return restoreRequestService; }
    public com.aegisguard.guestpass.GuestPassService guestPasses() { return guestPassService; }
    public com.aegisguard.lockdown.LockdownService lockdown() { return lockdownService; }
    public com.aegisguard.routes.RouteService routes() { return routeService; }
    public com.aegisguard.arena.ArenaService arena() { return arenaService; }
    public com.aegisguard.groups.PartyService parties() { return partyService; }
    public com.aegisguard.groups.PartySidebarService partySidebar() { return partySidebarService; }
    public com.aegisguard.groups.PartyMapService partyMaps() { return partyMapService; }
    public com.aegisguard.arena.ArenaWorldService arenaWorld() { return arenaWorldService; }
    public com.aegisguard.arena.ArenaStagingService arenaStaging() { return arenaStagingService; }
    public com.aegisguard.arena.ArenaQueueService arenaQueue() { return arenaQueueService; }
    public com.aegisguard.arena.ArenaSchematicService arenaSchematics() { return arenaSchematicService; }
    public com.aegisguard.alliance.AllianceManager alliances() { return allianceManager; }
    public com.aegisguard.alliance.AllianceService allianceService() { return allianceService; }
    public com.aegisguard.travel.SafeTravelService safeTravel() { return safeTravelService; }
    public com.aegisguard.beacon.BeaconService beacons() { return beaconService; }
    public com.aegisguard.succession.SuccessionService succession() { return successionService; }
    public com.aegisguard.caravans.CaravanService caravans() { return caravanService; }
    public com.aegisguard.gatherings.GatheringService gatherings() { return gatheringService; }
    public com.aegisguard.chat.PlotChatService plotChat() { return plotChatService; }
    public com.aegisguard.chat.HearthService hearth() { return hearthService; }
    public com.aegisguard.network.NetworkService network() { return networkService; }
    public com.aegisguard.network.NetworkTravelService networkTravel() { return networkTravelService; }
    public com.aegisguard.network.NetworkChatService networkChat() { return networkChatService; }
    public com.aegisguard.network.NetworkPlayerDataService networkPlayerData() { return networkPlayerDataService; }
    public com.aegisguard.network.NetworkSocialSync networkSocial() { return networkSocialSync; }
    public Object hearthVoice() { return hearthVoicechatHook; }
    public com.aegisguard.protection.FlightSkillService flightSkills() { return flightSkillService; }
    public com.aegisguard.season.SeasonService seasons() { return seasonService; }
    public com.aegisguard.biomes.BiomeService biomes() { return biomeService; }
    public DiscordWebhook getDiscord() { return discord; }
    public com.aegisguard.hooks.DiscordLinkManager discordLinks() { return discordLinkManager; }
    public MapHookManager getMapHooks() { return mapHookManager; }
    public com.aegisguard.admin.WebAdminService webAdmin() { return webAdminService; }
    public boolean isFolia() { return isFolia; }
    public AegisScheduler scheduler() { return platformScheduler; }

    private final java.util.concurrent.atomic.AtomicBoolean configSaveScheduled =
            new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * Run a config.yml mutation on the global thread, then schedule a coalesced
     * save. Funnels every YamlConfiguration write/serialize through one thread —
     * region-thread GUI clicks can no longer race the shared config tree, and a
     * burst of toggles produces a single disk flush instead of one per click.
     */
    public void runConfigWrite(Runnable mutation) {
        scheduler().runGlobal(() -> {
            try {
                mutation.run();
            } finally {
                requestConfigSave();
            }
        });
    }

    /** Coalesced {@link #saveConfig()} — extra requests during a flush schedule one follow-up. */
    public void requestConfigSave() {
        if (configSaveScheduled.compareAndSet(false, true)) {
            scheduler().runGlobal(() -> {
                configSaveScheduled.set(false);
                saveConfig();
            });
        }
    }

    public AGConfig getConfigManager() { return configMgr; }

    @Override
    public void onEnable() {
        instance = this;
        console = new ConsoleMessages(this);
        this.log = Log.of(this, "Core");
        com.aegisguard.util.Safe.configure(log.jul(),
                () -> getConfig().getBoolean("debug.thread_checks", false));

        // --- 1) Folia detection (safe) ---
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            isFolia = true;
            console().info("log_folia_detected", "Folia detected! Enabling Region Scheduler compatibility.");
        } catch (ClassNotFoundException e) {
            isFolia = false;
            console().info("log_standard_server", "Standard Bukkit/Spigot/Paper detected.");
        }
        platformScheduler = new AegisScheduler(this, isFolia);

        saveDefaultConfig();
        configMigration = new ConfigMigrationService(this);
        configMigration.migrate();
        languageSynchronizer = new LanguageResourceSynchronizer(this);
        ensureLocalizationFiles();

        // --- CONFIG + MESSAGES ---
        configMgr = new AGConfig(this);
        applyThreadChecks();

        // --- LANGUAGE ENGINE ---
        try {
            codex = new CodexEngine(this);
            console().info("log_codex_initialized", "Codex language engine initialized.");
        } catch (Exception t) {
            codex = null;
            console().warning("log_codex_init_failed", "Codex language engine failed to initialize: {ERROR}",
                    "ERROR", t.getMessage() == null ? "" : t.getMessage());
        }

        messages = new MessagesUtil(this);
        playerText = new com.aegisguard.util.PlayerText(this);
        com.aegisguard.hooks.BedrockClients.bind(this);

        // --- DATA STORE ---
        String backend = resolveConfiguredStorageBackend();
        if (isSqlStorageBackend(backend)) {
            plotStore = new SQLDataStore(this);
        } else {
            plotStore = new YMLDataStore(this);
        }
        plotStore.load();

        // --- NETWORK (BungeeCord cross-server; self-disables unless mysql/mariadb shared) ---
        networkService = new com.aegisguard.network.NetworkService(this);
        networkService.start();
        networkTravelService = new com.aegisguard.network.NetworkTravelService(this);
        networkChatService = new com.aegisguard.network.NetworkChatService(this);
        networkChatService.start();
        networkPlayerDataService = new com.aegisguard.network.NetworkPlayerDataService(this);
        networkPlayerDataService.start();
        networkSocialSync = new com.aegisguard.network.NetworkSocialSync(this);
        if (networkService.isNetworked()) {
            getServer().getPluginManager().registerEvents(
                    new com.aegisguard.network.NetworkJoinListener(this), this);
        }

        // --- MANAGERS ---
        gui = new GUIManager(this);
        protection = new ProtectionManager(this);
        selection = new SelectionService(this);
        welcomeService = new com.aegisguard.onboarding.WelcomeService(this);
        serverZoneStewardship = new com.aegisguard.admin.ServerZoneStewardship(this);
        worldRules = new WorldRulesManager(this);
        effectUtil = new EffectUtil(this);
        expansionManager = new ExpansionRequestManager(this);
        snapshotManager = new SnapshotManager(this);
        restoreRequestService = new com.aegisguard.snapshots.RestoreRequestService(this);
        auditService = new AuditService(this);
        guestPassService = new com.aegisguard.guestpass.GuestPassService(this);
        lockdownService = new com.aegisguard.lockdown.LockdownService(this);
        routeService = new com.aegisguard.routes.RouteService(this);
        arenaService = new com.aegisguard.arena.ArenaService(this);
        arenaWorldService = new com.aegisguard.arena.ArenaWorldService(this);
        arenaStagingService = new com.aegisguard.arena.ArenaStagingService(this);
        arenaQueueService = new com.aegisguard.arena.ArenaQueueService(this);
        // WorldEdit/FAWE are soft-depends: constructing the schematic service
        // loads com.sk89q types, so gate it exactly like PlotBuildBackup —
        // callers already null-check arenaSchematics().
        try {
            Class.forName("com.sk89q.worldedit.WorldEdit", false,
                    getClass().getClassLoader());
            arenaSchematicService = new com.aegisguard.arena.ArenaSchematicService(this);
        } catch (Exception | LinkageError t) {
            arenaSchematicService = null;
            log.info("log_boot_arena_we_missing", "WorldEdit/FAWE not installed; instanced arena maps are unavailable.");
        }
        try {
            arenaWorldService.ensureWorld();
        } catch (Exception | LinkageError t) {
            log.warn("log_boot_arena_world_failed", "Arena world setup failed: {ERROR}", t);
        }
        allianceManager = new com.aegisguard.alliance.AllianceManager(this);
        allianceService = new com.aegisguard.alliance.AllianceService(this);
        safeTravelService = new com.aegisguard.travel.SafeTravelService(this);
        beaconService = new com.aegisguard.beacon.BeaconService(this);
        successionService = new com.aegisguard.succession.SuccessionService(this);
        caravanService = new com.aegisguard.caravans.CaravanService(this);
        partyService = new com.aegisguard.groups.PartyService(this);
        partySidebarService = new com.aegisguard.groups.PartySidebarService(this, partyService);
        partyService.setSidebar(partySidebarService);
        Bukkit.getPluginManager().registerEvents(partyService, this);
        partyMapService = new com.aegisguard.groups.PartyMapService(this, partyService);
        Bukkit.getPluginManager().registerEvents(partyMapService, this);
        partyService.start();
        partySidebarService.start();
        gatheringService = new com.aegisguard.gatherings.GatheringService(this);
        plotChatService = new com.aegisguard.chat.PlotChatService(this);
        hearthService = new com.aegisguard.chat.HearthService(this);
        flightSkillService = new com.aegisguard.protection.FlightSkillService(this);
        seasonService = new com.aegisguard.season.SeasonService(this);
        biomeService = new com.aegisguard.biomes.BiomeService(this);
        pricingCalculator = new ClaimPricingCalculator(this);
        migrationManager = new MigrationManager(this);
        groupManager = new GroupManager(this);
        marketBridgeManager = new MarketBridgeManager(this);
        tradeStallService = new TradeStallService(this);

        // Notification Manager (1.2.6+) - per-player notification preferences
        try {
            this.notificationManager = new NotificationManager(this);
            console().info("log_notifications_initialized", "Notification Manager initialized.");
        } catch (Exception t) {
            this.notificationManager = null;
            console().warning("log_notifications_init_failed", "NotificationManager failed to initialize: {ERROR}",
                    "ERROR", t.getMessage() == null ? "" : t.getMessage());
        }

        // ClaimBlocks (1.2.4+)
        claimBlockManager = new ClaimBlockManager(this);
        claimBlockExchange = new ClaimBlockExchangeService(this);
        levelBonusLedger = new com.aegisguard.claimblocks.LevelBonusLedger(this);

        // --- HOOKS ---
        protectionHooks = new ProtectionHookManager(this);
        mapHookManager = new MapHookManager(this);
        discord = new DiscordWebhook(this);
        discordLinkManager = new com.aegisguard.hooks.DiscordLinkManager(this);
        webAdminService = new com.aegisguard.admin.WebAdminService(this);

        // Vault (optional)
        vault = new VaultHook(this);
        ecoManager = new EconomyManager(this);
        territoryLifeService = new TerritoryLifeService(this);
        plotDeletionService = new com.aegisguard.territory.PlotDeletionService(this);
        plotMutationService = new com.aegisguard.claim.PlotMutationService(this);
        plotAuctionService = new com.aegisguard.market.PlotAuctionService(this);
        plotEscrow = new com.aegisguard.territory.PlotEscrow(this);
        ownershipChange = new com.aegisguard.territory.OwnershipChange(this);
        horizonService = new HorizonService(this);
        api = new DefaultAegisGuardAPI(this);
        getServer().getServicesManager().register(AegisGuardAPI.class, api, this,
                org.bukkit.plugin.ServicePriority.Normal);

        // --- COMMANDS ---
        PluginCommand cmd = getCommand("aegis");
        if (cmd != null) {
            AegisCommand aegisCmd = new AegisCommand(this);
            this.playerCommand = aegisCmd;
            cmd.setExecutor(aegisCmd);
            cmd.setTabCompleter(aegisCmd);
        }

        PluginCommand admin = getCommand("aegisadmin");
        if (admin != null) {
            AdminCommand adminCmd = new AdminCommand(this);
            admin.setExecutor(adminCmd);
            admin.setTabCompleter(adminCmd);
        }

        // Dynamic /hub + /lobby for BungeeCord-style networks — registered only
        // when networking is live and the config opts in. They fall back to
        // world spawn when no hub backend is configured, and politely yield to
        // another plugin that already owns the bare name (CommandMap registers
        // under the aegisguard: prefix automatically in that case).
        if (networkService != null && networkService.isNetworked()
                && getConfig().getBoolean("network.hub.register_commands", true)
                && playerCommand != null) {
            registerAliasCommand("hub", "Travel to the network hub");
            registerAliasCommand("lobby", "Travel to the network hub (lobby)");
        }

        // Load async data (safe)
        runGlobalAsync(() -> {
            loadPersistentState("expansion requests", () -> {
                if (expansionManager != null) expansionManager.load();
            });
            loadPersistentState("territory snapshots", () -> {
                if (snapshotManager != null) snapshotManager.load();
            });
            loadPersistentState("audit ledger", () -> {
                if (auditService != null) auditService.load();
            });
            loadPersistentState("restore requests", () -> {
                if (restoreRequestService != null) restoreRequestService.load();
            });
            loadPersistentState("plot groups", () -> {
                if (groupManager != null) groupManager.load();
                // Self-heal links to plots deleted before detachPlot existed (#199).
                if (groupManager != null && store() != null) groupManager.cleanupMissingPlotLinks();
                if (networkSocialSync != null) networkSocialSync.pullGroups(groupManager);
            });
            loadPersistentState("routes and route progress", () -> {
                if (routeService != null) routeService.load();
            });
            loadPersistentState("teleport beacons", () -> {
                if (beaconService != null) beaconService.load();
            });
            loadPersistentState("caravans", () -> {
                if (caravanService != null) {
                    caravanService.load();
                    caravanService.resumeOverdue(System.currentTimeMillis());
                }
            });
            loadPersistentState("gatherings", () -> {
                if (gatheringService != null) gatheringService.load();
            });
            loadPersistentState("arena state", () -> {
                if (arenaService != null) {
                    arenaService.load();
                    arenaService.recoverIncompleteRunsOnEnable();
                }
            });
            loadPersistentState("alliances", () -> {
                if (allianceManager != null) allianceManager.load();
                if (networkSocialSync != null) networkSocialSync.pullAlliances(allianceManager);
            });

            loadPersistentState("unclaim refund payer binding", () -> {
                // Bind pre-#212 purchase records to their current owner unless
                // the activity log already shows a sale or auction (#212).
                com.aegisguard.economy.RefundPayerMigration.run(this);
            });

            // ✅ NotificationManager loads data inside constructor + reload()
            // ❌ Do NOT call notificationManager.loadData() (it's private).
        });

        // Register Events
        Bukkit.getPluginManager().registerEvents(new GUIListener(this), this);
        if (gui != null && gui.roles() != null) {
            Bukkit.getPluginManager().registerEvents(gui.roles(), this);
        }
        if (gui != null && gui.guestPasses() != null) {
            Bukkit.getPluginManager().registerEvents(gui.guestPasses(), this);
        }
        Bukkit.getPluginManager().registerEvents(guestPassService, this);
        Bukkit.getPluginManager().registerEvents(safeTravelService, this);
        Bukkit.getPluginManager().registerEvents(territoryLifeService, this);
        Bukkit.getPluginManager().registerEvents(protection, this);
        registerSanctuaryExhaustionListener();
        registerPaperMobBoundaryListener();
        registerPaperTNTPrimeListener();
        Bukkit.getPluginManager().registerEvents(selection, this);
        Bukkit.getPluginManager().registerEvents(new BlockProtectionListener(this), this);
        Bukkit.getPluginManager().registerEvents(
                new com.aegisguard.snapshots.RestoreMaintenanceListener(this), this);

        Bukkit.getPluginManager().registerEvents(new PlotGreetingListener(this), this);
        Bukkit.getPluginManager().registerEvents(new WandSafetyListener(this), this);
        Bukkit.getPluginManager().registerEvents(new StarterKitListener(this), this);
        Bukkit.getPluginManager().registerEvents(new com.aegisguard.guidance.FirstClaimGuidanceListener(this), this);
        Bukkit.getPluginManager().registerEvents(new com.aegisguard.routes.RouteDiscoveryListener(this), this);
        Bukkit.getPluginManager().registerEvents(new com.aegisguard.beacon.BeaconListener(this), this);
        Bukkit.getPluginManager().registerEvents(new com.aegisguard.caravans.CaravanListener(this), this);
        Bukkit.getPluginManager().registerEvents(new com.aegisguard.gatherings.GatheringListener(this), this);
        Bukkit.getPluginManager().registerEvents(new com.aegisguard.chat.PlotChatListener(this), this);
        Bukkit.getPluginManager().registerEvents(new com.aegisguard.chat.HearthListener(this), this);
        Bukkit.getPluginManager().registerEvents(new com.aegisguard.hooks.DiscordEventListener(this), this);
        registerHearthVoicechatHook();
        if (arenaService != null) {
            Bukkit.getPluginManager().registerEvents(new com.aegisguard.arena.ArenaListener(arenaService), this);
        }
        levelingListener = new LevelingListener(this);
        Bukkit.getPluginManager().registerEvents(levelingListener, this);
        if (flightSkillService != null) {
            Bukkit.getPluginManager().registerEvents(flightSkillService, this);
        }
        Bukkit.getPluginManager().registerEvents(new com.aegisguard.listeners.MigrationWandListener(this), this);
        Bukkit.getPluginManager().registerEvents(new MarketStallListener(this), this);
        Bukkit.getPluginManager().registerEvents(new WandEquipListener(this), this);
        bannedPlayerListener = new BannedPlayerListener(this);
        Bukkit.getPluginManager().registerEvents(bannedPlayerListener, this);
        Bukkit.getPluginManager().registerEvents(horizonService, this);

        // Tasks (robust + cancelable)
        startAutoSaver();
        startUpkeepTask();
        startWildernessRevertTask();
        startMobBarrierTask();
        startClaimBlockTask();
        startRentalExpiryTask();
        startAuctionSweepTask();
        startGuestPassExpiryTask();
        startLockdownSweepTask();
        startScheduledSnapshotTask();
        startAutomaticPlayerBackupTask();
        startArenaTickTask();
        startCaravanTickTask();
        startGatheringTickTask();
        startRestoreRequestSweep();
        startBannedPlotSweep();

        // PlaceholderAPI (optional)
        if (Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null) {
            new AegisPAPIExpansion(this).register();
        }

        refreshCoreProtectHook();

        console().info("log_enabled", "AegisGuard enabled.");
        logStartupSummary();
    }

    /**
     * One-line platform/storage/module/hook summary for admins reading server logs.
     * Deliberately plain English — console output is not localized.
     */
    private void logStartupSummary() {
        int enabled = 0;
        for (com.aegisguard.config.Modules.Id id : com.aegisguard.config.Modules.Id.values()) {
            if (modules() != null && modules().on(id)) enabled++;
        }
        StringBuilder hooks = new StringBuilder();
        if (vault != null && vault.isEnabled()) hooks.append("Vault");
        if (Bukkit.getPluginManager().getPlugin("WorldEdit") != null
                || Bukkit.getPluginManager().getPlugin("FastAsyncWorldEdit") != null) {
            if (hooks.length() > 0) hooks.append(", ");
            hooks.append("WorldEdit");
        }
        if (Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null) {
            if (hooks.length() > 0) hooks.append(", ");
            hooks.append("PlaceholderAPI");
        }
        if (blockChanges().active()) {
            if (hooks.length() > 0) hooks.append(", ");
            hooks.append("CoreProtect");
        }
        if (hooks.length() == 0) hooks.append("none");
        log.info("log_boot_ready", "Ready: platform={PLATFORM} storage={STORAGE} modules={ENABLED}/{TOTAL} hooks={HOOKS}", "PLATFORM", isFolia ? "Folia" : "Bukkit", "STORAGE", plotStore instanceof SQLDataStore ? "SQL" : "YML", "ENABLED", String.valueOf(enabled), "TOTAL", String.valueOf(com.aegisguard.config.Modules.Id.values().length), "HOOKS", String.valueOf(hooks));
    }

    /**
     * Bind CoreProtect only when the config asks for it and the plugin is installed.
     * The hook class is loaded by name so a missing CoreProtect jar never breaks enable.
     * Logging itself runs on the region thread that already owns the block edit.
     */
    private void refreshCoreProtectHook() {
        blockChanges = com.aegisguard.hooks.BlockChangeLogger.inactive();
        if (!getConfig().getBoolean("hooks.coreprotect.enabled", false)) return;
        if (Bukkit.getPluginManager().getPlugin("CoreProtect") == null) {
            console().warning("log_coreprotect_missing",
                    "CoreProtect logging is enabled, but CoreProtect is not installed.");
            return;
        }
        try {
            Class<?> type = Class.forName("com.aegisguard.hooks.CoreProtectHook");
            Object created = type.getMethod("create", AegisGuard.class).invoke(null, this);
            if (created instanceof com.aegisguard.hooks.BlockChangeLogger logger && logger.active()) {
                blockChanges = logger;
                String user = getConfig().getString("hooks.coreprotect.user", "#aegisguard");
                console().info("log_coreprotect_hooked",
                        "CoreProtect hook enabled. AegisGuard block edits will be logged as {USER}.",
                        "USER", user == null || user.isBlank() ? "#aegisguard" : user);
            } else {
                console().warning("log_coreprotect_bind_failed",
                        "CoreProtect is installed, but the logging hook could not bind its API.");
            }
        } catch (Exception | LinkageError error) {
            console().warning("log_coreprotect_hook_failed",
                    "Could not enable CoreProtect hook: {ERROR}",
                    "ERROR", error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
        }
    }

    private final java.util.Set<String> dynamicCommands = new java.util.HashSet<>();

    /**
     * Register a top-level command through the server CommandMap (not plugin.yml)
     * so /hub and /lobby only exist when the network feature is enabled.
     */
    private void registerAliasCommand(String name, String description) {
        try {
            org.bukkit.command.CommandMap map = com.aegisguard.util.Compat.commandMap(getServer());
            if (map == null) return;
            org.bukkit.command.Command command = new org.bukkit.command.Command(name) {
                @Override
                public boolean execute(org.bukkit.command.CommandSender sender, String label, String[] args) {
                    if (sender instanceof Player p && playerCommand != null) {
                        playerCommand.hub(p);
                    } else if (msg() != null) {
                        msg().send(sender, "players_only");
                    }
                    return true;
                }
            };
            command.setDescription(description);
            command.setUsage("/" + name);
            map.register("aegisguard", command);
            dynamicCommands.add(name);
            dynamicCommands.add("aegisguard:" + name);
        } catch (Exception t) {
            log.warn("log_boot_command_failed", "Could not register /{COMMAND}: {ERROR}", t, "COMMAND", name);
        }
    }

    /** Remove CommandMap aliases on disable so /reload leaves no stale commands. */
    private void unregisterAliasCommands() {
        if (dynamicCommands.isEmpty()) return;
        Safe.run(() -> {
            org.bukkit.command.CommandMap map = com.aegisguard.util.Compat.commandMap(getServer());
            if (map == null) return;
            var known = com.aegisguard.util.Compat.knownCommands(map);
            for (String key : dynamicCommands) known.remove(key);
        }, "AegisGuard.unregisterAliases");
        dynamicCommands.clear();
    }

    private void registerSanctuaryExhaustionListener() {
        try {
            Class.forName("org.bukkit.event.entity.EntityExhaustionEvent", false, getClassLoader());
            Class<?> listenerType = Class.forName(
                    "com.aegisguard.protection.SanctuaryExhaustionListener",
                    true,
                    getClassLoader()
            );
            org.bukkit.event.Listener listener = (org.bukkit.event.Listener) listenerType
                    .getConstructor(AegisGuard.class)
                    .newInstance(this);
            Bukkit.getPluginManager().registerEvents(listener, this);
        } catch (ClassNotFoundException ignored) {
            // 1.20.0–1.20.2: FoodLevelChangeEvent still blocks hunger loss.
        } catch (ReflectiveOperationException | LinkageError error) {
            console().warning("log_sanctuary_exhaustion_failed",
                    "Could not enable sanctuary exhaustion protection: {ERROR}",
                    "ERROR", error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
        }
    }

    private void registerPaperMobBoundaryListener() {
        try {
            Class.forName("io.papermc.paper.event.entity.EntityMoveEvent", false, getClassLoader());
            Class<?> listenerType = Class.forName(
                    "com.aegisguard.protection.PaperMobBoundaryListener",
                    true,
                    getClassLoader()
            );
            org.bukkit.event.Listener listener = (org.bukkit.event.Listener) listenerType
                    .getConstructor(AegisGuard.class)
                    .newInstance(this);
            Bukkit.getPluginManager().registerEvents(listener, this);
        } catch (ClassNotFoundException ignored) {
            console().info("log_paper_mob_fallback",
                    "Paper entity movement API not found; using the Spigot mob-barrier fallback.");
        } catch (ReflectiveOperationException | LinkageError error) {
            console().warning("log_paper_mob_failed", "Could not enable the Paper mob boundary: {ERROR}",
                    "ERROR", error.getMessage() == null ? "" : error.getMessage());
        }
    }

    private void registerPaperTNTPrimeListener() {
        try {
            Class.forName("com.destroystokyo.paper.event.block.TNTPrimeEvent", false, getClassLoader());
            Class<?> listenerType = Class.forName(
                    "com.aegisguard.protection.PaperTNTPrimeListener",
                    true,
                    getClassLoader()
            );
            org.bukkit.event.Listener listener = (org.bukkit.event.Listener) listenerType
                    .getConstructor(AegisGuard.class)
                    .newInstance(this);
            Bukkit.getPluginManager().registerEvents(listener, this);
        } catch (ClassNotFoundException ignored) {
            // Spigot servers without the Paper event API: arrow-lit TNT stays
            // governed by the explosions/tnt-damage wards.
        } catch (ReflectiveOperationException | LinkageError error) {
            console().warning("log_paper_tnt_prime_failed", "Could not enable the Paper TNT prime ward: {ERROR}",
                    "ERROR", error.getMessage() == null ? "" : error.getMessage());
        }
    }

    private void registerHearthVoicechatHook() {
        boolean hearthVoice = getConfig().getBoolean("hearth.voicechat", true);
        if (!hearthVoice) return;
        if (Bukkit.getPluginManager().getPlugin("voicechat") == null) return;
        try {
            Class<?> serviceType = Class.forName("de.maxhenkel.voicechat.api.BukkitVoicechatService");
            Object service = getServer().getServicesManager().load(serviceType);
            Class<?> hookType = Class.forName("com.aegisguard.hooks.HearthVoicechatHook");
            Object hook = hookType.getConstructor(AegisGuard.class).newInstance(this);
            if (service != null) {
                serviceType.getMethod("registerPlugin",
                                Class.forName("de.maxhenkel.voicechat.api.VoicechatPlugin"))
                        .invoke(service, hook);
            } else {
                console().warning("log_voicechat_service_missing",
                        "Simple Voice Chat is installed, but BukkitVoicechatService is not ready.");
            }
            if (hook instanceof org.bukkit.event.Listener listener) {
                Bukkit.getPluginManager().registerEvents(listener, this);
            }
            hearthVoicechatHook = hook;
            console().info("log_voicechat_hooked", "Simple Voice Chat hook enabled for AegisGuard voice scopes.");
        } catch (ClassNotFoundException ignored) {
            // voicechat-api is not on the classpath; text Hearth still works.
        } catch (ReflectiveOperationException | LinkageError error) {
            console().warning("log_voicechat_hook_failed",
                    "Could not enable Simple Voice Chat hook: {ERROR}",
                    "ERROR", error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
        }
    }

    public void refreshHearthVoice(org.bukkit.entity.Player player) {
        Object hook = hearthVoicechatHook;
        if (hook == null || player == null) return;
        try {
            hook.getClass().getMethod("refreshLater", org.bukkit.entity.Player.class).invoke(hook, player);
        } catch (ReflectiveOperationException ignored) {
        }
    }

    public void refreshAllHearthVoice() {
        for (org.bukkit.entity.Player online : Bukkit.getOnlinePlayers()) {
            refreshHearthVoice(online);
        }
    }

    @Override
    public void onDisable() {
        // Expose the API facade to other plugins until shutdown begins.
        Safe.run(() -> getServer().getServicesManager().unregister(AegisGuardAPI.class, api),
                "AegisGuard.unregisterApi");
        // Cancel tasks safely
        cancelRecurringTasks();
        if (snapshotManager != null) snapshotManager.shutdownOperations();
        if (partyMapService != null) partyMapService.shutdown();
        if (partySidebarService != null) partySidebarService.shutdown();
        if (partyService != null) partyService.shutdown();
        if (plotChatService != null) plotChatService.clearAll();
        if (webAdminService != null) webAdminService.shutdown();
        // Flush shared player data + stop channels before the SQL pool closes.
        Safe.run(() -> {
            if (networkPlayerDataService != null) networkPlayerDataService.stop();
            if (networkChatService != null) networkChatService.stop();
            if (networkService != null) networkService.stop();
        }, "AegisGuard.stopNetwork");
        unregisterAliasCommands();
        if (platformScheduler != null) platformScheduler.shutdown();

        // Freeze active-playtime sessions before the final save so downtime never consumes them.
        try {
            if (guestPassService != null) {
                guestPassService.freezeAllActiveSessions();
            }
        } catch (Exception t) {
            console().warning("log_guest_pass_freeze_failed", "Failed to freeze Guest Pass sessions: {ERROR}",
                    "ERROR", t.getMessage() == null ? "" : t.getMessage());
        }

        // Save plot + player data safely
        try {
            if (plotStore != null) {
                plotStore.saveSync();
                plotStore.shutdown();
            }
        } catch (Exception t) {
            console().warning("log_save_plot_store_failed", "Failed to save plot store: {ERROR}",
                    "ERROR", t.getMessage() == null ? "" : t.getMessage());
        }

        try {
            if (claimBlockManager != null) claimBlockManager.save();
        } catch (Exception t) {
            console().warning("log_save_claim_blocks_failed", "Failed to save claim blocks: {ERROR}",
                    "ERROR", t.getMessage() == null ? "" : t.getMessage());
        }

        // Synchronous ledger flush — recordPaid's async save is dropped once the
        // scheduler is down, and a lost marker re-pays the level bonus (#239).
        try {
            if (levelBonusLedger != null) levelBonusLedger.save();
        } catch (Exception t) {
            console().warning("log_save_level_bonus_failed", "Failed to save the level-bonus ledger: {ERROR}",
                    "ERROR", t.getMessage() == null ? "" : t.getMessage());
        }

        try {
            if (claimBlockExchange != null) claimBlockExchange.shutdown();
        } catch (Exception t) {
            console().warning("log_claimblocks_exchange_shutdown_failed",
                    "Failed to shut down ClaimBlocks exchange: {ERROR}",
                    "ERROR", t.getMessage() == null ? "" : t.getMessage());
        }

        try {
            if (snapshotManager != null) snapshotManager.save();
        } catch (Exception t) {
            console().warning("log_save_snapshots_failed", "Failed to save snapshots: {ERROR}",
                    "ERROR", t.getMessage() == null ? "" : t.getMessage());
        }

        try {
            if (expansionManager != null) expansionManager.save();
        } catch (Exception t) {
            console().warning("log_save_expansions_failed", "Failed to save expansion requests: {ERROR}",
                    "ERROR", t.getMessage() == null ? "" : t.getMessage());
        }

        try {
            if (auditService != null) auditService.save();
        } catch (Exception t) {
            console().warning("log_save_audit_failed", "Failed to save the audit ledger: {ERROR}",
                    "ERROR", t.getMessage() == null ? "" : t.getMessage());
        }

        try {
            if (restoreRequestService != null) restoreRequestService.save();
        } catch (Exception t) {
            log.warn("log_shutdown_restore_requests_failed", "Failed to save restore requests: {ERROR}", t);
        }

        try {
            if (groupManager != null && groupManager.isDirty()) groupManager.save();
        } catch (Exception t) {
            console().warning("log_save_groups_failed", "Failed to save groups: {ERROR}",
                    "ERROR", t.getMessage() == null ? "" : t.getMessage());
        }

        try {
            if (routeService != null) routeService.save();
        } catch (Exception t) {
            console().warning("log_save_routes_failed", "Failed to save routes: {ERROR}",
                    "ERROR", t.getMessage() == null ? "" : t.getMessage());
        }

        try {
            if (beaconService != null) beaconService.save();
        } catch (Exception t) {
            log.warn("log_shutdown_beacons_failed", "Failed to save teleport beacons: {ERROR}", t);
        }

        try {
            if (caravanService != null) caravanService.save();
        } catch (Exception t) {
            log.warn("log_shutdown_caravans_failed", "Failed to save caravans: {ERROR}", t);
        }

        try {
            if (gatheringService != null) gatheringService.save();
        } catch (Exception t) {
            log.warn("log_shutdown_gatherings_failed", "Failed to save gatherings: {ERROR}", t);
        }

        try {
            if (flightSkillService != null) flightSkillService.save();
        } catch (Exception t) {
            log.warn("log_shutdown_flight_failed", "Failed to save flight skills: {ERROR}", t);
        }

        try {
            if (seasonService != null) seasonService.save();
        } catch (Exception t) {
            log.warn("log_shutdown_seasons_failed", "Failed to save seasons: {ERROR}", t);
        }

        try {
            if (arenaService != null) arenaService.save();
        } catch (Exception t) {
            log.warn("log_shutdown_arena_failed", "Failed to save arena data: {ERROR}", t);
        }

        try {
            if (allianceManager != null) allianceManager.save();
        } catch (Exception t) {
            console().warning("log_save_alliances_failed", "Failed to save alliances: {ERROR}",
                    "ERROR", t.getMessage() == null ? "" : t.getMessage());
        }

        try {
            if (territoryLifeService != null) territoryLifeService.save();
        } catch (Exception t) {
            console().warning("log_save_territory_life_failed", "Failed to save territory life data: {ERROR}",
                    "ERROR", t.getMessage() == null ? "" : t.getMessage());
        }

        // Synchronous ledger flush. recordVisit/recordLike only mark the ledger
        // dirty; their coalesced async flush is dropped once the scheduler is
        // shut down, so pending visit/like rows must be written here (#247).
        try {
            if (horizonService != null) horizonService.save();
        } catch (Exception t) {
            console().warning("log_save_horizons_failed", "Failed to save Horizon reward data: {ERROR}",
                    "ERROR", t.getMessage() == null ? "" : t.getMessage());
        }

        // Save notification prefs
        if (notificationManager != null && notificationManager.isDirty()) notificationManager.saveData();

        console().info("log_disabled", "AegisGuard disabled.");
    }

    public boolean isAdmin(Player player) {
        if (player == null) return false;
        boolean trustOps = getConfig().getBoolean("admin.trust_operators", true);
        if (!trustOps) {
            return player.hasPermission("aegis.admin");
        }
        return player.isOp() || player.hasPermission("aegis.admin");
    }

    /**
     * 1.2.6 QoL: Runtime bypass toggle.
     * This is separate from the static "aegis.bypass" permission.
     */
    public boolean isBypassing(Player player) {
        if (player == null) return false;
        return bypassMode.contains(player.getUniqueId());
    }

    /**
     * Toggle runtime bypass mode for this player.
     * Requires permissions (checked by the caller command).
     *
     * @return true if bypass is now enabled, false if disabled
     */
    public boolean toggleBypass(Player player) {
        if (player == null) return false;
        UUID uuid = player.getUniqueId();
        if (bypassMode.contains(uuid)) {
            bypassMode.remove(uuid);
            return false;
        }
        bypassMode.add(uuid);
        return true;
    }

    /**
     * Drop runtime bypass state for a player. Master Key is a live-session
     * safety tool — it must not survive a disconnect, so a staff member who
     * forgets to turn it off can't leave it armed while they are away.
     */
    public void clearBypass(UUID playerId) {
        if (playerId != null) bypassMode.remove(playerId);
    }

    /**
     * Check if sounds are enabled for a player.
     * Checks global config first, then player-specific preference.
     */
    public boolean isSoundEnabled(Player player) {
        if (player == null) return false;

        // Check global setting first
        if (!cfg().globalSoundsEnabled()) {
            return false;
        }

        // Check player-specific setting (default: true)
        return getConfig().getBoolean("sounds.players." + player.getUniqueId(), true);
    }

    // ---------------------------------------------------------------------
    // Schedulers (Folia compatible) + 1.2.5 compat wrappers
    // ---------------------------------------------------------------------

    /**
     * 1.2.5 compat: run on main thread (Bukkit) or global region (Folia).
     *
     * @deprecated Use {@link AegisScheduler#runGlobal(Runnable)} via {@link #scheduler()}.
     */
    @Deprecated
    public void runMainGlobal(Runnable task) {
        runSync(task);
    }

    /**
     * Run a task on the main thread (Bukkit) or global region (Folia).
     */
    public void runSync(Runnable task) {
        if (platformScheduler != null) platformScheduler.runGlobal(task);
    }

    /**
     * Run a task on the entity's region (Folia) or main thread (Bukkit).
     *
     * @deprecated Use {@link AegisScheduler#runEntity(org.bukkit.entity.Entity, Runnable, Runnable)}
     *             via {@link #scheduler()}.
     */
    @Deprecated
    public void runMain(Player player, Runnable task) {
        if (task == null) return;
        if (player == null) {
            runSync(task);
            return;
        }

        if (platformScheduler != null) platformScheduler.runEntity(player, task, null);
    }

    /** Run a task on an entity's owning region, or on the Bukkit main thread. */
    public void runEntity(Entity entity, Runnable task) {
        if (platformScheduler != null) platformScheduler.runEntity(entity, task, null);
    }

    /** Run a task on the region that owns a location, or on the Bukkit main thread. */
    public void runAt(Location location, Runnable task) {
        if (platformScheduler != null) platformScheduler.runAt(location, task);
    }

    /**
     * Run a task asynchronously.
     *
     * @deprecated Use {@link AegisScheduler#runAsync(Runnable)} via {@link #scheduler()}.
     */
    @Deprecated
    public void runGlobalAsync(Runnable task) {
        if (platformScheduler != null) platformScheduler.runAsync(task);
    }

    /**
     * Run a task asynchronously (compat wrapper).
     */
    public void runAsync(Runnable task) {
        runGlobalAsync(task);
    }

    /**
     * @deprecated Use {@link AegisScheduler#runGlobalRepeating(Runnable, long, long)}
     *             via {@link #scheduler()}.
     */
    @Deprecated
    public Object runGlobalRepeating(Runnable task, long initialDelayTicks, long periodTicks) {
        return platformScheduler == null ? null
                : platformScheduler.runGlobalRepeating(task, initialDelayTicks, periodTicks);
    }

    public Object runAsyncRepeating(Runnable task, long initialDelaySeconds, long periodSeconds) {
        return platformScheduler == null ? null
                : platformScheduler.runAsyncRepeating(task, initialDelaySeconds, periodSeconds);
    }

    public Object runEntityRepeating(Entity entity, Runnable task, long initialDelayTicks, long periodTicks) {
        return platformScheduler == null ? null
                : platformScheduler.runEntityRepeating(entity, task, null, initialDelayTicks, periodTicks);
    }

    public void runEntityLater(Entity entity, Runnable task, long delayTicks) {
        if (platformScheduler != null) platformScheduler.runEntityLater(entity, task, null, delayTicks);
    }

    /**
     * Delayed main-thread (Paper) or global-region (Folia) task.
     * Prefer entity/region schedulers when the work touches world or entities.
     */
    public void runSyncLater(Runnable task, long delayTicks) {
        if (platformScheduler != null) platformScheduler.runGlobalLater(task, delayTicks);
    }

    public void cancelScheduledTask(Object task) {
        cancelTaskReflectively(task);
    }

    /** Whether a config/service reload is currently in flight (#232). */
    public boolean isReloading() { return reloading.get(); }

    /**
     * Reload config + services. 1.2.5 behavior preserved, 1.2.6 additions included.
     */
    public void reloadAegisGuard(boolean refreshGuis) {
        reloadAegisGuard(refreshGuis, null, null);
    }

    /**
     * Serialized reload (#232): a second call while one is running replies
     * {@code reload_busy} to {@code feedbackTo} and returns. All file I/O
     * (config migration, YAML/language re-reads) runs off the caller's region
     * thread; hook re-binding, the recurring-task restart and GUI refreshes
     * run on the global region so Folia regions never observe a half-applied
     * reload. The {@link AGConfig} instance is rebuilt and published with a
     * single volatile swap — readers always see a whole old or a whole new
     * configuration, never a mix. Player feedback sounds hop to that player's
     * entity region (#275): {@code playSound} reads {@code player.getLocation()}
     * and is not legal on the global region thread. If async or global
     * scheduling throws or is rejected, the reload gate releases instead of
     * staying closed until restart.
     *
     * @param onApplied optional callback on the global thread after the reload
     *                  is applied (GUI reopens, follow-up reads of new config)
     */
    public void reloadAegisGuard(boolean refreshGuis,
                                 org.bukkit.command.CommandSender feedbackTo,
                                 Runnable onApplied) {
        if (!reloading.compareAndSet(false, true)) {
            if (feedbackTo != null) {
                Safe.run(() -> msg().send(feedbackTo, "reload_busy"),
                        "reloadAegisGuard.busy");
            }
            return;
        }
        final long start = System.currentTimeMillis();
        // Set only if the worker actually starts. A scheduler that both runs the
        // task and then reports rejection must not clear a newer reload's gate.
        final AtomicBoolean asyncEntered = new AtomicBoolean();
        final AegisScheduler.DispatchResult queued;
        try {
            queued = scheduler().runAsync(() -> {
                asyncEntered.set(true);
                final AtomicBoolean globalEntered = new AtomicBoolean();
                boolean handedOff = false;
                try {
                    Exception failure = null;
                    try {
                        // File I/O off the caller's tick/region thread.
                        if (configMigration != null) configMigration.migrate();
                        reloadConfig();
                        ensureLocalizationFiles();
                        configMgr = new AGConfig(this);
                        applyThreadChecks();
                        if (codex != null) codex.reload();
                        if (worldRules != null) worldRules.reload();
                        if (messages != null) messages.reload();
                        if (pricingCalculator != null) pricingCalculator.reload();
                        if (claimBlockExchange != null) claimBlockExchange.reload();
                        if (safeTravelService != null) safeTravelService.reload();
                        if (webAdminService != null) webAdminService.reload();
                        if (discordLinkManager != null) discordLinkManager.reload();
                        if (groupManager != null) {
                            // Flush-then-load on a worker thread: reload drops nothing
                            // and does no file I/O on a tick/region thread.
                            groupManager.reloadPreservingChanges();
                        }
                        try {
                            if (this.notificationManager == null) {
                                this.notificationManager = new NotificationManager(this);
                            } else {
                                this.notificationManager.reload();
                            }
                        } catch (Exception t) {
                            this.notificationManager = null;
                        }
                    } catch (Exception t) {
                        failure = t;
                    }
                    final Exception reloadFailure = failure;
                    AegisScheduler.DispatchResult applied = scheduler().runGlobal(() -> {
                        try {
                            com.aegisguard.hooks.BedrockClients.bind(this);
                            refreshCoreProtectHook();
                            // Task handles belong to the global region — restart here.
                            restartRecurringTasks();
                            if (refreshGuis) closeAllAegisGUIs();
                            refreshAllHearthVoice();
                            if (reloadFailure == null) {
                                // Success-only follow-ups (admin notify, transition report,
                                // GUI reopens) must not fire when the reload failed.
                                if (onApplied != null) {
                                    Safe.run(onApplied, "reloadAegisGuard.onApplied");
                                }
                                console().info("log_reloaded", "AegisGuard reloaded successfully.");
                                if (feedbackTo != null) {
                                    Safe.run(() -> msg().send(feedbackTo, "reload_done",
                                            com.aegisguard.util.Vars.of("MS",
                                                    String.valueOf(System.currentTimeMillis() - start))),
                                            "reloadAegisGuard.done");
                                }
                                if (feedbackTo instanceof org.bukkit.entity.Player fp) {
                                    // #275: getLocation/playSound belong to the player's region.
                                    // scheduler().runEntity is the non-deprecated form of runMain.
                                    scheduler().runEntity(fp, () -> Safe.run(() -> effects().playConfirm(fp),
                                            "reloadAegisGuard.playConfirm"), null);
                                }
                            } else {
                                String err = reloadFailure.getMessage() == null
                                        ? String.valueOf(reloadFailure) : reloadFailure.getMessage();
                                console().warning("log_reload_failed", "Reload failed: {ERROR}", "ERROR", err);
                                if (feedbackTo != null) {
                                    Safe.run(() -> msg().send(feedbackTo, "reload_failed",
                                            com.aegisguard.util.Vars.of("ERROR", err)),
                                            "reloadAegisGuard.failed");
                                }
                                if (feedbackTo instanceof org.bukkit.entity.Player fp) {
                                    scheduler().runEntity(fp, () -> Safe.run(() -> effects().playError(fp),
                                            "reloadAegisGuard.playError"), null);
                                }
                            }
                        } finally {
                            globalEntered.set(true);
                            reloading.set(false);
                        }
                    });
                    handedOff = applied != null && applied.accepted();
                } catch (RuntimeException | LinkageError error) {
                    Safe.note("reloadAegisGuard.runGlobal", error);
                } finally {
                    if (!handedOff && !globalEntered.get()) {
                        reloading.set(false);
                    }
                }
            });
        } catch (RuntimeException | LinkageError error) {
            if (!asyncEntered.get()) {
                reloading.set(false);
            }
            Safe.note("reloadAegisGuard.runAsync", error);
            return;
        }
        if ((queued == null || !queued.accepted()) && !asyncEntered.get()) {
            reloading.set(false);
        }
    }

    // ---------------------------------------------------------------------
    // Task starters (stable + cancelable)
    // ---------------------------------------------------------------------

    private void startAutoSaver() {
        long intervalSeconds = getConfig().getLong("storage.autosave_seconds", 300L);
        long safeIntervalSeconds = Math.max(1L, intervalSeconds);

        autoSaveTask = runAsyncRepeating(() -> {
            try {
                if (plotStore != null) plotStore.save();
                if (claimBlockManager != null) claimBlockManager.save();
                if (claimBlockExchange != null) claimBlockExchange.save();
                if (snapshotManager != null) snapshotManager.save();
                if (expansionManager != null) expansionManager.save();
                if (auditService != null && auditService.isDirty()) auditService.save();
                if (restoreRequestService != null && restoreRequestService.isDirty()) restoreRequestService.save();
                if (groupManager != null && groupManager.isDirty()) groupManager.save();
                if (routeService != null && routeService.isDirty()) routeService.save();
                if (beaconService != null && beaconService.isDirty()) beaconService.save();
                if (caravanService != null && caravanService.isDirty()) caravanService.save();
                if (gatheringService != null && gatheringService.isDirty()) gatheringService.save();
                if (arenaService != null && arenaService.isDirty()) arenaService.save();
                if (allianceManager != null && allianceManager.isDirty()) allianceManager.save();
                if (notificationManager != null && notificationManager.isDirty()) notificationManager.saveData();
                if (territoryLifeService != null && territoryLifeService.isDirty()) territoryLifeService.save();
                // save() no-ops when clean, and prunes expired visits when it flushes (#247).
                if (horizonService != null) horizonService.save();
            } catch (Exception t) {
                console().warning("log_autosave_error", "Auto-save error: {ERROR}", "ERROR", t.getMessage() == null ? "" : t.getMessage());
            }
        }, safeIntervalSeconds, safeIntervalSeconds);
    }

    private void startUpkeepTask() {
        if (!modules().on(com.aegisguard.config.Modules.Id.UPKEEP)) return;
        if (!getConfig().getBoolean("upkeep.enabled", true)
                && !getConfig().getBoolean("economy.upkeep.enabled", false)) {
            return;
        }

        long intervalHours = Math.max(1L, getConfig().getLong("upkeep.check_interval_hours",
                getConfig().getLong("economy.upkeep.interval_hours", 24L)));
        long intervalSeconds = intervalHours * 3600L;
        long intervalTicks = Math.max(20L, intervalSeconds * 20L);
        // The due-check is cheap (an in-memory scan), so run it at least hourly —
        // a restart can then delay collection by at most one check, never skip
        // or bunch a whole interval. Each plot is charged on its own due date.
        long checkTicks = Math.min(intervalTicks, 20L * 3600L);

        com.aegisguard.tasks.UpkeepCollector upkeepCollector =
                new com.aegisguard.tasks.UpkeepCollector(plotStore,
                        com.aegisguard.tasks.PluginTaskPorts.upkeepSettings(this, intervalSeconds * 1000L),
                        com.aegisguard.tasks.PluginTaskPorts.upkeepPorts(this));
        upkeepTask = runGlobalRepeating(() -> {
            try {
                upkeepCollector.runOnce(System.currentTimeMillis());
            } catch (Exception t) {
                console().warning("log_upkeep_error", "Upkeep task error: {ERROR}", "ERROR", t.getMessage() == null ? "" : t.getMessage());
            }
        }, checkTicks, checkTicks);
    }

    private void startWildernessRevertTask() {
        boolean enabled = modules().on(com.aegisguard.config.Modules.Id.WILDERNESS_REVERT);
        if (!enabled) return;

        if (!(plotStore instanceof SQLDataStore)) {
            console().warning("log_wilderness_sql_required", "Wilderness Revert is enabled, but the active storage backend is not SQL. Skipping wilderness revert startup.");
            return;
        }

        long intervalSeconds = getConfiguredWildernessRevertIntervalSeconds();
        long intervalTicks = Math.max(20L, intervalSeconds * 20L);

        WildernessRevertTask logic = new WildernessRevertTask(this, plotStore);

        wildernessRevertTask = runGlobalRepeating(() -> {
            try {
                logic.run();
            } catch (Exception t) {
                console().warning("log_wilderness_error", "Wilderness revert task error: {ERROR}", "ERROR", t.getMessage() == null ? "" : t.getMessage());
            }
        }, intervalTicks, intervalTicks);
    }

    private void startMobBarrierTask() {
        if (modules() == null || !modules().on(com.aegisguard.config.Modules.Id.MOB_BARRIER)) return;

        long intervalSeconds = getConfiguredMobBarrierIntervalSeconds();
        long intervalTicks = Math.max(20L, intervalSeconds * 20L);

        MobBarrierTask logic = new MobBarrierTask(this);

        mobBarrierTask = runGlobalRepeating(() -> {
            try {
                logic.run();
            } catch (Exception t) {
                console().warning("log_mob_barrier_error", "Mob barrier task error: {ERROR}", "ERROR", t.getMessage() == null ? "" : t.getMessage());
            }
        }, intervalTicks, intervalTicks);
    }

    private void startClaimBlockTask() {
        boolean enabled = getConfig().getBoolean("claim_blocks.enabled", true);
        if (!enabled) return;

        // Prefer the modern playtime interval path and keep the legacy seconds path as fallback.
        long intervalMinutes = getConfig().getLong("claim_blocks.earn.playtime.interval_minutes", -1L);
        long intervalSeconds = getConfig().getLong("claim_blocks.task.interval_seconds", 60L);
        long intervalTicks = intervalMinutes > 0
                ? Math.max(20L, intervalMinutes * 60L * 20L)
                : Math.max(20L, intervalSeconds * 20L);

        if (claimBlockTaskLogic == null) {
            claimBlockTaskLogic = new ClaimBlockTask(this);
        }

        claimBlockTask = runGlobalRepeating(() -> {
            try {
                claimBlockTaskLogic.run();
            } catch (Exception t) {
                console().warning("log_claimblock_task_error", "ClaimBlock task error: {ERROR}", "ERROR", t.getMessage() == null ? "" : t.getMessage());
            }
        }, intervalTicks, intervalTicks);
    }

    private void restartRecurringTasks() {
        cancelRecurringTasks();
        cancelTaskReflectively(restoreRequestSweepTask);

        autoSaveTask = null;
        upkeepTask = null;
        wildernessRevertTask = null;
        mobBarrierTask = null;
        claimBlockTask = null;
        rentalExpiryTask = null;
        auctionSweepTask = null;
        guestPassExpiryTask = null;
        lockdownSweepTask = null;
        scheduledSnapshotTask = null;
        automaticPlayerBackupTask = null;
        arenaTickTask = null;
        caravanTickTask = null;
        gatheringTickTask = null;
        restoreRequestSweepTask = null;
        bannedSweepTask = null;

        startAutoSaver();
        startUpkeepTask();
        startWildernessRevertTask();
        startMobBarrierTask();
        startClaimBlockTask();
        startRentalExpiryTask();
        startAuctionSweepTask();
        startGuestPassExpiryTask();
        startLockdownSweepTask();
        startScheduledSnapshotTask();
        startAutomaticPlayerBackupTask();
        startArenaTickTask();
        startCaravanTickTask();
        startGatheringTickTask();
        startRestoreRequestSweep();
        startBannedPlotSweep();
    }

    private void applyThreadChecks() {
        com.aegisguard.util.Threads.setEnabled(cfg() != null && cfg().threadChecks());
    }

    /**
     * One pass at enable/reload, then again every
     * {@code admin.banned_sweep_interval_minutes} when that value is positive.
     * No-op unless {@code admin.auto_remove_banned} is on.
     */
    private void startBannedPlotSweep() {
        if (bannedPlayerListener == null || cfg() == null || !cfg().autoRemoveBannedPlots()) return;
        bannedPlayerListener.sweepKnownBans();
        int minutes = cfg().bannedSweepIntervalMinutes();
        if (minutes <= 0) return;
        long ticks = Math.max(20L, minutes * 60L * 20L);
        bannedSweepTask = scheduler().runGlobalRepeating(
                bannedPlayerListener::sweepKnownBans, ticks, ticks);
    }

    /** Expires staff-mode restore requests. Global region only — never Bukkit.getScheduler(). */
    private void startRestoreRequestSweep() {
        long minutes = Math.max(1L, getConfig().getLong("self_backup.staff_requests.sweep_minutes", 5L));
        long ticks = minutes * 60L * 20L;
        restoreRequestSweepTask = runGlobalRepeating(() -> {
            if (restoreRequestService != null) restoreRequestService.sweep();
        }, ticks, ticks);
    }

    private void startRentalExpiryTask() {
        if (!getConfig().getBoolean("full_plot_renting.enabled", true)) return;

        com.aegisguard.tasks.RentalExpiryTask rentalExpiry =
                new com.aegisguard.tasks.RentalExpiryTask(plotStore,
                        com.aegisguard.tasks.PluginTaskPorts.rentalSettings(this),
                        com.aegisguard.tasks.PluginTaskPorts.rentalPorts(this));
        rentalExpiryTask = runGlobalRepeating(
                () -> rentalExpiry.runOnce(System.currentTimeMillis()), 20L, 1_200L);
    }

    private void startAuctionSweepTask() {
        // One-shot post-load recovery: bids stranded on plots that are no
        // longer active auctions (pre-#222 files saved the bid without the
        // listing) are refunded, cleared, and saved.
        scheduler().runGlobalLater(() -> {
            try {
                plotAuctionService.recoverStrandedEscrow();
            } catch (Exception t) {
                log.warn("log_auction_escrow_recover_failed", "Stranded-escrow recovery failed: {ERROR}", t);
            }
        }, 60L);

        auctionSweepTask = runGlobalRepeating(() -> {
            if (plotAuctionService == null || !plotAuctionService.isEnabled()) return;
            try {
                plotAuctionService.settleExpired();
            } catch (Exception t) {
                log.warn("log_auction_sweep_failed", "Settlement sweep failed: {ERROR}", t);
            }
        }, 100L, 1_200L);
    }

    private void startGuestPassExpiryTask() {
        if (guestPassService == null || !guestPassService.isEnabled()) return;

        guestPassExpiryTask = runGlobalRepeating(() -> {
            try {
                guestPassService.runExpirySweep();
            } catch (Exception t) {
                console().warning("log_guest_pass_sweep_error", "Guest Pass expiry sweep error: {ERROR}", "ERROR", t.getMessage() == null ? "" : t.getMessage());
            }
        }, 20L, 1_200L);
    }

    private void startLockdownSweepTask() {
        if (lockdownService == null || !lockdownService.isEnabled()) return;

        lockdownSweepTask = runGlobalRepeating(() -> {
            try {
                lockdownService.sweepExpired();
            } catch (Exception t) {
                console().warning("log_lockdown_sweep_error", "Lockdown expiry sweep error: {ERROR}", "ERROR", t.getMessage() == null ? "" : t.getMessage());
            }
        }, 20L, 1_200L);
    }

    public void restartScheduledSnapshotTask() {
        cancelTaskReflectively(scheduledSnapshotTask);
        scheduledSnapshotTask = null;
        startScheduledSnapshotTask();
    }

    private void startScheduledSnapshotTask() {
        if (snapshotManager == null || !snapshotManager.isScheduledEnabled()) return;
        if (snapshotManager.usesUnifiedAutomaticServerZoneBackups()) {
            log.info("log_snap_legacy_schedule", "Legacy server-zone schedule is configured but suppressed; server zones are using the bounded automatic backup coordinator.");
            return;
        }
        int minutes = snapshotManager.getScheduledIntervalMinutes();
        long periodTicks = Math.max(20L * 60L, minutes * 60L * 20L);
        scheduledSnapshotTask = runGlobalRepeating(() -> {
            try {
                snapshotManager.runScheduledPass();
            } catch (Exception t) {
                console().warning("log_snapshot_schedule_error", "Scheduled snapshot error: {ERROR}",
                        "ERROR", t.getMessage() == null ? "" : t.getMessage());
            }
        }, periodTicks, periodTicks);
    }

    private void startAutomaticPlayerBackupTask() {
        if (snapshotManager == null || snapshotManager.automaticPlayerBackups() == null
                || !snapshotManager.automaticPlayerBackups().isEnabled()) return;
        int minutes = snapshotManager.automaticPlayerBackups().intervalMinutes();
        long periodTicks = Math.max(20L * 60L, minutes * 60L * 20L);
        automaticPlayerBackupTask = runGlobalRepeating(() -> {
            try {
                snapshotManager.automaticPlayerBackups().runBatch().whenComplete((result, error) -> {
                    if (error != null) {
                        console().warning("log_automatic_backup_error",
                                "Automatic plot backup error: {ERROR}",
                                "ERROR", error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
                    } else if (result != null && result.failed() > 0) {
                        console().warning("log_automatic_backup_partial",
                                "Automatic plot backup batch completed with {COUNT} failure(s).",
                                "COUNT", String.valueOf(result.failed()));
                    }
                });
            } catch (Exception error) {
                console().warning("log_automatic_backup_error",
                        "Automatic plot backup error: {ERROR}",
                        "ERROR", error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
            }
        }, periodTicks, periodTicks);
    }

    private void startArenaTickTask() {
        if (arenaService == null) return;
        // Always schedule; tickRuns no-ops when arena.enabled is false.
        arenaTickTask = arenaService.scheduler().runGlobalRepeating(() -> {
            try {
                arenaService.tickRuns();
            } catch (Exception t) {
                console().warning("log_arena_tick_error", "Arena tick error: {ERROR}",
                        "ERROR", t.getMessage() == null ? "" : t.getMessage());
            }
        }, 20L, 20L);
    }

    private void startCaravanTickTask() {
        if (caravanService == null) return;
        long period = Math.max(20L, getConfig().getLong("caravans.tick_interval_ticks", 20L));
        caravanTickTask = runGlobalRepeating(() -> {
            try {
                if (caravanService != null) caravanService.tick();
            } catch (Exception t) {
                log.warn("log_caravan_tick_failed", "Caravan tick error: {ERROR}", t);
            }
        }, period, period);
    }

    private void startGatheringTickTask() {
        if (gatheringService == null) return;
        long period = Math.max(20L, getConfig().getLong("gatherings.tick_interval_ticks", 100L));
        gatheringTickTask = runGlobalRepeating(() -> {
            try {
                if (gatheringService != null) gatheringService.tick();
            } catch (Exception t) {
                log.warn("log_gathering_tick_failed", "Gathering tick error: {ERROR}", t);
            }
        }, period, period);
    }

    /** One shared list for onDisable and restartRecurringTasks — adding a
     *  recurring task means adding it here once, not in two places. */
    private void cancelRecurringTasks() {
        Object[] tasks = {
                autoSaveTask, upkeepTask, wildernessRevertTask, mobBarrierTask, claimBlockTask,
                rentalExpiryTask, guestPassExpiryTask, lockdownSweepTask, scheduledSnapshotTask,
                automaticPlayerBackupTask, arenaTickTask, caravanTickTask, gatheringTickTask,
                auctionSweepTask, bannedSweepTask};
        for (Object task : tasks) cancelTaskReflectively(task);
    }

    private void cancelTaskReflectively(Object task) {
        if (platformScheduler != null) {
            platformScheduler.cancel(task);
            return;
        }
        if (task instanceof BukkitTask bt) bt.cancel();
    }

    private void closeAllAegisGUIs() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            // Folia: inventory/entity ops must run on that player's region thread.
            runMain(p, () -> {
                try {
                    Inventory top = p.getOpenInventory().getTopInventory();
                    if (top == null) return;

                    InventoryHolder holder = top.getHolder();
                    if (holder == null) return;

                    String hn = holder.getClass().getName();
                    if (hn.startsWith("com.aegisguard.gui")
                            || hn.startsWith("com.aegisguard.caravans")
                            || hn.startsWith("com.aegisguard.gatherings")
                            || hn.startsWith("com.aegisguard.beacon")
                            || hn.startsWith("com.aegisguard.succession")) {
                        p.closeInventory();
                    }
                } catch (RuntimeException e) {
                    Safe.note("AegisGuard.closeOpenGuis", e);
                }
            });
        }
    }

    private void ensureLocalizationFiles() {
        if (!getConfig().getBoolean("localization.extract_defaults", true)) {
            return;
        }

        String primaryFolder = getConfig().getString("localization.folder", "lang");
        String fallbackFolder = getConfig().getString("localization.fallback_folder", "codex");

        List<String> bundles = getConfig().getStringList("localization.bundles");
        if (bundles == null || bundles.isEmpty()) {
            bundles = Arrays.asList("guis.yml", "system.yml", "upgrades.yml", "expansions.yml");
        }

        List<String> languages = getConfig().getStringList("localization.available_languages");
        if (languages == null || languages.isEmpty()) {
            languages = Arrays.asList(
                    "old_english", "modern_english", "spanish_mx", "spanish_ar",
                    "portuguese_br", "french_fr", "italian_it", "german_de", "polish_pl");
        }

        List<String> fallbackRootFiles = getConfig().getStringList("localization.fallback_root_files");
        if (fallbackRootFiles == null || fallbackRootFiles.isEmpty()) {
            fallbackRootFiles = Arrays.asList(
                    "codex.yml",
                    "core.yml",
                    "overrides.yml",
                    "old_english.yml",
                    "modern_english.yml",
                    "spanish_mx.yml",
                    "spanish_ar.yml",
                    "portuguese_br.yml",
                    "french_fr.yml",
                    "italian_it.yml",
                    "german_de.yml",
                    "polish_pl.yml"
            );
        }

        for (String style : languages) {
            if (style == null || style.isBlank()) continue;
            for (String bundle : bundles) {
                if (bundle == null || bundle.isBlank()) continue;
                synchronizeLanguageResource(primaryFolder + "/" + style.trim() + "/" + bundle.trim());
            }
        }

        for (String rootFile : fallbackRootFiles) {
            if (rootFile == null || rootFile.isBlank()) continue;
            String path = fallbackFolder + "/" + rootFile.trim();
            if (rootFile.trim().equalsIgnoreCase("overrides.yml")) {
                languageSynchronizer.ensure(path);
            } else {
                synchronizeLanguageResource(path);
            }
        }
    }

    private void synchronizeLanguageResource(String path) {
        if (languageSynchronizer == null) {
            languageSynchronizer = new LanguageResourceSynchronizer(this);
        }
        int additions = languageSynchronizer.synchronize(path);
        if (additions > 0) {
            console().info("log_lang_keys_added",
                    "Added {COUNT} missing language key(s) to {PATH}; the previous file was backed up.",
                    "COUNT", String.valueOf(additions), "PATH", path);
        }
    }

    private void loadPersistentState(String description, Runnable loader) {
        try {
            loader.run();
        } catch (Exception error) {
            log.severe("log_boot_loader_failed", "Failed to load {DESCRIPTION}. The related subsystem may be incomplete; review its storage file and permissions before allowing related writes: {ERROR}", error, "DESCRIPTION", description);
        }
    }

    private String resolveConfiguredStorageBackend() {
        String backend = getConfig().getString("storage.backend");
        if (backend == null || backend.isBlank()) {
            backend = getConfig().getString("storage.type", "yml");
        }
        return backend == null ? "yml" : backend.trim().toLowerCase(Locale.ROOT);
    }

    private boolean isSqlStorageBackend(String backend) {
        if (backend == null || backend.isBlank()) return false;
        return backend.equals("sql")
                || backend.equals("sqlite")
                || backend.equals("mysql")
                || backend.equals("mariadb");
    }

    private long getConfiguredWildernessRevertIntervalSeconds() {
        if (getConfig().isSet("wilderness_revert.interval_seconds")) {
            return Math.max(1L, getConfig().getLong("wilderness_revert.interval_seconds", 300L));
        }
        long legacyMinutes = getConfig().getLong("wilderness_revert.check_interval_minutes", 5L);
        return Math.max(1L, legacyMinutes * 60L);
    }

    private long getConfiguredMobBarrierIntervalSeconds() {
        if (getConfig().isSet("mob_barrier.interval_seconds")) {
            return Math.max(1L, getConfig().getLong("mob_barrier.interval_seconds", 5L));
        }
        long legacyTicks = getConfig().getLong("mob_barrier.check_interval_ticks", 100L);
        long convertedSeconds = Math.max(1L, legacyTicks / 20L);
        return convertedSeconds;
    }

}
