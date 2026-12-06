package com.aegisguard.gui;

import com.aegisguard.util.Log;
import com.aegisguard.util.Vars;
import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.util.TeleportUtil;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import com.aegisguard.util.Safe;

/**
 * AdminGUI (1.2.6 QoL pass)
 *
 * Goals:
 * - Keep 1.2.5 structure + layout intact, but make interactions more robust & less confusing.
 * - Keep navigation consistent with a clear return path and an explicit close button.
 * - Fix/avoid "back breaks after paging" class of issues by tagging ALL actionable items with PDC (aegis_action)
 *   and routing clicks by action instead of slot number when possible.
 * - Provide direct access to localized per-world claim and protection controls.
 * - Folia-safe click handling: only respond to top-inventory clicks, cancel all interactions, async file IO.
 *
 * Notes:
 * - This file now tags every clickable button: toggles, tools, nav, and disabled states.
 * - If your GUIListener already reads aegis_action for reload detection, it can now use the same key universally.
 */
public class AdminGUI {

    private final AegisGuard plugin;
    private final Log log;

    private static final int SIZE = 54;

    // Policy row (10-16) — harmless ops left, power/risk toggles right.
    private static final int SLOT_TOGGLE_BROADCAST   = 10;
    private static final int SLOT_TOGGLE_PROXY_SYNC  = 11;
    private static final int SLOT_TOGGLE_LOW_OVERHEAD= 12;
    private static final int SLOT_TOGGLE_BYPASS_LIMIT = 13;
    private static final int SLOT_TOGGLE_UNLIMITED   = 14;
    private static final int SLOT_TOGGLE_AUTO_REMOVE = 15;
    private static final int SLOT_TOGGLE_EXPANSION_MODE = 16;

    private static final int SLOT_TOOL_PLOT_LIST     = 19;
    private static final int SLOT_TOOL_CONVERT        = 20;
    private static final int SLOT_TOOL_SET_SPAWN      = 21;
    private static final int SLOT_TOOL_WORLD_CONTROLS = 22;
    private static final int SLOT_TOOL_REQUESTS      = 23;
    private static final int SLOT_TOOL_INSTANT_APPROVALS = 24;

    private static final int SLOT_TOOL_RESTORE_QUEUE = 27;
    private static final int SLOT_TOOL_SNAPSHOTS     = 28;
    private static final int SLOT_TOOL_SNAPSHOT_SCHEDULE = 29;
    private static final int SLOT_TOOL_DIAGNOSTICS   = 30;
    private static final int SLOT_TOOL_MIGRATION      = 31;
    private static final int SLOT_TOOL_AUDIT_LEDGER   = 32;

    private static final int SLOT_TOOL_ROUTES         = 37;
    private static final int SLOT_TOOL_ARENA          = 38;
    private static final int SLOT_TOOL_SEASON         = 39;
    private static final int SLOT_TOOL_REFRESH_LANG  = 40;
    private static final int SLOT_TOOL_RELOAD_ALL    = 41;

    private static final int SLOT_NAV_SETTINGS = 47;
    private static final int SLOT_NAV_BACK = 48;
    private static final int SLOT_NAV_EXIT = 49;

    public AdminGUI(AegisGuard plugin) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "AdminGUI");
    }

    /** Hub + one sub-menu per section; the holder carries the page so handlers reopen where they started. */
    public enum Category { HUB, POLICY, TERRITORY, RECOVERY, CONTENT }

    public static class AdminHolder implements InventoryHolder {
        private final Category category;
        public AdminHolder() { this(Category.HUB); }
        public AdminHolder(Category category) { this.category = category == null ? Category.HUB : category; }
        public Category category() { return category; }
        @Override public Inventory getInventory() { return null; }
    }

    private static Material categoryIcon(Category category) {
        return switch (category) {
            case POLICY -> Material.SHIELD;
            case TERRITORY -> Material.LODESTONE;
            case RECOVERY -> Material.TOTEM_OF_UNDYING;
            case CONTENT -> Material.ENDER_CHEST;
            default -> Material.ENCHANTED_GOLDEN_APPLE;
        };
    }

    public void open(Player player) {
        open(player, Category.HUB);
    }

    public void open(Player player, Category category) {
        if (!plugin.isAdmin(player)) {
            sendKey(player, "no_perm", "&cError: You do not have permission for this.");
            plugin.effects().playError(player);
            return;
        }
        if (category == Category.HUB) {
            openHub(player);
        } else {
            openCategory(player, category);
        }
    }

    /** Category cards: each colored band is one large click target into its sub-menu. */
    private void openHub(Player player) {
        String title = plugin.gui().title(player, "admin_menu_title", "&c&l⚔ High Guardian Tools ⚔");
        Inventory inv = Bukkit.createInventory(new AdminHolder(Category.HUB), SIZE, title);

        ItemStack filler = GUIManager.getFiller();
        int[] borderSlots = {
                0, 1, 2, 3, 5, 6, 7, 8,
                45, 46, 47, 50, 51, 52, 53
        };
        for (int slot : borderSlots) inv.setItem(slot, filler);

        inv.setItem(4, GUIManager.createItem(
                Material.ENCHANTED_GOLDEN_APPLE,
                plugin.gui().tr(player, "staff_command_center_name", "&c&lGuardian Command Center"),
                plugin.gui().trList(player, "staff_command_center_lore", List.of(
                        "&7Staff hub for server policy, territory ops,",
                        "&7recovery, migration, and diagnostics.",
                        " ",
                        "&7Hover any control for what it does,",
                        "&7when to use it, and caution notes.",
                        " ",
                        "&8Every control below is permission-checked."
                ))
        ));

        addSectionFrame(player, inv, Material.YELLOW_STAINED_GLASS_PANE,
                "staff_policy_section_name", "&eOperational Policy",
                "staff_policy_section_lore",
                List.of(
                        "&7Server-wide operating policy toggles.",
                        "&7Maintenance, proxy sync, limits, cleanup.",
                        " ",
                        "&eClick to open the policy panel."
                ),
                "open_cat_policy",
                9, 10, 11, 12, 13, 14, 15, 16, 17);
        addSectionFrame(player, inv, Material.LIME_STAINED_GLASS_PANE,
                "staff_territory_section_name", "&aTerritory & Claims",
                "staff_territory_section_lore",
                List.of(
                        "&7Browse claims, convert plots, set spawn,",
                        "&7world rules, and expansion requests.",
                        " ",
                        "&eClick to open the territory panel."
                ),
                "open_cat_territory",
                18, 19, 20, 21, 22, 23, 24, 25, 26);
        addSectionFrame(player, inv, Material.MAGENTA_STAINED_GLASS_PANE,
                "staff_recovery_section_name", "&dRecovery",
                recoverySectionLoreKey(),
                recoverySectionLoreDefault(),
                "open_cat_recovery",
                27, 28, 29, 30, 31, 32, 33, 34, 35);
        addSectionFrame(player, inv, Material.CYAN_STAINED_GLASS_PANE,
                "staff_toolbelt_section_name", "&bContent & Maintenance",
                "staff_modules_section_lore",
                List.of(
                        "&7Routes, Arena, Season, and server upkeep.",
                        " ",
                        "&eClick to open the content panel."
                ),
                "open_cat_content",
                36, 37, 38, 39, 40, 41, 42, 43, 44);

        inv.setItem(13, categoryCard(player, Category.POLICY));
        inv.setItem(22, categoryCard(player, Category.TERRITORY));
        inv.setItem(31, categoryCard(player, Category.RECOVERY));
        inv.setItem(40, categoryCard(player, Category.CONTENT));

        addNavBar(player, inv, "back_main");
        player.openInventory(inv);
        plugin.effects().playMenuOpen(player);
    }

    /** One sub-menu per category; tools keep their hub slot positions. */
    private void openCategory(Player player, Category category) {
        Inventory inv = Bukkit.createInventory(new AdminHolder(category), SIZE,
                plugin.gui().title(player, sectionNameKey(category), sectionNameFallback(category)));

        Material band = switch (category) {
            case POLICY -> Material.YELLOW_STAINED_GLASS_PANE;
            case TERRITORY -> Material.LIME_STAINED_GLASS_PANE;
            case RECOVERY -> Material.MAGENTA_STAINED_GLASS_PANE;
            default -> Material.CYAN_STAINED_GLASS_PANE;
        };
        for (int slot : new int[] { 0, 1, 2, 3, 5, 6, 7, 8 }) {
            ItemStack marker = GUIManager.createItem(band,
                    plugin.gui().tr(player, sectionNameKey(category), sectionNameFallback(category)),
                    plugin.gui().trList(player, "section_marker_lore", List.of("&7This section.")));
            tagAction(marker, "section_marker");
            inv.setItem(slot, marker);
        }
        // The header card describes the open panel — inert, not a re-entry.
        ItemStack header = GUIManager.createItem(categoryIcon(category),
                plugin.gui().tr(player, sectionNameKey(category), sectionNameFallback(category)),
                plugin.gui().trList(player, categoryCardLoreKey(category), categoryCardLoreDefault(category)));
        tagAction(header, "section_marker");
        inv.setItem(4, header);

        switch (category) {
            case POLICY -> populatePolicy(player, inv);
            case TERRITORY -> {
                addExpansionQueueItems(player, inv);
                addPlotListItem(player, inv);
                addWorldControlsItem(player, inv);
                addTerritoryOpsItems(player, inv);
            }
            case RECOVERY -> {
                addDiagnosticsItem(player, inv);
                addSnapshotItems(player, inv);
                addMigrationItem(player, inv);
                addAuditItem(player, inv);
                addRestoreQueueItem(player, inv);
            }
            default -> {
                addContentUpkeepItems(player, inv);
                addContentGameItems(player, inv);
            }
        }

        addNavBar(player, inv, "back_staff");
        ItemStack filler = GUIManager.getFiller();
        for (int slot : new int[] { 45, 46, 50, 51, 52, 53 }) inv.setItem(slot, filler);
        player.openInventory(inv);
        plugin.effects().playMenuOpen(player);
    }

    private String sectionNameKey(Category category) {
        return switch (category) {
            case POLICY -> "staff_policy_section_name";
            case TERRITORY -> "staff_territory_section_name";
            case RECOVERY -> "staff_recovery_section_name";
            case CONTENT -> "staff_toolbelt_section_name";
            default -> "admin_menu_title";
        };
    }

    private String sectionNameFallback(Category category) {
        return switch (category) {
            case POLICY -> "&eOperational Policy";
            case TERRITORY -> "&aTerritory & Claims";
            case RECOVERY -> "&dRecovery";
            case CONTENT -> "&bContent & Maintenance";
            default -> "&c&l⚔ High Guardian Tools ⚔";
        };
    }

    /** The clickable card centered in each hub band. */
    private ItemStack categoryCard(Player player, Category category) {
        List<String> lore = new java.util.ArrayList<>(
                plugin.gui().trList(player, categoryCardLoreKey(category), categoryCardLoreDefault(category)));
        lore.add(plugin.gui().tr(player, "admin_cat_open_hint", "&eClick to open this panel."));
        ItemStack card = GUIManager.createItem(categoryIcon(category),
                plugin.gui().tr(player, sectionNameKey(category), sectionNameFallback(category)), lore);
        tagAction(card, "open_cat_" + category.name().toLowerCase());
        return card;
    }

    private String categoryCardLoreKey(Category category) {
        return switch (category) {
            case POLICY -> "staff_policy_section_lore";
            case TERRITORY -> "staff_territory_section_lore";
            case RECOVERY -> recoverySectionLoreKey();
            case CONTENT -> "staff_modules_section_lore";
            default -> "staff_command_center_lore";
        };
    }

    private List<String> categoryCardLoreDefault(Category category) {
        return switch (category) {
            case POLICY -> List.of("&7Maintenance, proxy, limits, cleanup toggles.");
            case TERRITORY -> List.of("&7Claims, spawn, world rules, expansion queue.");
            case RECOVERY -> recoverySectionLoreDefault();
            case CONTENT -> List.of("&7Routes, Arena, Season, and server upkeep.");
            default -> List.of();
        };
    }

    private void addNavBar(Player player, Inventory inv, String backAction) {
        ItemStack close = GUIManager.createItem(
                Material.BARRIER,
                plugin.gui().tr(player, "button_exit", "&c✖ Close"),
                plugin.gui().trList(player, "exit_lore", List.of("&7Close this menu."))
        );
        tagAction(close, "close_menu");
        inv.setItem(SLOT_NAV_EXIT, close);

        ItemStack settings = GUIManager.createItem(
                Material.COMPARATOR,
                plugin.gui().tr(player, "button_player_settings", "&e⚙ Settings"),
                plugin.gui().trList(player, "player_settings_lore",
                        List.of("&7Adjust language, sounds,", "&7and notification settings."))
        );
        tagAction(settings, "open_settings");
        inv.setItem(SLOT_NAV_SETTINGS, settings);

        boolean staffBack = "back_staff".equals(backAction);
        ItemStack back = GUIManager.createItem(
                Material.ARROW,
                plugin.gui().tr(player,
                        staffBack ? "button_back_staff" : "button_back_menu",
                        staffBack ? "&fReturn to Staff Tools" : "&fReturn to Menu"),
                plugin.gui().trList(player,
                        staffBack ? "back_staff_lore" : "back_menu_lore",
                        staffBack
                                ? List.of("&7Return to the staff tool categories.")
                                : List.of("&7Return to the main dashboard."))
        );
        tagAction(back, backAction);
        inv.setItem(SLOT_NAV_BACK, back);
    }

    /** Fill a row with same-styled panes that all perform one action — the band is the button. */
    private void addSectionFrame(Player player, Inventory inv, Material material,
                               String titleKey, String titleFallback,
                               String loreKey, List<String> loreFallback,
                               String action, int... slots) {
        String title = plugin.gui().tr(player, titleKey, titleFallback);
        List<String> lore = plugin.gui().trList(player, loreKey, loreFallback);
        for (int slot : slots) {
            ItemStack marker = GUIManager.createItem(material, title, lore);
            tagAction(marker, action);
            inv.setItem(slot, marker);
        }
    }

    private void populatePolicy(Player player, Inventory inv) {

        // --- SETTINGS TOGGLES (harmless left, power/risk right) ---
        addToggle(player, inv, SLOT_TOGGLE_BROADCAST,
                "admin.broadcast_admin_actions",
                "button_admin_broadcast", "admin_broadcast_lore",
                Material.BEACON, false,
                List.of(
                        "&7What: announce major staff actions to the audience.",
                        "&7When: you want transparency for restores/migrations.",
                        " ",
                        "&eClick to toggle."
                ),
                "toggle_broadcast_admin_actions"
        );
        addToggle(player, inv, SLOT_TOGGLE_PROXY_SYNC,
                "sync.proxy.enabled",
                "button_admin_sync", "admin_sync_lore",
                Material.ENDER_EYE, false,
                List.of(
                        "&7What: sync supported data across proxy servers.",
                        "&7When: multi-server networks with shared claims.",
                        " ",
                        "&cRequires a correctly configured proxy sync setup.",
                        "&eClick to toggle."
                ),
                "toggle_proxy_sync"
        );
        addToggle(player, inv, SLOT_TOGGLE_LOW_OVERHEAD,
                "performance.low_overhead_mode",
                "button_admin_perf", "admin_perf_lore",
                Material.REDSTONE_BLOCK, false,
                List.of(
                        "&7What: favor lighter background work.",
                        "&7When: busy events or large player counts.",
                        " ",
                        "&8Some cosmetics/background polish may reduce.",
                        "&eClick to toggle."
                ),
                "toggle_low_overhead_mode"
        );
        addToggle(player, inv, SLOT_TOGGLE_BYPASS_LIMIT,
                "admin.bypass_claim_limit",
                "button_admin_bypass_limit", "admin_bypass_limit_lore",
                Material.NETHER_STAR, false,
                List.of(
                        "&7What: let staff ignore normal claim limits.",
                        "&7When: building staff zones or repairing oversized claims.",
                        " ",
                        "&eClick to toggle."
                ),
                "toggle_bypass_claim_limit"
        );
        addToggle(player, inv, SLOT_TOGGLE_UNLIMITED,
                "admin.unlimited_plots",
                "button_admin_unlimited", "admin_unlimited_lore",
                Material.EMERALD_BLOCK, true,
                List.of(
                        "&7What: remove normal plot-count limits for admins.",
                        "&7When: large staff builds or recovery work.",
                        " ",
                        "&eClick to toggle."
                ),
                "toggle_unlimited_plots"
        );
        addToggle(player, inv, SLOT_TOGGLE_AUTO_REMOVE,
                "admin.auto_remove_banned",
                "button_admin_auto_remove", "admin_auto_remove_lore",
                Material.TNT, false,
                List.of(
                        "&7What: auto-clean claims owned by banned players.",
                        "&7When: you want banned accounts cleared over time.",
                        " ",
                        "&cCaution: removes territory after the ban cleanup path.",
                        "&eClick to toggle."
                ),
                "toggle_auto_remove_banned"
        );
        if (mod(com.aegisguard.config.Modules.Id.EXPANSIONS)) {
            addExpansionModeToggle(player, inv);
        }
    }

    private void addExpansionQueueItems(Player player, Inventory inv) {
        if (mod(com.aegisguard.config.Modules.Id.EXPANSIONS)) {
        ItemStack requests = GUIManager.createItem(
                Material.AMETHYST_CLUSTER,
                plugin.gui().tr(player, "button_view_requests_admin", "&cReview Requests"),
                plugin.gui().trList(player, "view_requests_admin_lore", List.of(
                        "&7What: approve or deny expansion petitions.",
                        "&7When: the expansion queue has pending requests.",
                        " ",
                        "&eClick to open."
                ))
        );
        tagAction(requests, "open_requests");
        inv.setItem(SLOT_TOOL_REQUESTS, requests);

        ItemStack instantApprovals = GUIManager.createItem(
                Material.LIGHT_BLUE_STAINED_GLASS_PANE,
                plugin.gui().tr(player, "button_view_instant_approvals", "&bInstant Approvals"),
                plugin.gui().trList(player, "view_instant_approvals_lore", List.of(
                        "&7What: browse auto-approved expansion history.",
                        "&7When: auditing Instant Mode or unattended queue approvals.",
                        " ",
                        "&eClick to open."
                ))
        );
        tagAction(instantApprovals, "open_instant_approvals");
        inv.setItem(SLOT_TOOL_INSTANT_APPROVALS, instantApprovals);
        }
    }

    private void addPlotListItem(Player player, Inventory inv) {
        ItemStack plotList = GUIManager.createItem(
                Material.WRITABLE_BOOK,
                plugin.gui().tr(player, "admin_plot_list_title", "&bPlot List"),
                plugin.gui().trList(player, "admin_plot_list_lore", List.of(
                        "&7What: browse tracked plots and teleport.",
                        "&7When: investigating a claim or helping a player.",
                        " ",
                        "&eClick to open."
                ))
        );
        tagAction(plotList, "open_plot_list");
        inv.setItem(SLOT_TOOL_PLOT_LIST, plotList);
    }

    private void addDiagnosticsItem(Player player, Inventory inv) {
        ItemStack diagnostics = GUIManager.createItem(
                Material.COMPASS,
                plugin.gui().tr(player, "button_admin_diagnostics", "&bDiagnostics"),
                plugin.gui().trList(player, "admin_diagnostics_lore", List.of(
                        "&7What: Territory Doctor — scan, repair,",
                        "&7reports, settlements, delinquents, storage migrate.",
                        "&7When: claims, rentals, or hooks look inconsistent.",
                        " ",
                        "&eClick to open."
                ))
        );
        tagAction(diagnostics, "open_diagnostics");
        inv.setItem(SLOT_TOOL_DIAGNOSTICS, diagnostics);
    }

    private void addContentUpkeepItems(Player player, Inventory inv) {
        // Reload All Settings (tagged)
        ItemStack reloadAll = GUIManager.createItem(
                Material.REDSTONE,
                plugin.gui().tr(
                        player,
                        "button_reload_all_settings",
                        plugin.gui().tr(player, "button_admin_reload_all",
                                plugin.gui().tr(player, "button_admin_reload", "&eReload All Settings"))
                ),
                plugin.gui().trList(
                        player,
                        "reload_all_settings_lore",
                        List.of(
                                "&7What: reload config, data views, and menus.",
                                "&7When: after editing config.yml on disk.",
                                " ",
                                "&cDoes not replace a full server restart for every change.",
                                "&eClick to reload."
                        )
                )
        );
        tagAction(reloadAll, "reload_all");
        inv.setItem(SLOT_TOOL_RELOAD_ALL, reloadAll);

        // Refresh Language Packs (Codex only) (tagged)
        ItemStack refreshLang = GUIManager.createItem(
                Material.RECOVERY_COMPASS,
                plugin.gui().tr(
                        player,
                        "button_refresh_language_packs",
                        plugin.gui().tr(player, "button_admin_refresh_lang", "&aRefresh Language Packs")
                ),
                plugin.gui().trList(
                        player,
                        "refresh_language_packs_lore",
                        List.of(
                                "&7What: reload menu and message language packs.",
                                "&7When: after editing files under lang/.",
                                " ",
                                "&eClick to refresh."
                        )
                )
        );
        tagAction(refreshLang, "refresh_lang");
        inv.setItem(SLOT_TOOL_REFRESH_LANG, refreshLang);
    }

    private void addSnapshotItems(Player player, Inventory inv) {
        // Snapshots (enabled/disabled) (tagged either way)
        boolean snapshotsEnabled = plugin.getSnapshotManager() != null
                && mod(com.aegisguard.config.Modules.Id.SNAPSHOTS);

        if (snapshotsEnabled) {
            ItemStack snapshots = GUIManager.createItem(
                    Material.SPYGLASS,
                    plugin.gui().tr(player, "button_admin_snapshots", "&d📸 Claim Snapshots"),
                    plugin.gui().trList(player, snapshotsLoreKey(), snapshotsLoreDefault())
            );
            tagAction(snapshots, "open_snapshots");
            inv.setItem(SLOT_TOOL_SNAPSHOTS, snapshots);
            addSnapshotScheduleButton(player, inv);
        }
        addAutoBackupItems(player, inv);
    }

    /** In-menu controls for the automatic backup pipeline — the built-in engine needs no WorldEdit. */
    private void addAutoBackupItems(Player player, Inventory inv) {
        addToggle(player, inv, 33,
                "snapshots.automatic_player.enabled",
                "button_admin_auto_backups", "admin_auto_backups_lore",
                Material.ENDER_CHEST, false,
                List.of(
                        "&7What: gradual automatic plot backups — data by",
                        "&7default, with an optional built-in build pass.",
                        "&7When: protection without relying on staff.",
                        " ",
                        "&8Bounded batches, TPS-throttled, retention-capped.",
                        "&eClick to toggle."
                ),
                "toggle_auto_player_backups"
        );
        addToggle(player, inv, 34,
                "snapshots.automatic_player.build_backup.enabled",
                "button_admin_auto_backup_builds", "admin_auto_backup_builds_lore",
                Material.BRICKS, false,
                List.of(
                        "&7What: include world blocks in automatic backups —",
                        "&7the built-in engine needs no extra plugins.",
                        "&7When: you want full rollbacks, not just data.",
                        " ",
                        "&8Costs disk + CPU; retention stays bounded.",
                        "&eClick to toggle."
                ),
                "toggle_auto_backup_builds"
        );
        addToggle(player, inv, 35,
                "snapshots.build_backup.copy_entities",
                "button_admin_backup_entities", "admin_backup_entities_lore",
                Material.ARMOR_STAND, false,
                List.of(
                        "&7What: include entities in build copies —",
                        "&7item frames, armor stands, paintings.",
                        "&7When: decorated plots should restore fully.",
                        " ",
                        "&8Applies wherever a build copy is captured.",
                        "&eClick to toggle."
                ),
                "toggle_backup_entities"
        );
    }

    private void addWorldControlsItem(Player player, Inventory inv) {
        ItemStack worldControls = GUIManager.createItem(
                Material.LECTERN,
                plugin.gui().tr(player, "button_admin_world_controls", "&b🌍 World Controls"),
                plugin.gui().trList(player, "admin_world_controls_lore", List.of(
                        "&7What: per-world claim defaults and live game rules.",
                        "&7When: locking a world, tuning PvP/mobs, or spawn policy.",
                        " ",
                        "&cLive game-rule toggles apply immediately.",
                        "&eClick to open."
                ))
        );
        tagAction(worldControls, "open_world_controls");
        inv.setItem(SLOT_TOOL_WORLD_CONTROLS, worldControls);
    }

    private void addMigrationItem(Player player, Inventory inv) {
        ItemStack migration = GUIManager.createItem(
                Material.BLAZE_ROD,
                plugin.gui().tr(player, "button_admin_migration", "&6Migration Wizard"),
                plugin.gui().trList(player, "admin_migration_lore", List.of(
                        "&7What: dry-run then import GriefPrevention,",
                        "&7GriefDefender, Lands, or PlotSquared claims into AegisGuard.",
                        "&7When: switching protection plugins.",
                        " ",
                        "&cLive import writes claims — preview first.",
                        "&eClick to open."
                ))
        );
        tagAction(migration, "open_migration");
        inv.setItem(SLOT_TOOL_MIGRATION, migration);
    }

    private void addContentGameItems(Player player, Inventory inv) {
        if (mod(com.aegisguard.config.Modules.Id.ROUTES)
                && (player.hasPermission("aegis.admin.routes") || plugin.isAdmin(player))) {
            ItemStack routes = GUIManager.createItem(
                    Material.FILLED_MAP,
                    plugin.gui().tr(player, "button_admin_routes", "&aRoute Editor"),
                    plugin.gui().trList(player, "admin_routes_lore", List.of(
                            "&7What: create named exploration routes",
                            "&7with ordered checkpoints players can browse.",
                            "&7When: building guided tours or trails.",
                            " ",
                            "&eClick to open."
                    ))
            );
            tagAction(routes, "open_routes");
            inv.setItem(SLOT_TOOL_ROUTES, routes);
        }

        if (player.hasPermission("aegis.admin.season") || plugin.isAdmin(player)) {
            ItemStack season = GUIManager.createItem(
                    Material.GOLDEN_HELMET,
                    plugin.gui().tr(player, "button_admin_season", "&6Staff Season"),
                    plugin.gui().trList(player, "admin_season_lore", List.of(
                            "&7What: pin featured plots and routes",
                            "&7for the current staff season.",
                            "&7When: events, town spotlights, tours.",
                            " ",
                            "&eClick to open."
                    ))
            );
            tagAction(season, "open_season");
            inv.setItem(SLOT_TOOL_SEASON, season);
        }

        if (mod(com.aegisguard.config.Modules.Id.ARENA)
                && (player.hasPermission("aegis.arena.admin") || player.hasPermission("aegis.arena.steward") || plugin.isAdmin(player))) {
            ItemStack arena = GUIManager.createItem(
                    Material.DIAMOND_SWORD,
                    plugin.gui().tr(player, "button_admin_arena", "&cArena Admin"),
                    plugin.gui().trList(player, "admin_arena_lore", List.of(
                            "&7What: configure dungeon arenas, abort runs,",
                            "&7and review reward ledger entries.",
                            "&7When: building Lava Dungeon or party PvE.",
                            " ",
                            "&eClick to open."
                    ))
            );
            tagAction(arena, "open_arena");
            inv.setItem(SLOT_TOOL_ARENA, arena);
        }
    }

    private void addRestoreQueueItem(Player player, Inventory inv) {
        if (plugin.restoreRequests() == null || !plugin.restoreRequests().canReview(player)) return;
        ItemStack queue = GUIManager.createItem(
                Material.WRITABLE_BOOK,
                plugin.gui().tr(player, "button_admin_restore_queue", "&dRestore Requests"),
                plugin.gui().trList(player, "admin_restore_queue_lore", List.of(
                        "&7What: approve or deny owner restore requests.",
                        "&7When: players are waiting in staff restore mode.",
                        " ",
                        "&eClick to open."
                ))
        );
        tagAction(queue, "open_restore_queue");
        inv.setItem(SLOT_TOOL_RESTORE_QUEUE, queue);
    }

    private void addAuditItem(Player player, Inventory inv) {
        if (mod(com.aegisguard.config.Modules.Id.AUDIT)
                && player.hasPermission("aegis.admin.audit")) {
            ItemStack auditLedger = GUIManager.createItem(
                    Material.WRITTEN_BOOK,
                    plugin.gui().tr(player, "button_admin_audit", "&eStaff Audit Ledger"),
                    plugin.gui().trList(player, "admin_audit_lore", List.of(
                            "&7What: review staff restores, Doctor repairs,",
                            "&7migrations, bypass toggles, and ClaimBlock edits.",
                            "&7When: accountability checks or incident review.",
                            " ",
                            "&eClick to open."
                    ))
            );
            tagAction(auditLedger, "open_audit");
            inv.setItem(SLOT_TOOL_AUDIT_LEDGER, auditLedger);
        }
    }

    private void addTerritoryOpsItems(Player player, Inventory inv) {
        ItemStack setSpawn = GUIManager.createItem(
                Material.RESPAWN_ANCHOR,
                plugin.gui().tr(player, "button_admin_set_spawn", "&aSet Current Plot as Spawn"),
                plugin.gui().trList(player, "admin_set_spawn_lore", List.of(
                        "&7What: set this staff plot's safe spot as public Spawn.",
                        "&7When: standing inside a server/staff plot.",
                        " ",
                        "&7A recovery snapshot may be taken first.",
                        "&8Does not change ownership.",
                        "&eClick to set."
                ))
        );
        tagAction(setSpawn, "set_current_plot_spawn");
        inv.setItem(SLOT_TOOL_SET_SPAWN, setSpawn);

        ItemStack convert = GUIManager.createItem(
                Material.STRUCTURE_BLOCK,
                plugin.gui().tr(player, "button_admin_convert_server", "&cConvert Plot → Server Plot"),
                plugin.gui().trList(player, "admin_convert_server_lore", List.of(
                        "&7What: convert the personal plot you are standing in",
                        "&7into a server zone (Spawn, Hub, Town, Event,",
                        "&7Shop, Arena, or plain server land).",
                        "&7When: a finished personal build should become",
                        "&7public staff territory without rebuilding.",
                        " ",
                        "&cOwnership moves to the server.",
                        "&cRoles and Guest Passes are cleared.",
                        "&7Confirms before changing anything.",
                        "&eClick to open."
                ))
        );
        tagAction(convert, "open_convert_server");
        inv.setItem(SLOT_TOOL_CONVERT, convert);
    }

    public void handleClick(Player player, InventoryClickEvent e) {
        // Only respond when the TOP inventory is ours.
        if (!(e.getView().getTopInventory().getHolder() instanceof AdminHolder holder)) return;
        Category from = holder.category();

        // Cancel everything (prevents item stealing / shift-moves).
        e.setCancelled(true);

        // Ignore clicks in the player's own inventory (QoL: no accidental moves / spam).
        if (e.getClickedInventory() == null || e.getClickedInventory() != e.getView().getTopInventory()) return;

        // Hard guard: only admins can interact
        if (!plugin.isAdmin(player)) {
            plugin.effects().playError(player);
            player.closeInventory();
            return;
        }

        ItemStack item = e.getCurrentItem();
        if (item == null || item.getType() == Material.AIR) return;

        // Silently ignore filler (and any untagged items)
        String action = getAction(item);
        if (action == null || action.isBlank()) return;

        switch (action) {
            // --- Category navigation ---
            case "open_cat_policy" -> { plugin.effects().playMenuFlip(player); open(player, Category.POLICY); }
            case "open_cat_territory" -> { plugin.effects().playMenuFlip(player); open(player, Category.TERRITORY); }
            case "open_cat_recovery" -> { plugin.effects().playMenuFlip(player); open(player, Category.RECOVERY); }
            case "open_cat_content" -> { plugin.effects().playMenuFlip(player); open(player, Category.CONTENT); }
            case "back_staff" -> { plugin.effects().playMenuFlip(player); open(player); }

            // --- Toggles ---
            case "toggle_auto_remove_banned" -> { GUIManager.playClick(player); toggleAndReopen(player, "admin.auto_remove_banned", false, from); }
            case "toggle_bypass_claim_limit" -> { GUIManager.playClick(player); toggleAndReopen(player, "admin.bypass_claim_limit", false, from); }
            case "toggle_broadcast_admin_actions" -> { GUIManager.playClick(player); toggleAndReopen(player, "admin.broadcast_admin_actions", false, from); }
            case "toggle_unlimited_plots" -> { GUIManager.playClick(player); toggleAndReopen(player, "admin.unlimited_plots", true, from); }
            case "toggle_proxy_sync" -> { GUIManager.playClick(player); toggleAndReopen(player, "sync.proxy.enabled", false, from); }
            case "toggle_low_overhead_mode" -> { GUIManager.playClick(player); toggleAndReopen(player, "performance.low_overhead_mode", false, from); }
            case "toggle_auto_player_backups" -> { GUIManager.playClick(player); toggleAndReopen(player, "snapshots.automatic_player.enabled", false, from); }
            case "toggle_auto_backup_builds" -> { GUIManager.playClick(player); toggleAndReopen(player, "snapshots.automatic_player.build_backup.enabled", false, from); }
            case "toggle_backup_entities" -> { GUIManager.playClick(player); toggleAndReopen(player, "snapshots.build_backup.copy_entities", false, from); }
            case "toggle_expansion_approval_mode" -> {
                if (!mod(com.aegisguard.config.Modules.Id.EXPANSIONS)) return;
                GUIManager.playClick(player); cycleExpansionApprovalMode(player, from);
            }

            // --- Tools ---
            case "open_requests" -> {
                if (!mod(com.aegisguard.config.Modules.Id.EXPANSIONS)) return;
                plugin.gui().expansionAdmin().open(player); plugin.effects().playMenuFlip(player);
            }
            case "open_instant_approvals" -> {
                if (!mod(com.aegisguard.config.Modules.Id.EXPANSIONS)) return;
                plugin.gui().expansionInstantApprovals().open(player);
                plugin.effects().playMenuFlip(player);
            }
            case "open_plot_list" -> { plugin.gui().plotList().open(player, 0); plugin.effects().playMenuFlip(player); }
            case "open_diagnostics" -> { plugin.gui().doctor().open(player); plugin.effects().playMenuFlip(player); }

            case "reload_all" -> handleReloadAll(player, from);
            case "refresh_lang" -> handleRefreshLang(player, from);

            case "open_snapshots" -> {
                if (!mod(com.aegisguard.config.Modules.Id.SNAPSHOTS) || plugin.getSnapshotManager() == null) {
                    sendKey(player, "snapshots_disabled", "&cSnapshots are disabled.");
                    plugin.effects().playError(player);
                    return;
                }
                plugin.gui().openSnapshotAdmin(player);
                plugin.effects().playMenuFlip(player);
            }
            case "cycle_snapshot_schedule" -> {
                if (!mod(com.aegisguard.config.Modules.Id.SNAPSHOTS)) return;
                GUIManager.playClick(player);
                cycleSnapshotSchedule(player, from);
            }

            case "open_world_controls" -> {
                plugin.effects().playMenuFlip(player);
                plugin.gui().worldControls().open(player);
            }
            case "open_migration" -> {
                if (plugin.gui().migration() != null) {
                    plugin.gui().migration().open(player);
                    plugin.effects().playMenuFlip(player);
                } else {
                    sendKey(player, "migration_unavailable", "&cMigration wizard is unavailable.");
                    plugin.effects().playError(player);
                }
            }
            case "open_season" -> {
                if (player.hasPermission("aegis.admin.season") || plugin.isAdmin(player)) {
                    plugin.gui().seasons().open(player);
                    plugin.effects().playMenuFlip(player);
                } else {
                    plugin.msg().send(player, "no_perm");
                    plugin.effects().playError(player);
                }
            }
            case "open_routes" -> {
                if (!mod(com.aegisguard.config.Modules.Id.ROUTES)) return;
                if ((player.hasPermission("aegis.admin.routes") || plugin.isAdmin(player))
                        && plugin.gui().routeAdmin() != null) {
                    plugin.gui().routeAdmin().open(player);
                    plugin.effects().playMenuFlip(player);
                } else {
                    plugin.msg().send(player, "no_perm");
                    plugin.effects().playError(player);
                }
            }
            case "open_arena" -> {
                if (!mod(com.aegisguard.config.Modules.Id.ARENA)) return;
                if ((player.hasPermission("aegis.arena.admin")
                        || player.hasPermission("aegis.arena.steward")
                        || plugin.isAdmin(player))
                        && plugin.gui().arenaAdmin() != null) {
                    plugin.gui().arenaAdmin().open(player);
                    plugin.effects().playMenuFlip(player);
                } else {
                    plugin.msg().send(player, "no_perm");
                    plugin.effects().playError(player);
                }
            }

            case "open_restore_queue" -> {
                if (plugin.restoreRequests() == null || !plugin.restoreRequests().canReview(player)) {
                    plugin.msg().send(player, "no_perm");
                    plugin.effects().playError(player);
                    return;
                }
                plugin.gui().restoreRequests().open(player);
                plugin.effects().playMenuFlip(player);
            }

            case "open_audit" -> {
                if (!mod(com.aegisguard.config.Modules.Id.AUDIT)) return;
                if (player.hasPermission("aegis.admin.audit") && plugin.gui().audit() != null) {
                    plugin.gui().audit().open(player);
                    plugin.effects().playMenuFlip(player);
                } else {
                    plugin.msg().send(player, "no_perm");
                    plugin.effects().playError(player);
                }
            }



            case "set_current_plot_spawn" -> setCurrentPlotAsSpawn(player, from);
            case "open_convert_server" -> {
                plugin.effects().playMenuFlip(player);
                plugin.gui().convertToServer().openFromStanding(player);
            }

            // --- Navigation ---
            case "close_menu" -> { player.closeInventory(); plugin.effects().playMenuClose(player); }
            case "back_main" -> plugin.gui().openMain(player);
            case "open_settings" -> {
                plugin.effects().playMenuFlip(player);
                plugin.gui().settings().open(player, SettingsGUI.ReturnTo.STAFF_MENU);
            }

            default -> {
                // Unknown action: ignore safely
            }
        }
    }

    private void setCurrentPlotAsSpawn(Player player, Category from) {
        Plot plot = plugin.store().getPlotAt(player.getLocation());
        if (plot == null || !plot.isServerZone()) {
            sendKey(player, "spawn_requires_staff_plot", "&cStand inside a staff/server plot to set Spawn.");
            plugin.effects().playError(player);
            return;
        }

        var safeLocation = plugin.safeTravel() != null
                ? plugin.safeTravel().findSafeDestination(player.getLocation())
                : TeleportUtil.findSafeDestination(player.getLocation());
        if (safeLocation == null) {
            sendKey(player, "spawn_unsafe_location", "&cThis location is not safe for player travel.");
            plugin.effects().playError(player);
            return;
        }

        if (plugin.getSnapshotManager() != null
                && plugin.getConfig().getBoolean("snapshots.auto_snapshot.before_staff_destination", true)) {
            Safe.run(() -> {
                plugin.getSnapshotManager().createSnapshot(plot,
                        com.aegisguard.snapshots.ClaimSnapshot.SnapshotType.PRE_STAFF_DESTINATION,
                        "Before setting public Spawn destination", player.getUniqueId());
            }, "AdminGUI.getUniqueId");
        }

        plot.setSpawnLocation(safeLocation);
        plot.setServerWarp(true, "Spawn", Material.BEACON);
        if (plot.getWarpCategory() == null || plot.getWarpCategory().isBlank()) {
            plot.setWarpCategory("SPAWN");
        }
        plugin.store().savePlot(plot);
        sendKey(player, "spawn_destination_set", "&aThis staff plot is now the public Spawn destination.");
        plugin.effects().playConfirm(player);
        open(player, from);
    }

    // --- 1.2.6 QoL: safer reload handlers split out for clarity ---

    private void handleReloadAll(Player player, Category from) {
        plugin.effects().playMenuFlip(player);
        sendKey(player, "admin_reloading", "&eReloading AegisGuard settings...");

        plugin.runGlobalAsync(() -> {
            try {
                plugin.runMainGlobal(() -> {
                    try {
                        // Prefer central reload pipeline if present
                        tryInvokeReloadAegisGuard(true);
                    } catch (RuntimeException t) {
                        // Fallback
                        try { plugin.reloadConfig(); } catch (RuntimeException ex) {
                            log.warn("log_admingui_reload_config_failed", "reloadConfig failed: {ERROR}", ex);
                        }
                        tryInvokeNoArg(plugin.cfg(), "reload", "load", "refresh", "reloadAll", "reloadConfig");
                        tryInvokeNoArg(plugin.worldRules(), "reload", "load", "refresh");
                        try {
                            if (plugin.codex() != null) plugin.codex().reload();
                        } catch (RuntimeException ex) {
                            log.warn("log_admingui_codex_reload_failed", "Codex reload failed: {ERROR}", ex);
                        }
                    }
                });
            } catch (RuntimeException t) {
                log.warn("log_admingui_reload_block_failed", "runMainGlobal reload block failed: {ERROR}", t);
            }

            // Store load can be heavy; keep async
            try {
                if (plugin.store() != null) plugin.store().load();
            } catch (RuntimeException t) {
                log.warn("log_admingui_store_load_failed", "store.load failed: {ERROR}", t);
            }

            plugin.runMain(player, () -> {
                sendKey(player, "admin_reload_complete", "&aReload complete.");
                plugin.effects().playConfirm(player);
                open(player, from);
            });
        });
    }

    private void handleRefreshLang(Player player, Category from) {
        plugin.effects().playMenuFlip(player);
        sendKey(player, "admin_refreshing_lang", "&aRefreshing language packs...");

        plugin.runGlobalAsync(() -> {
            try {
                plugin.runMainGlobal(() -> {
                    try {
                        if (plugin.codex() != null) plugin.codex().reload();
                    } catch (RuntimeException t) {
                        log.warn("log_admingui_codex_refresh_failed", "Codex refresh failed: {ERROR}", t);
                    }
                });
            } catch (RuntimeException t) {
                log.warn("log_admingui_refresh_block_failed", "runMainGlobal refresh block failed: {ERROR}", t);
            }

            plugin.runMain(player, () -> {
                sendKey(player, "admin_refresh_lang_complete", "&aLanguage packs refreshed.");
                plugin.effects().playConfirm(player);
                open(player, from);
            });
        });
    }

    // --- HELPERS ---

    /**
     * Tag an item so GUIListener (and this class) can identify it without guessing slots.
     * Key: aegis_action
     */
    private void tagAction(ItemStack item, String action) {
        if (item == null || action == null || action.isBlank()) return;

        Safe.run(() -> {
            ItemMeta meta = item.getItemMeta();
            if (meta == null) return;

            NamespacedKey key = new NamespacedKey(plugin, "aegis_action");
            meta.getPersistentDataContainer().set(key, PersistentDataType.STRING, action.trim().toLowerCase());
            item.setItemMeta(meta);
        }, "AdminGUI.tagAction");
    }

    private String getAction(ItemStack item) {
        if (item == null) return null;
        return Safe.get(() -> {
            ItemMeta meta = item.getItemMeta();
            if (meta == null) return null;
            NamespacedKey key = new NamespacedKey(plugin, "aegis_action");
            return meta.getPersistentDataContainer().get(key, PersistentDataType.STRING);
        }, null, "AdminGUI.getAction");
    }

    private void addToggle(Player p, Inventory inv, int slot, String path, String nameKey, String loreKey,
                           Material mat, boolean def, List<String> fallbackLore, String actionKey) {

        boolean val = plugin.getConfig().getBoolean(path, def);

        String name = plugin.gui().tr(p, nameKey, "&eSetting");
        String status = plugin.gui().tr(p, val ? "toggle_on" : "toggle_off", val ? "&aON" : "&cOFF");

        String display = plugin.gui().tr(
                p,
                "admin_toggle_format",
                "{NAME}: {STATE}",
                Vars.of("NAME", name, "STATE", status)
        );

        Material icon = mat;

        List<String> lore = plugin.gui().trList(
                p,
                loreKey,
                fallbackLore
        );

        ItemStack it = GUIManager.createItem(icon, display, lore);
        tagAction(it, actionKey);
        inv.setItem(slot, it);
    }

    private void addExpansionModeToggle(Player p, Inventory inv) {
        boolean instant = isExpansionInstantMode();
        String modeLabel = plugin.gui().tr(
                p,
                instant ? "admin_expansion_mode_instant" : "admin_expansion_mode_queue",
                instant ? "&bInstant" : "&6Queue"
        );
        String display = plugin.gui().tr(
                p,
                "button_admin_expansion_mode",
                "&eExpansion Approval: {MODE}",
                Vars.of("MODE", modeLabel)
        );
        List<String> lore = plugin.gui().trList(
                p,
                instant ? "admin_expansion_mode_lore_instant" : "admin_expansion_mode_lore_queue",
                instant
                        ? List.of(
                        "&7Current: &bInstant",
                        "&7Valid expansion requests auto-approve",
                        "&7and are written to audit history.",
                        " ",
                        "&7Use Instant when staff is away or on",
                        "&7small trusted servers that want self-serve growth.",
                        " ",
                        "&cCaution: borders grow without staff review.",
                        "&eClick to switch to Queue."
                )
                        : List.of(
                        "&7Current: &6Queue",
                        "&7Players submit expansion requests;",
                        "&7staff must approve or deny each one.",
                        " ",
                        "&7Default for most servers — keeps growth reviewed.",
                        " ",
                        "&7Click to switch to Instant (auto-approve).",
                        "&eClick to cycle mode."
                )
        );
        Material icon = instant ? Material.LIGHTNING_ROD : Material.HOPPER;
        ItemStack it = GUIManager.createItem(icon, display, lore);
        tagAction(it, "toggle_expansion_approval_mode");
        inv.setItem(SLOT_TOGGLE_EXPANSION_MODE, it);
    }

    private boolean isExpansionInstantMode() {
        if (plugin.getExpansionRequestManager() != null) {
            return plugin.getExpansionRequestManager().getApprovalMode()
                    == com.aegisguard.expansions.ExpansionRequestManager.ApprovalMode.INSTANT;
        }
        String nested = plugin.getConfig().getString("expansions.approval.mode", "");
        String raw = (nested != null && !nested.isBlank())
                ? nested
                : plugin.getConfig().getString("expansions.approval_mode", "QUEUE");
        if (raw == null) return false;
        String s = raw.trim().toUpperCase();
        return s.equals("INSTANT") || s.equals("AUTO") || s.equals("AUTO_APPROVE") || s.equals("AUTOAPPROVE");
    }

    /**
     * Cycle expansions.approval_mode between QUEUE and INSTANT, persist to config.yml,
     * and keep the preferred nested key in sync so runtime reads update immediately.
     */
    private void cycleExpansionApprovalMode(Player p, Category from) {
        boolean nextInstant = !isExpansionInstantMode();
        String next = nextInstant ? "INSTANT" : "QUEUE";

        // Documented key + preferred nested key (ExpansionRequestManager reads either live).
        plugin.runConfigWrite(() -> plugin.getConfig().set("expansions.approval_mode", next));
        plugin.runConfigWrite(() -> plugin.getConfig().set("expansions.approval.mode", next));
        if (plugin.cfg() != null && plugin.cfg().raw() != null && plugin.cfg().raw() != plugin.getConfig()) {
            plugin.cfg().raw().set("expansions.approval_mode", next);
            plugin.cfg().raw().set("expansions.approval.mode", next);
        }

        plugin.runMainGlobal(() -> {
            try {
                plugin.requestConfigSave();
            } catch (RuntimeException t) {
                log.warn("log_admingui_expansion_mode_save_failed", "Failed to save expansion approval mode: {ERROR}", t);
            }

            plugin.runMain(p, () -> {
                Safe.run(() -> {
                    if (plugin.cfg() != null) {
                        tryInvokeNoArg(plugin.cfg(), "reload", "load", "refresh", "reloadAll", "reloadConfig");
                    }
                }, "AdminGUI.reloadCfg");

                // Ensure both keys survive reload (preferred path must not lag the documented key).
                plugin.runConfigWrite(() -> plugin.getConfig().set("expansions.approval_mode", next));
                plugin.runConfigWrite(() -> plugin.getConfig().set("expansions.approval.mode", next));

                sendKey(
                        p,
                        nextInstant ? "admin_expansion_mode_set_instant" : "admin_expansion_mode_set_queue",
                        nextInstant
                                ? "&bExpansion approval set to Instant (auto-approve)."
                                : "&6Expansion approval set to Queue (staff review)."
                );
                plugin.effects().playConfirm(p);
                open(p, from);
            });
        });
    }

    /**
     * Toggle a boolean config value and reopen AFTER saving.
     * 1.2.6 QoL:
     * - Save config on the server/global thread, then reopen for the player.
     * - Reload cfg wrapper (if present) on main thread.
     */
    private void toggleAndReopen(Player p, String path, boolean def, Category from) {
        boolean current = plugin.getConfig().getBoolean(path, def);
        boolean next = !current;

        plugin.runConfigWrite(() -> plugin.getConfig().set(path, next));

        plugin.runMainGlobal(() -> {
            try {
                plugin.requestConfigSave();
            } catch (RuntimeException t) {
                log.warn("log_admingui_config_save_failed", "Failed to save config: {ERROR}", t);
            }

            plugin.runMain(p, () -> {
                // Reload wrapper if it exists
                Safe.run(() -> {
                    if (plugin.cfg() != null) {
                        tryInvokeNoArg(plugin.cfg(), "reload", "load", "refresh", "reloadAll", "reloadConfig");
                    }
                }, "AdminGUI.reloadCfg");

                // Generic feedback (works for ALL toggles)
                String msg = next ? "&aSetting enabled." : "&cSetting disabled.";
                sendKey(p, next ? "admin_setting_enabled" : "admin_setting_disabled", msg);

                open(p, from);
            });
        });
    }

    private void addSnapshotScheduleButton(Player p, Inventory inv) {
        boolean enabled = plugin.getConfig().getBoolean("snapshots.scheduled.enabled", false)
                && plugin.getConfig().getBoolean("snapshots.enabled", true);
        int minutes = Math.max(1, plugin.getConfig().getInt("snapshots.scheduled.interval_minutes", 360));
        String interval = enabled
                ? plugin.gui().tr(p, "admin_snapshot_schedule_interval", "&aEvery {MINUTES} min",
                Vars.of("MINUTES", String.valueOf(minutes)))
                : plugin.gui().tr(p, "admin_snapshot_schedule_off", "&cOff");
        String display = plugin.gui().tr(p, "button_admin_snapshot_schedule",
                "&dAuto Snapshots: {STATE}", Vars.of("STATE", interval));
        List<String> lore = plugin.gui().trList(p, enabled
                        ? "admin_snapshot_schedule_lore_on"
                        : "admin_snapshot_schedule_lore_off",
                enabled
                        ? List.of(
                        "&7Takes plot-data snapshots of server zones",
                        "&7on a timer. Does not copy world builds.",
                        " ",
                        "&eClick to cycle Off / 15m / 1h / 6h / 24h.")
                        : List.of(
                        "&7Automatic server-zone snapshots are off.",
                        "&7Does not copy world builds.",
                        " ",
                        "&eClick to cycle Off / 15m / 1h / 6h / 24h."));
        ItemStack it = GUIManager.createItem(Material.CLOCK, display, lore);
        tagAction(it, "cycle_snapshot_schedule");
        inv.setItem(SLOT_TOOL_SNAPSHOT_SCHEDULE, it);
    }

    private void cycleSnapshotSchedule(Player p, Category from) {
        if (plugin.getSnapshotManager() == null) {
            sendKey(p, "snapshots_disabled", "&cSnapshots are disabled.");
            plugin.effects().playError(p);
            return;
        }
        int next = plugin.getSnapshotManager().cycleScheduledInterval();
        plugin.runMainGlobal(() -> {
            try {
                plugin.requestConfigSave();
            } catch (RuntimeException t) {
                log.warn("log_admingui_snapshot_schedule_save_failed", "Failed to save snapshot schedule: {ERROR}", t);
            }
            plugin.runMain(p, () -> {
                plugin.restartScheduledSnapshotTask();
                String msg = next <= 0
                        ? plugin.gui().tr(p, "admin_snapshot_schedule_set_off", "&cAutomatic snapshots disabled.")
                        : plugin.gui().tr(p, "admin_snapshot_schedule_set",
                        "&aAutomatic snapshots every {MINUTES} minutes.",
                        Vars.of("MINUTES", String.valueOf(next)));
                p.sendMessage(ChatColor.translateAlternateColorCodes('&', msg));
                plugin.effects().playConfirm(p);
                open(p, from);
            });
        });
    }

    private boolean mod(com.aegisguard.config.Modules.Id id) {
        return Safe.get(() -> plugin.modules().on(id), id.defaultOn(), "AdminGUI.mod");
    }

    private String snapshotsLoreKey() {
        var backup = plugin.getSnapshotManager() == null ? null : plugin.getSnapshotManager().buildBackup();
        if (backup != null && backup.isReady()) return "admin_snapshots_lore_builds";
        if (backup != null && backup.isConfiguredOn()) return "admin_snapshots_lore_need_we";
        return "admin_snapshots_lore";
    }

    private List<String> snapshotsLoreDefault() {
        var backup = plugin.getSnapshotManager() == null ? null : plugin.getSnapshotManager().buildBackup();
        if (backup != null && backup.isReady()) {
            return List.of(
                    "&7What: browse recovery points and restore claims.",
                    "&aThe build-copy engine is active for staff snapshots.",
                    " ",
                    "&cRollback overwrites the live claim — confirm carefully.",
                    "&eClick to open."
            );
        }
        if (backup != null && backup.isConfiguredOn()) {
            return List.of(
                    "&7What: browse recovery points and restore claims.",
                    "&eConfigured engine is unavailable — restores are",
                    "&edata-only until it can run (see engine setting).",
                    " ",
                    "&eClick to open."
            );
        }
        return List.of(
                "&7What: browse recovery points and restore claims.",
                "&7Creates copies of flags, members, and bounds.",
                "&7Does not save world blocks unless build backup is on.",
                " ",
                "&cRollback overwrites the live claim — confirm carefully.",
                "&eClick to open.",
                " ",
                "&eEnable snapshots.build_backup (built-in engine by default)."
        );
    }

    private String recoverySectionLoreKey() {
        var backup = plugin.getSnapshotManager() == null ? null : plugin.getSnapshotManager().buildBackup();
        if (backup != null && backup.isReady()) return "staff_recovery_section_lore_builds";
        return "staff_recovery_section_lore";
    }

    private List<String> recoverySectionLoreDefault() {
        var backup = plugin.getSnapshotManager() == null ? null : plugin.getSnapshotManager().buildBackup();
        if (backup != null && backup.isReady()) {
            return List.of(
                    "&7Claim snapshots with build copies, audit,",
                    "&7doctor, and migration."
            );
        }
        return List.of(
                "&7Claim-data snapshots, audit, doctor,",
                "&7and migration."
        );
    }

    private void sendKey(Player p, String key, String fallback) {
        String msg = Safe.get(() -> {
            if (plugin.codex() != null) {
                String tr = plugin.codex().tr(p, key);
                if (tr != null && !tr.isBlank() && !tr.equalsIgnoreCase(key)) return tr;
            }
            return fallback;
        }, fallback, "AdminGUI.sendKey");

        p.sendMessage(ChatColor.translateAlternateColorCodes('&', msg));
    }

    private void tryInvokeReloadAegisGuard(boolean refreshMenus) {
        try {
            Method m = plugin.getClass().getMethod("reloadAegisGuard", boolean.class);
            m.setAccessible(true);
            m.invoke(plugin, refreshMenus);
        } catch (ReflectiveOperationException | RuntimeException t) {
            throw new RuntimeException(t);
        }
    }

    private static void tryInvokeNoArg(Object target, String... methodNames) {
        if (target == null || methodNames == null) return;
        for (String name : methodNames) {
            if (name == null || name.isBlank()) continue;
            try {
                Method m = target.getClass().getMethod(name);
                m.setAccessible(true);
                m.invoke(target);
                return;
            } catch (ReflectiveOperationException | RuntimeException e) {
                Safe.note("AdminGUI.tryInvokeNoArg", e);
            }
        }
    }

}
