package com.aegisguard.admin;

import com.aegisguard.util.Log;
import com.aegisguard.util.Vars;
import com.aegisguard.AegisGuard;
import com.aegisguard.audit.AuditCategory;
import com.aegisguard.config.ConfigMigrationService;
import com.aegisguard.data.Plot;
import com.aegisguard.data.Zone;
import com.aegisguard.migration.MigrationManager;
import com.aegisguard.migration.MigrationManager.MigrationOptions;
import com.aegisguard.migration.MigrationManager.SourcePlugin;
import com.aegisguard.selection.SelectionService;
import com.aegisguard.snapshots.ClaimSnapshot;
import com.aegisguard.snapshots.RestoreOperation;
import com.aegisguard.snapshots.RestorePreview;
import com.aegisguard.snapshots.RestoreScope;
import com.aegisguard.territory.TerritoryLifeService;
import com.aegisguard.util.Safe;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.StringUtil;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.EnumSet;
import java.util.Set;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public class AdminCommand implements CommandExecutor, TabCompleter {

    private final AegisGuard plugin;
    private final Log log;
    private final MigrationManager migrationManager;

    private static final String[] SUB_COMMANDS = {
            "reload", "bypass", "menu", "manage", "convert", "wand", "claim", "blocks", "merge", "migrate", "doctor",
            "health", "rentals", "discover", "activity", "snapshot", "restore", "restores", "audit", "season", "skill", "transition", "upgrade", "v130", "v140",
            "staffchat", "sc", "discord", "plots", "inspect", "network",
            "help"
    };

    private static final String[] MIGRATE_ACTIONS = {
            "list", "preview", "import", "help", "storage", "backend"
    };

    private static final String[] MIGRATE_SOURCES = {
            "griefprevention", "gp", "griefdefender", "gd", "lands", "plotsquared", "ps"
    };

    private static final String[] MIGRATE_OPTIONS = {
            "--force", "--no-trusted", "--no-flags", "--world="
    };

    public AdminCommand(AegisGuard plugin) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "AdminCommand");
        this.migrationManager = plugin.migration() != null ? plugin.migration() : new MigrationManager(plugin);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
                plugin.reloadAegisGuard(true);
                sendLocalized(sender, "admin_console_reload_complete", "&aAegisGuard reload complete.");
                plugin.console().info("log_admin_console_reload",
                        "AegisGuard was reloaded from the server console.");
                return true;
            }
            if (args.length > 0 && args[0].equalsIgnoreCase("health")) {
                StaffHealthCheck.report(plugin, sender);
                return true;
            }
            if (args.length > 0 && isTransitionSubcommand(args[0])) {
                handleTransition(sender);
                return true;
            }
            sendLocalized(sender, "players_only", "&cError: This command can only be used by players.");
            return true;
        }

        // aegis.admin.access — granted by aegis.admin and by every granular
        // aegis.admin.* node — is all the command itself requires (#229).
        if (!player.hasPermission(AdminPermissions.ACCESS)) {
            plugin.msg().send(player, "no_perm");
            return true;
        }

        if (args.length == 0) {
            plugin.gui().admin().open(player);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        if (!AdminPermissions.canUse(player, sub, args)) {
            plugin.msg().send(player, "no_perm");
            return true;
        }
        switch (sub) {
            case "reload" -> handleReload(player);
            case "bypass" -> handleBypass(player);
            case "menu" -> plugin.gui().admin().open(player);
            case "manage" -> handleServerManage(player);
            case "wand" -> handleWand(player, args);
            case "claim" -> handleServerClaim(player);
            case "migrate" -> handleMigrate(player, args);
            case "doctor" -> runDoctor(player, args);
            case "health" -> {
                if (AdminPermissions.canUse(player, "health", args)) {
                    StaffHealthCheck.report(plugin, player);
                } else {
                    plugin.msg().send(player, "no_perm");
                }
            }
            case "snapshot" -> handleSnapshot(player, args);
            case "restore" -> handleRestore(player, args);
            case "restores", "restorequeue" -> handleRestores(player, args);
            case "convert" -> handleConvert(player, args);
            case "blocks" -> handleBlocks(player, args);
            case "merge" -> handleServerMerge(player, args);
            case "rentals" -> handleAdminRentals(player, args);
            case "discover" -> handleAdminDiscover(player, args);
            case "season" -> handleAdminSeason(player, args);
            case "skill" -> handleAdminSkill(player, args);
            case "activity" -> handleAdminActivity(player);
            case "audit" -> handleAudit(player);
            case "transition", "upgrade", "v130", "v140" -> handleTransition(player);
            case "staffchat", "sc" -> handleStaffChat(player, args);
            case "discord" -> handleDiscord(player, args);
            case "plots" -> handleAdminPlots(player, args);
            case "inspect" -> handleAdminInspect(player, args);
            case "setowner" -> handleAdminSetOwner(player, args);
            case "heir" -> handleAdminHeir(player, args);
            case "network" -> handleNetwork(player, args);
            case "help" -> sendAdminHelp(player);
            default -> sendAdminHelp(player);
        }

        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (!(sender instanceof Player)) return Collections.emptyList();

        if (args.length == 1) {
            // Only complete subcommands the sender's nodes allow (#229).
            List<String> allowed = new ArrayList<>();
            for (String sub : SUB_COMMANDS) {
                if (AdminPermissions.canUse((Player) sender, sub, new String[]{sub})) {
                    allowed.add(sub);
                }
            }
            return StringUtil.copyPartialMatches(args[0], allowed, new ArrayList<>());
        }

        // Deeper completions belong to a subcommand the sender can run.
        if (!AdminPermissions.canUse((Player) sender, args[0], args)) {
            return Collections.emptyList();
        }

        if (args[0].equalsIgnoreCase("wand") && args.length == 2) {
            return StringUtil.copyPartialMatches(args[1], List.of("server", "migration"), new ArrayList<>());
        }
        if (args[0].equalsIgnoreCase("migrate")) {
            if (args.length == 2) {
                return StringUtil.copyPartialMatches(args[1], Arrays.asList(MIGRATE_ACTIONS), new ArrayList<>());
            }
            if (args.length == 3) {
                return StringUtil.copyPartialMatches(args[2], Arrays.asList(MIGRATE_SOURCES), new ArrayList<>());
            }
            if (args.length >= 4) {
                return StringUtil.copyPartialMatches(args[args.length - 1], Arrays.asList(MIGRATE_OPTIONS), new ArrayList<>());
            }
        }

        if (args[0].equalsIgnoreCase("network") && args.length == 2) {
            List<String> networkSubs = new ArrayList<>(List.of("find"));
            if (AdminPermissions.canUse((Player) sender, "network",
                    new String[]{"network", "broadcast"})) {
                networkSubs.add("broadcast");
            }
            return StringUtil.copyPartialMatches(args[1], networkSubs, new ArrayList<>());
        }
        if (args[0].equalsIgnoreCase("network") && args.length == 3
                && args[1].equalsIgnoreCase("find")) {
            List<String> names = new ArrayList<>();
            for (Player p : Bukkit.getOnlinePlayers()) names.add(p.getName());
            return StringUtil.copyPartialMatches(args[2], names, new ArrayList<>());
        }

        if (args[0].equalsIgnoreCase("snapshot") && args.length == 2) {
            return StringUtil.copyPartialMatches(args[1], List.of("here", "current"), new ArrayList<>());
        }
        if (args[0].equalsIgnoreCase("restores") || args[0].equalsIgnoreCase("restorequeue")) {
            if (args.length == 2) {
                return StringUtil.copyPartialMatches(args[1],
                        List.of("list", "approve", "deny"), new ArrayList<>());
            }
            if (args.length == 3 && (args[1].equalsIgnoreCase("approve") || args[1].equalsIgnoreCase("deny"))
                    && plugin.restoreRequests() != null) {
                List<String> ids = new ArrayList<>();
                for (var request : plugin.restoreRequests().pending()) {
                    if (request != null) ids.add(request.shortId());
                }
                return StringUtil.copyPartialMatches(args[2], ids, new ArrayList<>());
            }
        }
        if (args[0].equalsIgnoreCase("restore")) {
            if (args.length == 2) {
                return StringUtil.copyPartialMatches(args[1], List.of("here", "current", "operation"), new ArrayList<>());
            }
            if (args.length == 3) {
                if (args[1].equalsIgnoreCase("operation") && plugin.getSnapshotManager() != null) {
                    List<String> ids = plugin.getSnapshotManager().getRestoreOperations().stream()
                            .filter(operation -> operation.status() == RestoreOperation.Status.PARTIAL
                                    || operation.status() == RestoreOperation.Status.PAUSED_REVIEW)
                            .map(operation -> operation.operationId().toString()).toList();
                    return StringUtil.copyPartialMatches(args[2], ids, new ArrayList<>());
                }
                return StringUtil.copyPartialMatches(args[2], List.of("confirm"), new ArrayList<>());
            }
            if (args.length == 4 && args[1].equalsIgnoreCase("operation")) {
                return StringUtil.copyPartialMatches(args[3], List.of("retry", "release"), new ArrayList<>());
            }
            return StringUtil.copyPartialMatches(args[args.length - 1],
                    List.of("all", "data", "build", "flags", "members", "bans", "guestpasses",
                            "alliance", "lockdown", "noticeboard", "identity"), new ArrayList<>());
        }

        if (args[0].equalsIgnoreCase("convert") && args.length == 2) {
            return StringUtil.copyPartialMatches(args[1], List.of("confirm"), new ArrayList<>());
        }
        if (args[0].equalsIgnoreCase("merge")) {
            if (args.length == 2) return StringUtil.copyPartialMatches(args[1], List.of("north", "south", "east", "west"), new ArrayList<>());
            if (args.length == 3) return StringUtil.copyPartialMatches(args[2], List.of("confirm"), new ArrayList<>());
        }
        if (args[0].equalsIgnoreCase("blocks")) {
            if (args.length == 2) return StringUtil.copyPartialMatches(args[1], List.of("get", "add", "remove", "set"), new ArrayList<>());
            if (args.length == 3) {
                List<String> names = Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
                return StringUtil.copyPartialMatches(args[2], names, new ArrayList<>());
            }
            if (args.length == 4 && !args[1].equalsIgnoreCase("get")) {
                return StringUtil.copyPartialMatches(args[3], List.of("100", "500", "1000"), new ArrayList<>());
            }
        }
        if (args[0].equalsIgnoreCase("doctor")) {
            if (args.length == 2) return StringUtil.copyPartialMatches(args[1], List.of("report", "scan", "repair"), new ArrayList<>());
            if (args.length == 3 && args[1].equalsIgnoreCase("repair")) {
                return StringUtil.copyPartialMatches(args[2], List.of("confirm"), new ArrayList<>());
            }
        }
        if (args[0].equalsIgnoreCase("rentals")) {
            if (args.length == 2) return StringUtil.copyPartialMatches(args[1], List.of("cancel", "retry-settlements"), new ArrayList<>());
            if (args.length == 3 && args[1].equalsIgnoreCase("cancel")) {
                return StringUtil.copyPartialMatches(args[2], List.of("here"), new ArrayList<>());
            }
            if (args.length == 4 && args[1].equalsIgnoreCase("cancel")) {
                return StringUtil.copyPartialMatches(args[3], List.of("confirm"), new ArrayList<>());
            }
        }
        if (args[0].equalsIgnoreCase("discover") && args.length == 2) {
            return StringUtil.copyPartialMatches(args[1], List.of("feature", "unfeature", "show", "hide"), new ArrayList<>());
        }
        if ((args[0].equalsIgnoreCase("plots") || args[0].equalsIgnoreCase("inspect")) && args.length == 2) {
            List<String> names = Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
            return StringUtil.copyPartialMatches(args[1], names, new ArrayList<>());
        }
        if ((args[0].equalsIgnoreCase("staffchat") || args[0].equalsIgnoreCase("sc")) && args.length == 2) {
            return StringUtil.copyPartialMatches(args[1], List.of("off"), new ArrayList<>());
        }
        if (args[0].equalsIgnoreCase("discord")) {
            if (args.length == 2) {
                return StringUtil.copyPartialMatches(args[1], List.of("link", "unlink", "whois"), new ArrayList<>());
            }
            if (args.length == 3 && !args[1].equalsIgnoreCase("link")) {
                List<String> names = Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
                return StringUtil.copyPartialMatches(args[2], names, new ArrayList<>());
            }
            if (args.length == 3) {
                List<String> names = Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
                return StringUtil.copyPartialMatches(args[2], names, new ArrayList<>());
            }
        }

        return Collections.emptyList();
    }

    private void handleReload(Player player) {
        if (!AdminPermissions.canUse(player, "reload", new String[]{"reload"})) {
            plugin.msg().send(player, "no_perm");
            return;
        }
        plugin.reloadAegisGuard(true);
        plugin.msg().send(player, "reload_success");
        if (plugin.getNotificationManager() != null) {
            plugin.getNotificationManager().notifyAdmins(
                    "aegis.admin",
                    "admin_notify_reloaded",
                    "&6[Admin] &e{PLAYER} &7reloaded AegisGuard.",
                    Vars.of("PLAYER", player.getName())
            );
        }
        plugin.effects().playConfirm(player);
    }

    private void handleStaffChat(Player player, String[] args) {
        com.aegisguard.chat.PlotChatService chat = plugin.plotChat();
        if (chat == null || !chat.isStaffEnabled()) {
            sendLocalized(player, "staff_chat_disabled", "&cStaff chat is disabled on this server.");
            return;
        }
        if (!player.hasPermission("aegis.admin.staffchat") && !plugin.isAdmin(player)) {
            sendLocalized(player, "staff_chat_denied", "&cYou do not have permission to use staff chat.");
            return;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("off")) {
            chat.turnOffStaff(player);
            sendLocalized(player, "staff_chat_off", "&eStaff chat off. Chat is public again.");
            return;
        }
        if (args.length >= 2) {
            String message = String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length)).trim();
            switch (chat.sendStaff(player, message)) {
                case DENIED -> sendLocalized(player, "staff_chat_denied",
                        "&cYou do not have permission to use staff chat.");
                case EMPTY -> sendLocalized(player, "staff_chat_empty",
                        "&cSay something after /ag staff, or toggle with /ag staff.");
                case DISABLED -> sendLocalized(player, "staff_chat_disabled",
                        "&cStaff chat is disabled on this server.");
                default -> {
                }
            }
            return;
        }
        switch (chat.toggleStaff(player)) {
            case ON -> sendLocalized(player, "staff_chat_on",
                    "&aStaff chat on. Public chat stays with online staff.");
            case OFF -> sendLocalized(player, "staff_chat_off", "&eStaff chat off. Chat is public again.");
            case DENIED -> sendLocalized(player, "staff_chat_denied",
                    "&cYou do not have permission to use staff chat.");
            case DISABLED -> sendLocalized(player, "staff_chat_disabled",
                    "&cStaff chat is disabled on this server.");
            default -> {
            }
        }
    }

    private void handleDiscord(Player player, String[] args) {
        if (!player.hasPermission("aegis.admin.discord")) {
            plugin.msg().send(player, "no_perm");
            return;
        }
        com.aegisguard.hooks.DiscordLinkManager links = plugin.discordLinks();
        if (links == null || !links.isEnabled()) {
            sendLocalized(player, "admin_discord_linking_disabled",
                    "&cDiscord linking is disabled. Enable hooks.discord.linking in config.yml.");
            return;
        }
        if (args.length < 2) {
            sendLocalized(player, "admin_discord_usage",
                    "&eUsage: /aegisadmin discord <link|unlink|whois> <player> [discord-id]");
            return;
        }

        String action = args[1].toLowerCase(Locale.ROOT);
        switch (action) {
            case "link" -> {
                if (args.length < 4) {
                    sendLocalized(player, "admin_discord_link_usage",
                            "&eUsage: /aegisadmin discord link <player> <discord-id>");
                    return;
                }
                Player target = Bukkit.getPlayerExact(args[2]);
                if (target == null) {
                    sendLocalized(player, "player_not_found", "&cPlayer not found or offline.");
                    return;
                }
                String discordId = args[3].trim();
                if (!discordId.matches("\\d{15,25}")) {
                    sendLocalized(player, "admin_discord_bad_id",
                            "&cDiscord IDs are numeric (15–25 digits). Got: {ID}",
                            Vars.of("ID", discordId));
                    return;
                }
                if (links.link(target.getUniqueId(), discordId)) {
                    sendLocalized(player, "admin_discord_linked",
                            "&aLinked &e{PLAYER}&a to Discord &e{ID}&a.",
                            Vars.of("PLAYER", target.getName(), "ID", discordId));
                    if (plugin.audit() != null) {
                        plugin.audit().record(AuditCategory.DISCORD_LINK, player, target.getName(),
                                "Linked Discord ID " + discordId);
                    }
                } else {
                    sendLocalized(player, "admin_discord_already_linked",
                            "&e{PLAYER} is already linked to Discord {ID}.",
                            Vars.of("PLAYER", target.getName(), "ID", discordId));
                }
            }
            case "unlink" -> {
                if (args.length < 3) {
                    sendLocalized(player, "admin_discord_unlink_usage",
                            "&eUsage: /aegisadmin discord unlink <player>");
                    return;
                }
                Player target = Bukkit.getPlayerExact(args[2]);
                if (target == null) {
                    sendLocalized(player, "player_not_found", "&cPlayer not found or offline.");
                    return;
                }
                if (links.unlink(target.getUniqueId())) {
                    sendLocalized(player, "admin_discord_unlinked",
                            "&eRemoved the Discord link for {PLAYER}.",
                            Vars.of("PLAYER", target.getName()));
                    if (plugin.audit() != null) {
                        plugin.audit().record(AuditCategory.DISCORD_LINK, player, target.getName(),
                                "Removed Discord link");
                    }
                } else {
                    sendLocalized(player, "admin_discord_not_linked",
                            "&e{PLAYER} has no Discord link.",
                            Vars.of("PLAYER", target.getName()));
                }
            }
            case "whois" -> {
                if (args.length < 3) {
                    sendLocalized(player, "admin_discord_whois_usage",
                            "&eUsage: /aegisadmin discord whois <player|discord-id>");
                    return;
                }
                String query = args[2].trim();
                if (query.matches("\\d{15,25}")) {
                    UUID uuid = links.getMinecraftId(query);
                    if (uuid == null) {
                        sendLocalized(player, "admin_discord_id_not_linked",
                                "&eNo Minecraft account is linked to Discord {ID}.",
                                Vars.of("ID", query));
                    } else {
                        String name = Optional.ofNullable(Bukkit.getOfflinePlayer(uuid).getName())
                                .orElse(uuid.toString());
                        sendLocalized(player, "admin_discord_whois_result",
                                "&eDiscord {ID} is linked to {PLAYER} ({UUID}).",
                                Vars.of("ID", query, "PLAYER", name, "UUID", uuid.toString()));
                    }
                    return;
                }
                Player target = Bukkit.getPlayerExact(query);
                if (target == null) {
                    sendLocalized(player, "player_not_found", "&cPlayer not found or offline.");
                    return;
                }
                String linked = links.getDiscordId(target.getUniqueId());
                if (linked == null) {
                    sendLocalized(player, "admin_discord_not_linked",
                            "&e{PLAYER} has no Discord link.",
                            Vars.of("PLAYER", target.getName()));
                } else {
                    sendLocalized(player, "admin_discord_whois_result",
                            "&e{PLAYER} is linked to Discord {ID}.",
                            Vars.of("PLAYER", target.getName(), "ID", linked));
                }
            }
            default -> sendLocalized(player, "admin_discord_usage",
                    "&eUsage: /aegisadmin discord <link|unlink|whois> <player> [discord-id]");
        }
    }

    private void handleBypass(Player player) {
        if (!player.hasPermission("aegis.admin.bypass")) {
            plugin.msg().send(player, "no_perm");
            return;
        }

        boolean enabled = plugin.toggleBypass(player);
        String state = enabled
                ? plugin.gui().tr(player, "toggle_on", "&aON")
                : plugin.gui().tr(player, "toggle_off", "&cOFF");
        sendLocalized(player, "admin_bypass_mode", "&6Bypass Mode: {STATE}", Vars.of("STATE", state));
        if (plugin.getNotificationManager() != null) {
            plugin.getNotificationManager().notifyAdmins(
                    "aegis.admin",
                    "admin_notify_bypass",
                    "&6[Admin] &e{PLAYER} &7set bypass mode to {STATE}&7.",
                    Vars.of("PLAYER", player.getName(), "STATE", state)
            );
        }
        if (plugin.audit() != null) {
            plugin.audit().record(AuditCategory.ADMIN_BYPASS, player, null,
                    "Set bypass mode to " + (enabled ? "ENABLED" : "DISABLED"));
        }
        plugin.effects().playConfirm(player);
    }

    private void handleRestores(Player player, String[] args) {
        if (plugin.restoreRequests() == null) {
            sendLocalized(player, "backup_restore_unavailable", "&cRestore requests are unavailable right now.");
            return;
        }
        if (!plugin.restoreRequests().canReview(player)) {
            sendLocalized(player, "backup_restore_staff_denied_perm", "&cYou cannot review restore requests.");
            return;
        }
        if (args.length < 2 || args[1].equalsIgnoreCase("list")) {
            plugin.restoreRequests().sendList(player);
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        if (args.length < 3 || !(action.equals("approve") || action.equals("deny"))) {
            sendLocalized(player, "backup_restore_staff_usage",
                    "&eUsage: &f/agadmin restores &7[list|approve <id>|deny <id>]");
            return;
        }
        if (action.equals("approve")) plugin.restoreRequests().approve(player, args[2]);
        else plugin.restoreRequests().deny(player, args[2]);
    }

    private void handleAudit(Player player) {
        if (!player.hasPermission("aegis.admin.audit")) {
            plugin.msg().send(player, "no_perm");
            return;
        }
        if (plugin.gui().audit() == null) {
            sendLocalized(player, "admin_audit_unavailable", "&cThe audit ledger is unavailable.");
            return;
        }
        plugin.gui().audit().open(player);
    }

    private void handleWand(Player player, String[] args) {
        if (!player.hasPermission("aegis.admin.wand")) {
            plugin.msg().send(player, "no_perm");
            return;
        }

        if (args.length == 1 || (args.length >= 2 && args[1].equalsIgnoreCase("server"))) {
            if (playerHasClaimWand(player)) {
                sendLocalized(player, "admin_wand_already_owned",
                        "&eYou already have an Aegis claim wand or Sentinel's Scepter.");
                return;
            }

            player.getInventory().addItem(createServerWand(player));
            plugin.selection().setPlayerWand(player, "server_claim_wand");
            sendLocalized(player, "admin_wand_received", "&aYou received the Sentinel's Scepter.");
            sendLocalized(player, "admin_wand_usage_hint",
                    "&7Select two corners, then use &b/agadmin claim&7.");
            return;
        }

        if (args.length >= 2 && args[1].equalsIgnoreCase("migration")) {
            if (plugin.gui().migration() != null) {
                plugin.gui().migration().giveMigrationWand(player);
            } else {
                sendLocalized(player, "admin_migration_wand_unavailable", "&cMigration wand is unavailable.");
            }
            return;
        }

        sendLocalized(player, "admin_wand_usage", "&eUsage: /aegisadmin wand <server|migration>");
    }

    private void handleServerClaim(Player player) {
        if (!player.hasPermission("aegis.serverzone.manage") && !player.hasPermission("aegis.admin.manage")) {
            plugin.msg().send(player, "no_perm");
            return;
        }

        if (!plugin.selection().hasSelection(player)) {
            sendLocalized(player, "admin_claim_need_selection",
                    "&cYou need to select two corners first with the Sentinel's Scepter.");
            sendLocalized(player, "admin_claim_get_wand_hint",
                    "&7Use &b/agadmin wand server &7to get it.");
            return;
        }

        plugin.selection().setPlayerWand(player, "server_claim_wand");
        plugin.selection().confirmClaim(player, true);
    }

    private void handleServerManage(Player player) {
        Plot plot = plugin.store().getPlotAt(player.getLocation());
        if (plot == null || !plot.isServerZone()) {
            sendLocalized(player, "admin_manage_need_server_zone",
                    "&cStand inside the server zone you want to manage.");
            return;
        }
        if (!plot.canManage(player, plugin)) {
            player.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&',
                    plugin.gui().tr(player, "server_zone_manage_denied",
                            "&cYou need server-zone manage permission or the Steward role to change these settings.")));
            return;
        }

        plugin.gui().openMain(player);
    }

    private ItemStack createServerWand(Player player) {
        ItemStack rod = new ItemStack(plugin.cfg().getAdminWandMaterial());
        ItemMeta meta = rod.getItemMeta();
        if (meta == null) return rod;

        meta.setDisplayName(plugin.cfg().getAdminWandName());

        List<String> lore = plugin.cfg().getAdminWandLore();
        if (lore == null || lore.isEmpty()) {
            lore = List.of(
                    ChatColor.translateAlternateColorCodes('&',
                            plugin.gui().tr(player, "admin_wand_lore_authority", "&7A tool of absolute authority.")),
                    " ",
                    ChatColor.translateAlternateColorCodes('&',
                            plugin.gui().tr(player, "admin_wand_lore_pos1", "&eRight-Click: &fSelect Pos 1")),
                    ChatColor.translateAlternateColorCodes('&',
                            plugin.gui().tr(player, "admin_wand_lore_pos2", "&eLeft-Click: &fSelect Pos 2")),
                    " ",
                    ChatColor.translateAlternateColorCodes('&',
                            plugin.gui().tr(player, "admin_wand_lore_creates", "&cCreates server zones directly."))
            );
        }
        lore = new ArrayList<>(lore);
        lore.add(" ");
        lore.add(ChatColor.translateAlternateColorCodes('&', plugin.gui().tr(player, "admin_wand_doctor_hint",
                "&bSneak + Right-Click: &fOpen Doctor Tools")));
        meta.setLore(lore);
        meta.addItemFlags(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_ATTRIBUTES);

        meta.getPersistentDataContainer().set(
                SelectionService.SERVER_WAND_KEY,
                PersistentDataType.BYTE,
                (byte) 1
        );

        NamespacedKey idKey = new NamespacedKey(plugin, "wand_id");
        meta.getPersistentDataContainer().set(
                idKey,
                PersistentDataType.STRING,
                UUID.randomUUID().toString()
        );

        rod.setItemMeta(meta);
        return rod;
    }

    private boolean playerHasClaimWand(Player player) {
        for (ItemStack item : player.getInventory().getContents()) {
            if (item == null || !item.hasItemMeta()) continue;
            if (item.getItemMeta().getPersistentDataContainer().has(SelectionService.WAND_KEY, PersistentDataType.BYTE)
                    || item.getItemMeta().getPersistentDataContainer().has(SelectionService.SERVER_WAND_KEY, PersistentDataType.BYTE)) {
                return true;
            }
        }
        return false;
    }

    private void handleMigrate(Player player, String[] args) {
        if (!player.hasPermission("aegis.admin.migrate")) {
            plugin.msg().send(player, "no_perm");
            return;
        }

        if (args.length == 1) {
            if (plugin.gui().migration() != null) {
                plugin.gui().migration().open(player);
            } else {
                sendLocalized(player, "migration_unavailable", "&cMigration wizard is unavailable.");
            }
            return;
        }

        String action = args[1].toLowerCase(Locale.ROOT);
        if (action.equals("storage") || action.equals("backend")) {
            if (plugin.gui().storageMigrate() != null) plugin.gui().storageMigrate().open(player);
            else sendLocalized(player, "storage_migrate_unavailable", "&cStorage migration is unavailable.");
            return;
        }
        if (action.equals("help")) {
            sendLocalized(player, "admin_migrate_help_header", "&6AegisGuard Migration");
            sendLocalized(player, "admin_migrate_help_wizard", "&e/agadmin migrate &7- open claim migration wizard");
            sendLocalized(player, "admin_migrate_help_storage", "&e/agadmin migrate storage &7- YML ↔ SQL storage migrate");
            sendLocalized(player, "admin_migrate_help_list", "&e/agadmin migrate list");
            sendLocalized(player, "admin_migrate_help_preview", "&e/agadmin migrate preview <source> [options]");
            sendLocalized(player, "admin_migrate_help_import", "&e/agadmin migrate import <source> [options]");
            sendLocalized(player, "admin_migrate_help_snapshot", "&e/agadmin snapshot here [reason]");
            sendLocalized(player, "admin_migrate_help_restore", "&e/agadmin restore here confirm");
            return;
        }

        if (action.equals("list")) {
            List<SourcePlugin> available = migrationManager.getAvailableSources();
            if (available.isEmpty()) {
                sendLocalized(player, "admin_migrate_no_sources",
                        "&eNo supported migration sources were detected.");
                return;
            }
            sendLocalized(player, "admin_migrate_sources_header", "&6Detected migration sources:");
            for (SourcePlugin source : available) {
                sendLocalized(player, "admin_migrate_source_line", "&7 - {SOURCE}",
                        Vars.of("SOURCE", source.getDisplayName()));
            }
            return;
        }

        if (args.length < 3) {
            sendLocalized(player, "admin_migrate_usage",
                    "&eUsage: /agadmin migrate <preview|import> <source>");
            return;
        }

        SourcePlugin source = SourcePlugin.fromString(args[2]);
        if (source == null) {
            sendLocalized(player, "admin_migrate_unknown_source",
                    "&cUnknown source. Use griefprevention/gp, griefdefender/gd, lands, or plotsquared/ps.");
            return;
        }

        MigrationOptions options = parseOptions(args, 3);
        if (action.equals("preview")) {
            migrationManager.previewMigration(player, source, options)
                    .whenComplete((result, error) -> plugin.runMain(player, () -> {
                        if (error != null) {
                            sendLocalized(player, "admin_migrate_preview_failed",
                                    "&cMigration preview failed: {ERROR}",
                                    Vars.of("ERROR", safeMessage(error)));
                        } else if (plugin.gui().migration() != null) {
                            plugin.gui().migration().openPreview(player, source, result);
                        }
                    }));
            return;
        }

        if (action.equals("import")) {
            migrationManager.startMigration(player, source, options)
                    .whenComplete((result, error) -> plugin.runMain(player, () -> {
                        if (error != null) {
                            sendLocalized(player, "admin_migrate_failed",
                                    "&cMigration failed: {ERROR}",
                                    Vars.of("ERROR", safeMessage(error)));
                        } else {
                            if (plugin.gui().migration() != null) {
                                plugin.gui().migration().openPreview(player, source, result);
                            }
                            if (plugin.audit() != null) {
                                plugin.audit().record(AuditCategory.MIGRATION, player, source.getDisplayName(),
                                        "Imported claims from " + source.getDisplayName());
                            }
                        }
                    }));
            return;
        }

        sendLocalized(player, "admin_migrate_unknown_action",
                "&eUnknown migrate action. Use list, preview, import, or help.");
    }

    private MigrationOptions parseOptions(String[] args, int startIndex) {
        MigrationOptions options = new MigrationOptions();
        for (int i = startIndex; i < args.length; i++) {
            String arg = args[i];
            if (arg.equalsIgnoreCase("--force")) options.forceOverlap = true;
            else if (arg.equalsIgnoreCase("--no-trusted")) options.importTrusted = false;
            else if (arg.equalsIgnoreCase("--no-flags")) options.importFlags = false;
            else if (arg.toLowerCase(Locale.ROOT).startsWith("--world=")) {
                options.worldFilter = arg.substring("--world=".length());
            }
        }
        return options;
    }

    private void runDoctor(Player player, String[] args) {
        String action = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "report";
        if (action.equals("scan")) {
            sendLocalized(player, "doctor_scan_running", "&bScanning territory consistency...");
            plugin.runSync(() -> {
                DoctorRepairService.ScanResult result = DoctorRepairService.scan(plugin);
                plugin.runMain(player, () -> {
                    sendLocalized(player, "doctor_scan_summary",
                            "&6Doctor scan: &f{PLOTS} &7plots, &e{ISSUES} &7issue(s), &c{CRITICAL} &7critical.",
                            Vars.of("PLOTS", String.valueOf(result.plotsScanned()),
                                    "ISSUES", String.valueOf(result.issues().size()),
                                    "CRITICAL", String.valueOf(result.criticalCount())));
                    result.issues().stream().limit(8).forEach(issue -> sendLocalized(player,
                            "doctor_scan_issue", "&e{SEVERITY} &f{CODE}",
                            Vars.of("SEVERITY", issue.severity().name(), "CODE", issue.code())));
                    if (result.issues().size() > 8) {
                        sendLocalized(player, "doctor_scan_more",
                                "&7Run /agadmin doctor report for all {COUNT} issues.",
                                Vars.of("COUNT", String.valueOf(result.issues().size())));
                    }
                });
            });
            return;
        }
        if (action.equals("repair")) {
            if (!player.hasPermission("aegis.admin.doctor.repair")) {
                sendLocalized(player, "doctor_repair_no_permission", "&cYou cannot run automatic Doctor repairs.");
                return;
            }
            if (args.length < 3 || !args[2].equalsIgnoreCase("confirm")) {
                sendLocalized(player, "doctor_repair_prompt",
                        "&eRun /agadmin doctor scan first, then /agadmin doctor repair confirm.");
                sendLocalized(player, "doctor_repair_scope",
                        "&7Doctor only repairs deterministic state; overlaps and missing worlds are never guessed.");
                return;
            }
            sendLocalized(player, "doctor_repair_running", "&eApplying deterministic Doctor repairs...");
            plugin.runSync(() -> {
                DoctorRepairService.RepairResult result = DoctorRepairService.repair(plugin);
                plugin.runMain(player, () -> {
                    sendLocalized(player, "doctor_repair_complete",
                            "&aDoctor repaired {PLOTS} plot(s); {REMAINING} issue(s) remain.",
                            Vars.of("PLOTS", String.valueOf(result.repairedPlots()),
                                    "REMAINING", String.valueOf(result.after().issues().size())));
                    audit(player, "ran Doctor repair (plots=" + result.repairedPlots() + ", remaining=" + result.after().issues().size() + ")");
                    if (plugin.audit() != null) {
                        plugin.audit().record(AuditCategory.DOCTOR_REPAIR, player, null,
                                "Repaired " + result.repairedPlots() + " plot(s); "
                                        + result.after().issues().size() + " issue(s) remain.");
                    }
                });
            });
            return;
        }

        sendLocalized(player, "doctor_report_running", "&bGenerating Doctor report...");
        plugin.runSync(() -> {
            try {
                Path report = AdminDiagnostics.writeReport(plugin);
                plugin.runMain(player, () -> sendLocalized(player, "doctor_report_saved",
                        "&aDoctor report saved: &f{FILE}", Vars.of("FILE", report.getFileName().toString())));
            } catch (Exception e) {
                plugin.runMain(player, () -> sendLocalized(player, "doctor_report_failed",
                        "&cDoctor report failed: {ERROR}", Vars.of("ERROR", safeMessage(e))));
            }
        });
    }

    private void handleSnapshot(Player player, String[] args) {
        if (!AdminPermissions.canUse(player, "snapshot", args)) {
            plugin.msg().send(player, "no_perm");
            return;
        }
        if (plugin.getSnapshotManager() == null) {
            sendLocalized(player, "snapshots_unavailable", "&cSnapshot system is unavailable.");
            return;
        }

        Plot plot = plugin.store().getPlotAt(player.getLocation());
        if (plot == null) {
            sendLocalized(player, "admin_snapshot_need_plot",
                    "&cStand inside a plot to create a recovery snapshot.");
            return;
        }
        if (!plot.canManage(player, plugin)) {
            sendLocalized(player, "admin_snapshot_no_perm",
                    "&cYou cannot create a recovery snapshot for this plot.");
            return;
        }

        String reason = args.length > 2
                ? String.join(" ", Arrays.copyOfRange(args, 2, args.length))
                : plugin.gui().tr(player, "admin_snapshot_reason_default",
                        "Manual admin recovery snapshot by {PLAYER}",
                        Vars.of("PLAYER", player.getName()));
        ClaimSnapshot snapshot = plugin.getSnapshotManager().createSnapshot(
                plot,
                ClaimSnapshot.SnapshotType.MANUAL,
                reason,
                player.getUniqueId()
        );
        sendLocalized(player, "admin_snapshot_created",
                "&aCreated recovery snapshot: {ID}",
                Vars.of("ID", String.valueOf(snapshot.getSnapshotId())));
    }

    private void handleRestore(Player player, String[] args) {
        if (!AdminPermissions.canUse(player, "restore", args)) {
            plugin.msg().send(player, "no_perm");
            return;
        }
        if (plugin.getSnapshotManager() == null) {
            sendLocalized(player, "snapshots_disabled", "&cSnapshot system is unavailable.");
            return;
        }

        if (args.length >= 4 && "operation".equalsIgnoreCase(args[1])) {
            handleRestoreOperation(player, args[2], args[3]);
            return;
        }

        Plot plot = plugin.store().getPlotAt(player.getLocation());
        if (plot == null) {
            sendLocalized(player, "admin_restore_need_plot", "&cStand inside the plot you want to restore.");
            return;
        }
        if (!plot.canManage(player, plugin)) {
            sendLocalized(player, "admin_restore_no_perm", "&cYou cannot restore this plot.");
            return;
        }

        ClaimSnapshot latest = plugin.getSnapshotManager().getLatestSnapshotForPlot(plot.getPlotId());
        if (latest == null) {
            sendLocalized(player, "admin_restore_none", "&eNo snapshots were found for this plot.");
            return;
        }

        boolean confirmed = false;
        for (String arg : args) {
            if (arg != null && arg.equalsIgnoreCase("confirm")) {
                confirmed = true;
                break;
            }
        }
        EnumSet<RestoreScope> scopes = parseRestoreScopes(args);
        if (!confirmed) {
            plugin.getSnapshotManager().previewAsync(latest.getSnapshotId(), scopes).whenComplete((preview, error) ->
                    plugin.runMain(player, () -> sendRestorePreview(player, latest, preview, error, scopes)));
            return;
        }

        sendLocalized(player, "admin_restore_running", "&b[AegisGuard] &7Restoring latest snapshot...");
        UUID snapshotId = latest.getSnapshotId();
        plugin.getSnapshotManager().restoreAsync(snapshotId, player.getUniqueId(), scopes).whenComplete((result, error) -> {
            plugin.runMain(player, () -> {
                boolean restored = error == null && result != null && result.dataRestored();
                if (restored) {
                    if (result.status() == com.aegisguard.snapshots.SnapshotManager.RestoreStatus.PARTIAL
                            || result.status() == com.aegisguard.snapshots.SnapshotManager.RestoreStatus.BUILD_PARTIALLY_QUEUED
                            || result.status() == com.aegisguard.snapshots.SnapshotManager.RestoreStatus.BUILD_UNAVAILABLE) {
                        sendLocalized(player, "admin_restore_partial",
                                "&6Restore is partial and the plot remains maintenance-locked. Review the operation details.");
                    } else {
                        sendLocalized(player, "admin_restore_success",
                                "&aPlot restored from snapshot &f{ID}",
                                Vars.of("ID", String.valueOf(snapshotId)));
                    }
                } else {
                    sendLocalized(player, "admin_restore_failed",
                            "&cPlot restore failed. Check the logs or doctor report.");
                }
            });
        });
    }

    private void sendRestorePreview(Player player, ClaimSnapshot snapshot, RestorePreview preview,
                                    Throwable error, Set<RestoreScope> scopes) {
        if (error != null || preview == null) {
            sendLocalized(player, "admin_restore_failed", "&cCould not prepare the restore preview.");
            return;
        }
        sendLocalized(player, "admin_restore_prompt",
                "&eLatest snapshot: &f{TYPE} &7| &f{REASON} &7| age &f{AGE}",
                Vars.of("TYPE", snapshot.getType().name(),
                        "REASON", snapshot.getReason() == null || snapshot.getReason().isBlank()
                                ? plugin.gui().tr(player, "admin_restore_no_reason", "No reason recorded")
                                : snapshot.getReason(), "AGE", formatAgeMillis(snapshot.getAgeMillis())));
        player.sendMessage(ChatColor.translateAlternateColorCodes('&',
                "&7Owner: &f" + preview.currentOwnerName() + " &8-> &f" + preview.snapshotOwnerName()
                        + " &7| World: &f" + preview.worldName()
                        + " &7| Bounds: &f" + preview.x1() + "," + preview.z1() + " to "
                        + preview.x2() + "," + preview.z2()));
        player.sendMessage(ChatColor.translateAlternateColorCodes('&',
                "&7Selection: &f" + scopes + " &7| Chunks: &f" + preview.estimatedChunks()
                        + " &7| Build backup: &f" + (preview.buildBackupPresent()
                        ? preview.buildBackupBytes() + " bytes / " + preview.buildBackupFiles() + " file(s)"
                        : "none")));
        player.sendMessage(ChatColor.translateAlternateColorCodes('&',
                "&7Integrity: &f" + preview.buildIntegrity() + " &7| Compatible: &f"
                        + preview.buildCompatible() + " &7| Destination safe: &f"
                        + preview.buildDestinationSafe() + " &7| Format: &f" + preview.buildFormat()
                        + " &7| Integration: &f" + preview.buildIntegration() + " "
                        + preview.buildIntegrationVersion()));
        player.sendMessage(ChatColor.translateAlternateColorCodes('&',
                "&7Build checksum: &f" + preview.buildChecksum()));
        player.sendMessage(ChatColor.translateAlternateColorCodes('&', "&e" + preview.preflightMessage()));
        if (preview.ready()) {
            sendLocalized(player, "admin_restore_confirm_hint",
                    "&cRun &e/agadmin restore here confirm [all|data|build|flags|members|bans|guestpasses|alliance|lockdown|noticeboard|identity] &cto continue.");
        } else {
            sendLocalized(player, "admin_restore_blocked",
                    "&cThe selected restore cannot be confirmed until preflight passes. "
                            + "Use a data-only scope if the build backup is unavailable.");
        }
    }

    private EnumSet<RestoreScope> parseRestoreScopes(String[] args) {
        EnumSet<RestoreScope> scopes = EnumSet.noneOf(RestoreScope.class);
        for (String raw : args) {
            if (raw == null) continue;
            for (String token : raw.toLowerCase(Locale.ROOT).split(",")) {
                switch (token) {
                    case "all", "full" -> scopes.addAll(EnumSet.of(RestoreScope.FULL_DATA, RestoreScope.BUILD));
                    case "data" -> scopes.add(RestoreScope.FULL_DATA);
                    case "build", "builds" -> scopes.add(RestoreScope.BUILD);
                    case "flags" -> scopes.add(RestoreScope.FLAGS);
                    case "members", "roles" -> scopes.add(RestoreScope.MEMBERS_AND_ROLES);
                    case "bans" -> scopes.add(RestoreScope.BANS);
                    case "guestpasses", "passes" -> scopes.add(RestoreScope.GUEST_PASSES);
                    case "alliance" -> scopes.add(RestoreScope.ALLIANCE_ACCESS);
                    case "lockdown" -> scopes.add(RestoreScope.LOCKDOWN);
                    case "noticeboard", "notices" -> scopes.add(RestoreScope.NOTICEBOARD);
                    case "identity", "bounds", "settings" -> scopes.add(RestoreScope.IDENTITY_AND_BOUNDS);
                    case "plotsettings", "travel", "cosmetics" -> scopes.add(RestoreScope.PLOT_SETTINGS);
                    case "economy", "market", "rentals" -> scopes.add(RestoreScope.ECONOMY);
                    case "progression", "horizons" -> scopes.add(RestoreScope.PROGRESSION);
                    case "social", "likes" -> scopes.add(RestoreScope.SOCIAL);
                    case "zones", "stalls" -> scopes.add(RestoreScope.ZONES_AND_STALLS);
                    default -> { }
                }
            }
        }
        return scopes.isEmpty() ? EnumSet.of(RestoreScope.FULL_DATA, RestoreScope.BUILD) : scopes;
    }

    private void handleRestoreOperation(Player player, String operationRaw, String action) {
        UUID operationId;
        try {
            operationId = UUID.fromString(operationRaw);
        } catch (IllegalArgumentException error) {
            sendLocalized(player, "admin_restore_invalid_id", "&cInvalid restore operation ID.");
            return;
        }
        RestoreOperation operation = plugin.getSnapshotManager().getRestoreOperation(operationId);
        if (operation == null) {
            sendLocalized(player, "admin_restore_not_found", "&cRestore operation not found.");
            return;
        }
        if ("release".equalsIgnoreCase(action)) {
            plugin.getSnapshotManager().releaseRestoreLockAsync(operationId).whenComplete((released, error) ->
                    plugin.runMain(player, () -> sendLocalized(player,
                            error == null && Boolean.TRUE.equals(released)
                                    ? "admin_restore_released" : "admin_restore_not_released",
                            error == null && Boolean.TRUE.equals(released)
                                    ? "&aMaintenance lock durably released after staff review."
                                    : "&cThat operation could not be durably released.")));
            return;
        }
        if ("retry".equalsIgnoreCase(action)) {
            sendLocalized(player, "admin_restore_retrying",
                    "&bRetrying restore operation as a new transaction...");
            plugin.getSnapshotManager().retryRestore(operationId, player.getUniqueId()).whenComplete((result, error) ->
                    plugin.runMain(player, () -> {
                        if (error == null && result != null && result.complete()) {
                            sendLocalized(player, "admin_restore_retry_done", "&aRestore retry completed.");
                        } else {
                            sendLocalized(player, "admin_restore_retry_review",
                                    "&6Restore retry needs review: &f{DETAIL}",
                                    Vars.of("DETAIL", result == null ? safeMessage(error) : result.detail()));
                        }
                    }));
            return;
        }
        sendLocalized(player, "admin_restore_use_hint", "&eUse retry or release.");
    }

    /**
     * /agadmin network — registry + pending-arrival status for the shared-DB
     * BungeeCord network. Reports cleanly when networking is disabled.
     */
    private void handleNetwork(CommandSender sender, String[] args) {
        if (!AdminPermissions.canUse(sender, "network", args)) {
            if (sender instanceof Player p) plugin.msg().send(p, "no_perm");
            return;
        }
        var net = plugin.network();
        if (net == null || !net.isNetworked()) {
            sendLocalized(sender, "admin_network_offline",
                    "&7Network: &coffline&7. Enable &fnetwork.enabled&7 with a shared MySQL/MariaDB backend.");
            return;
        }

        String sub = args.length > 1 ? args[1].toLowerCase(java.util.Locale.ROOT) : "";
        if ("find".equals(sub)) { handleNetworkFind(sender, args); return; }
        if ("broadcast".equals(sub) || "bc".equals(sub)) { handleNetworkBroadcast(sender, args); return; }

        plugin.runGlobalAsync(() -> {
            net.refreshServers();
            var servers = net.servers();
            int arrivals = net.store().countPendingArrivals();
            long offlineAfter = net.offlineAfterMillis();
            plugin.runMainGlobal(() -> {
                sendLocalized(sender, "admin_network_header",
                        "&6Network &8— &f{SERVER} &7(&f{LABEL}&7)",
                        Vars.of("SERVER", String.valueOf(net.serverName()),
                                "LABEL", String.valueOf(net.displayName())));
                if (servers.isEmpty()) {
                    sendLocalized(sender, "admin_network_empty", "&7No servers registered yet.");
                } else {
                    for (var srv : servers) {
                        boolean online = srv.isOnlineAt(net.networkNow(), offlineAfter);
                        boolean self = net.serverName() != null && net.serverName().equalsIgnoreCase(srv.serverName());
                        sendLocalized(sender, "admin_network_entry",
                                "{STATE} &f{SERVER} &8(&7{PLAYERS} online, v{VERSION}{SELF}&8)",
                                Vars.of(
                                        "STATE", online ? "&a●" : "&7○",
                                        "SERVER", srv.label(),
                                        "PLAYERS", String.valueOf(srv.onlinePlayers()),
                                        "VERSION", srv.pluginVersion() == null ? "?" : srv.pluginVersion(),
                                        "SELF", self ? ", you" : ""));
                        String rules = srv.worldRules();
                        if (rules != null && !rules.isBlank()) {
                            sendLocalized(sender, "admin_network_server_rules",
                                    "   &7World rules: &f{RULES}",
                                    Vars.of("RULES", rules));
                        }
                    }
                }
                sendLocalized(sender, "admin_network_arrivals",
                        "&7Pending arrivals: &f{COUNT}&7 — relayed chat channels: alliance/group/staff.",
                        Vars.of("COUNT", String.valueOf(arrivals)));
                var chat = plugin.networkChat();
                if (chat != null) {
                    long lag = chat.busLag();
                    if (lag > 0) {
                        sendLocalized(sender, "admin_network_bus_lag",
                                "&eEvent bus lag: &f{LAG} &7events behind — a rising value means this backend is losing ground.",
                                Vars.of("LAG", String.valueOf(lag)));
                    }
                }
                var store = net.store();
                if (store != null && store.consecutiveFailures() > 0) {
                    sendLocalized(sender, "admin_network_store_degraded",
                            "&cStore degraded &8— &7{FAILS} consecutive SQL failures (last: &f{PHASE}&7 at &f{TIME}&7).",
                            Vars.of("FAILS", String.valueOf(store.consecutiveFailures()),
                                    "PHASE", store.lastFailurePhase() == null ? "?" : store.lastFailurePhase(),
                                    "TIME", new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT)
                                            .format(new java.util.Date(store.lastFailureAt()))));
                }
            });
        });
    }

    /**
     * /agadmin network find <player> — which backend hosts (or last hosted) a
     * player, via the {@code last_server} field in their shared data row.
     */
    private void handleNetworkFind(CommandSender sender, String[] args) {
        var net = plugin.network();
        if (args.length < 3 || args[2].isBlank()) {
            sendLocalized(sender, "admin_network_find_usage",
                    "&eUsage: /agadmin network find <player>");
            return;
        }
        String name = args[2];
        plugin.runGlobalAsync(() -> {
            org.bukkit.OfflinePlayer target = org.bukkit.Bukkit.getOfflinePlayer(name);
            java.util.UUID foundId = target == null ? null : target.getUniqueId();
            String blob = null;
            try {
                blob = foundId == null ? null : net.store().loadPlayerData(foundId);
            } catch (java.sql.SQLException ignored) { }
            String lastServer = blob == null || plugin.networkPlayerData() == null
                    ? null : plugin.networkPlayerData().readField(blob, "last_server");
            plugin.runMainGlobal(() -> {
                if (lastServer == null || lastServer.isBlank()) {
                    sendLocalized(sender, "admin_network_find_unknown",
                            "&cNo record of &f{PLAYER}&c on this network.",
                            Vars.of("PLAYER", name));
                    return;
                }
                boolean online = net.isServerOnline(lastServer);
                sendLocalized(sender, "admin_network_find_result",
                        "&7{PLAYER} &7last seen on &f{SERVER} &7({STATE}&7)",
                        Vars.of("PLAYER", name, "SERVER", lastServer,
                                "STATE", online ? "&aonline" : "&coffline"));
            });
        });
    }

    /** /agadmin network broadcast <message> — every backend, every player.
     *  Accepts the dedicated aegis.admin.network.broadcast node or the older
     *  aegis.admin.broadcast grant (both resolve via AdminPermissions). */
    private void handleNetworkBroadcast(CommandSender sender, String[] args) {
        if (sender instanceof Player p
                && !AdminPermissions.canUse(p, "network",
                        new String[]{"network", "broadcast"}) && !plugin.isAdmin(p)) {
            plugin.msg().send(p, "no_perm");
            return;
        }
        if (args.length < 3) {
            sendLocalized(sender, "admin_network_broadcast_usage",
                    "&eUsage: /agadmin network broadcast <message>");
            return;
        }
        String message = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length));
        var chat = plugin.networkChat();
        if (chat == null || !chat.broadcast(sender.getName(), message)) {
            sendLocalized(sender, "admin_network_broadcast_fail",
                    "&cCould not publish the broadcast — is networking live?");
            return;
        }
        sendLocalized(sender, "admin_network_broadcast_sent", "&aBroadcast sent to the network.");
        if (plugin.audit() != null) {
            String snippet = message.length() > 80 ? message.substring(0, 80) + "…" : message;
            if (sender instanceof Player p) {
                plugin.audit().record(AuditCategory.NETWORK_BROADCAST, p, null,
                        "network broadcast: " + snippet);
            } else {
                plugin.audit().record(AuditCategory.NETWORK_BROADCAST, null,
                        sender.getName(), null, "network broadcast: " + snippet);
            }
        }
    }

    private void sendAdminHelp(Player player) {
        sendLocalized(player, "admin_help_header", "&6AegisGuard Staff Commands");
        sendLocalized(player, "admin_help_menu", "&e/agadmin &7| &e/agadmin menu &8- Staff Command Center");
        sendLocalized(player, "admin_help_doctor", "&e/agadmin doctor [scan|report|repair confirm] &8- Territory Doctor");
        sendLocalized(player, "admin_help_health", "&e/agadmin health &8- Quick health check");
        sendLocalized(player, "admin_help_migrate", "&e/agadmin migrate &8- Claim migration wizard");
        sendLocalized(player, "admin_help_migrate_storage", "&e/agadmin migrate storage &8- YML ↔ SQL storage");
        sendLocalized(player, "admin_help_snapshot", "&e/agadmin snapshot here [reason] &8- Manual recovery snapshot");
        sendLocalized(player, "admin_help_restore", "&e/agadmin restore here [confirm] [scope] &8- Preview/restore latest snapshot");
        sendLocalized(player, "admin_help_restores", "&e/agadmin restores [approve|deny <id>] &8- Owner restore requests");
        sendLocalized(player, "admin_help_audit", "&e/agadmin audit &8- Staff Audit Ledger");
        sendLocalized(player, "admin_help_rentals", "&e/agadmin rentals <cancel|retry-settlements> ...");
        sendLocalized(player, "admin_help_bypass", "&e/agadmin bypass &8- Toggle personal protection bypass");
        sendLocalized(player, "admin_help_reload", "&e/agadmin reload &8- Reload AegisGuard");
        sendLocalized(player, "admin_help_discord", "&e/agadmin discord <link|unlink|whois> &8- Discord account links");
        sendLocalized(player, "admin_help_transition",
                "&e/agadmin transition &8- upgrade status for {VERSION}",
                Vars.of("VERSION", pluginVersion()));
        sendLocalized(player, "admin_help_season", "&e/agadmin season &8- Staff season featured plots and routes");
        sendLocalized(player, "admin_help_skill", "&e/agadmin skill fly <player> [seconds] &8- Temporary flight skill");
        sendLocalized(player, "admin_help_staffchat", "&e/agadmin staffchat &8- Toggle staff radio");
        sendLocalized(player, "admin_help_plots", "&e/agadmin plots <player> &8- Browse a player's plots");
        sendLocalized(player, "admin_help_inspect", "&e/agadmin inspect [player] &8- Inspect a claim in detail");
        sendLocalized(player, "admin_help_setowner", "&e/agadmin setowner <player> &8- Reassign this claim (disputes)");
        sendLocalized(player, "admin_help_heir", "&e/agadmin heir <player|clear> &8- Set/clear this claim's heir");
        sendLocalized(player, "admin_help_network", "&e/agadmin network [find <p>|broadcast <msg>] &8- Cross-server (BungeeCord)");
        sendLocalized(player, "admin_help_more", "&7Also: wand, claim, manage, convert, blocks, merge, discover, activity");
    }

    private static boolean isTransitionSubcommand(String sub) {
        return sub != null && (sub.equalsIgnoreCase("transition")
                || sub.equalsIgnoreCase("upgrade")
                || sub.equalsIgnoreCase("v130")
                || sub.equalsIgnoreCase("v140"));
    }

    private void handleTransition(CommandSender sender) {
        int schema = plugin.getConfig().getInt("config_schema", plugin.getConfig().getInt("config-version", 0));
        int target = ConfigMigrationService.CURRENT_SCHEMA;
        sendLocalized(sender, "admin_transition_schema",
                "&7Config schema: &f{CURRENT} &7/ {VERSION} target &f{TARGET}.",
                Vars.of("CURRENT", String.valueOf(schema),
                        "TARGET", String.valueOf(target),
                        "VERSION", pluginVersion()));
        sendLocalized(sender, "admin_transition_plots",
                "&7Plots load as-is. Claim records are not rewritten.");

        if (schema >= target) {
            sendLocalized(sender, "admin_transition_already",
                    "&aAlready on {VERSION}; nothing to convert.",
                    Vars.of("VERSION", pluginVersion()));
            sendLocalized(sender, "admin_transition_doctor_optional",
                    "&7Doctor is optional. Use &e/agadmin doctor scan &7only if something looks wrong.");
            return;
        }

        plugin.reloadAegisGuard(true);
        int after = plugin.getConfig().getInt("config_schema", plugin.getConfig().getInt("config-version", 0));
        sendLocalized(sender, "admin_transition_ran",
                "&aConfig and language merge re-ran. Schema is now &f{SCHEMA}&a.",
                Vars.of("SCHEMA", String.valueOf(after)));

        ConfigMigrationService migration = plugin.configMigration();
        File backup = migration == null ? null : migration.backup();
        File report = migration == null ? null : migration.lastReport();
        sendLocalized(sender, "admin_transition_backup",
                "&7Config backup: &f{PATH}",
                Vars.of("PATH", backup != null ? backup.getAbsolutePath() : "none"));
        sendLocalized(sender, "admin_transition_report",
                "&7Migration report: &f{PATH}",
                Vars.of("PATH", report != null ? report.getAbsolutePath()
                        : "plugins/AegisGuard/reports/config-migration-*.txt"));
        sendLocalized(sender, "admin_transition_doctor_optional",
                "&7Doctor is optional. Use &e/agadmin doctor scan &7only if something looks wrong.");
    }

    private static String formatAgeMillis(long ageMillis) {
        long seconds = Math.max(0L, ageMillis / 1000L);
        if (seconds < 60) return seconds + "s";
        long minutes = seconds / 60L;
        if (minutes < 60) return minutes + "m";
        long hours = minutes / 60L;
        if (hours < 48) return hours + "h";
        return (hours / 24L) + "d";
    }

    private void handleConvert(Player player, String[] args) {
        var convertGui = plugin.gui().convertToServer();
        if (!convertGui.hasConvertPermission(player)) {
            plugin.msg().send(player, "no_perm");
            return;
        }
        // Default path: open Staff convert GUI (type picker + confirm).
        if (args.length < 2 || !args[1].equalsIgnoreCase("confirm")) {
            convertGui.openFromStanding(player);
            return;
        }

        Plot plot = plugin.store().getPlotAt(player.getLocation());
        if (plot == null) {
            sendLocalized(player, "convert_blocker_no_plot",
                    "&cStand inside the player plot you want to convert.");
            return;
        }
        if (!convertGui.executeConvert(player, plot, com.aegisguard.gui.ConvertToServerGUI.ConvertTarget.PLAIN)) {
            return;
        }
        audit(player, "converted plot " + plot.getPlotId() + " into a server zone via /agadmin convert confirm");
    }

    private void handleAdminPlots(Player player, String[] args) {
        if (!AdminPermissions.canUse(player, "plots", args)) {
            plugin.msg().send(player, "no_perm");
            return;
        }
        if (args.length < 2) {
            sendLocalized(player, "admin_plots_usage",
                    "&eUsage: /agadmin plots <player>");
            return;
        }
        com.aegisguard.util.OfflinePlayers.resolve(plugin, player, args[1], target -> {
            if (target == null) {
                sendLocalized(player, "player_not_found", "&cPlayer not found.");
                return;
            }
            UUID targetId = target.getUniqueId();
            String targetName = target.getName() == null ? args[1] : target.getName();
            boolean any = plugin.store().getAllPlots().stream()
                    .anyMatch(p -> p != null && targetId.equals(p.getOwner()));
            if (!any) {
                sendLocalized(player, "admin_plots_none",
                        "&e{PLAYER} has no plots.",
                        Vars.of("PLAYER", targetName));
                return;
            }
            plugin.gui().plotList().openFor(player, targetId, targetName, 0);
        });
    }

    /**
     * /agadmin inspect           -> detail card for the claim the admin is standing in.
     * /agadmin inspect <player>  -> owner-resolved detail (single plot opens directly,
     *                             otherwise falls back to the filtered registry).
     */
    /**
     * /agadmin setowner <player> — dispute tool: reassign the claim the staff
     * member is standing in to another player. Settles tenants and listings
     * first so a rented/sold plot never changes hands mid-contract. Server
     * zones cannot be reassigned this way.
     */
    private void handleAdminSetOwner(Player player, String[] args) {
        if (!player.hasPermission("aegis.admin.manage")) {
            plugin.msg().send(player, "no_perm");
            return;
        }
        if (args.length < 2) {
            sendLocalized(player, "admin_setowner_usage", "&eUsage: /agadmin setowner <new owner>");
            return;
        }
        Plot plot = plugin.store().getPlotAt(player.getLocation());
        if (plot == null) {
            sendLocalized(player, "admin_inspect_none", "&cNot standing in a claim.");
            return;
        }
        if (plot.isServerZone()) {
            sendLocalized(player, "admin_setowner_server_zone",
                    "&cServer zones have no owner to reassign.");
            return;
        }
        com.aegisguard.util.OfflinePlayers.resolve(plugin, player, args[1], target -> {
            if (target == null) {
                sendLocalized(player, "player_not_found", "&cPlayer not found.");
                return;
            }
            if (target.getUniqueId().equals(plot.getOwner())) {
                sendLocalized(player, "admin_setowner_same",
                        "&eThat player already owns this plot.");
                return;
            }
            UUID previous = plot.getOwner();
            String previousName = plot.getOwnerName() == null
                    ? String.valueOf(previous) : plot.getOwnerName();
            String newName = target.getName() == null
                    ? target.getUniqueId().toString() : target.getName();

            com.aegisguard.territory.PlotEscrow escrow = plugin.plotEscrow();
            if (escrow == null || escrow.settleBeforeOwnershipChange(plot, player.getUniqueId(),
                    "Auction ended by staff reassignment")
                    == com.aegisguard.territory.PlotEscrow.Result.BUSY) {
                sendLocalized(player, "auction_state_busy",
                        "&eThat auction is busy right now; try again in a moment.");
                return;
            }
            // snapshots.auto_snapshot.before_destructive_staff — ownership
            // reassignment wipes roles/renters (#188).
            if (plugin.getSnapshotManager() != null
                    && plugin.getConfig().getBoolean("snapshots.auto_snapshot.before_destructive_staff", true)) {
                com.aegisguard.util.Safe.run(() -> plugin.getSnapshotManager().createSnapshot(plot,
                                com.aegisguard.snapshots.ClaimSnapshot.SnapshotType.PRE_DESTRUCTIVE,
                                "Before staff owner reassignment by " + player.getName(), player.getUniqueId()),
                        "AdminCommand.preOwnerSnapshot");
            }
            plot.setForSale(false, 0);
            plot.setForRent(false, 0);
            plot.clearRenter();
            plugin.territoryLife().clearOffer(plot.getPlotId());
            plugin.store().changePlotOwner(plot, target.getUniqueId(), newName);
            plugin.store().savePlot(plot);
            if (plugin.territoryLife() != null) {
                // The refund-payer migration reads this handoff evidence (#212).
                plugin.territoryLife().logKey(plot.getPlotId(), player.getUniqueId(),
                        "OWNERSHIP_TRANSFER_SETTLE",
                        "activity_detail_transfer_settle",
                        "Staff reassigned ownership from " + previousName + " to " + newName + ".",
                        Vars.of());
            }
            if (plugin.getMapHooks() != null) plugin.getMapHooks().reload();
            audit(player, "reassigned plot " + plot.getPlotId() + " from " + previousName + " to " + newName);
            sendLocalized(player, "admin_setowner_done",
                    "&aReassigned plot ownership from &f{OLD}&a to &f{NEW}&a.",
                    Vars.of("OLD", previousName, "NEW", newName));
        });
    }

    /**
     * /agadmin heir <player|clear> — dispute tool: set or clear the named heir
     * on the claim the staff member is standing in.
     */
    private void handleAdminHeir(Player player, String[] args) {
        if (!player.hasPermission("aegis.admin.manage")) {
            plugin.msg().send(player, "no_perm");
            return;
        }
        if (args.length < 2) {
            sendLocalized(player, "admin_heir_usage", "&eUsage: /agadmin heir <player|clear>");
            return;
        }
        Plot plot = plugin.store().getPlotAt(player.getLocation());
        if (plot == null) {
            sendLocalized(player, "admin_inspect_none", "&cNot standing in a claim.");
            return;
        }
        if (args[1].equalsIgnoreCase("clear") || args[1].equalsIgnoreCase("none")) {
            if (plot.getHeir() == null) {
                sendLocalized(player, "admin_heir_none_set",
                        "&eThis plot has no heir to clear.");
                return;
            }
            plot.setHeir(null);
            plugin.store().savePlot(plot);
            audit(player, "cleared the heir on plot " + plot.getPlotId());
            sendLocalized(player, "admin_heir_cleared", "&aCleared the plot's heir.");
            return;
        }
        com.aegisguard.util.OfflinePlayers.resolve(plugin, player, args[1], target -> {
            if (target == null) {
                sendLocalized(player, "player_not_found", "&cPlayer not found.");
                return;
            }
            if (target.getUniqueId().equals(plot.getOwner())) {
                sendLocalized(player, "admin_heir_owner",
                        "&eThe plot owner cannot also be the heir.");
                return;
            }
            plot.setHeir(target.getUniqueId());
            plugin.store().savePlot(plot);
            String heirName = target.getName() == null ? args[1] : target.getName();
            audit(player, "set heir of plot " + plot.getPlotId() + " to " + heirName);
            sendLocalized(player, "admin_heir_set",
                    "&aSet the plot's heir to &f{PLAYER}&a.",
                    Vars.of("PLAYER", heirName));
        });
    }

    private void handleAdminInspect(Player player, String[] args) {
        if (!AdminPermissions.canUse(player, "inspect", args)) {
            plugin.msg().send(player, "no_perm");
            return;
        }
        if (args.length < 2) {
            Plot plot = plugin.store().getPlotAt(player.getLocation());
            if (plot == null) {
                sendLocalized(player, "admin_inspect_none", "&cNot standing in a claim.");
                return;
            }
            plugin.gui().adminInspect().open(player, plot);
            return;
        }

        com.aegisguard.util.OfflinePlayers.resolve(plugin, player, args[1], target -> {
            if (target == null) {
                sendLocalized(player, "player_not_found", "&cPlayer not found.");
                return;
            }
            UUID targetId = target.getUniqueId();
            String targetName = target.getName() == null ? args[1] : target.getName();

            // Store scan is heavy on big servers — resolve async, build GUI on the player's thread.
            plugin.runGlobalAsync(() -> {
                java.util.List<Plot> owned = new java.util.ArrayList<>();
                try {
                    for (Plot p : plugin.store().getAllPlots()) {
                        if (p != null && targetId.equals(p.getOwner())) owned.add(p);
                    }
                } catch (Exception t) {
                    log.warn("log_admincmd_inspect_scan_failed", "inspect plot scan failed: {ERROR}", t);
                }
                plugin.runMain(player, () -> {
                    if (owned.isEmpty()) {
                        sendLocalized(player, "admin_plots_none",
                                "&e{PLAYER} has no plots.",
                                Vars.of("PLAYER", targetName));
                        return;
                    }
                    if (owned.size() == 1) {
                        plugin.gui().adminInspect().open(player, owned.get(0));
                    } else {
                        plugin.gui().plotList().openFor(player, targetId, targetName, 0);
                    }
                });
            });
        });
    }

    private void handleBlocks(Player player, String[] args) {
        if (args.length < 3) {
            sendLocalized(player, "admin_blocks_usage",
                    "&eUsage: /agadmin blocks <get|add|remove|set> <player> [amount] [reason]");
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        boolean viewOnly = action.equals("get");
        String permission = viewOnly ? "aegis.admin.blocks.view" : "aegis.admin.blocks.manage";
        if (!player.hasPermission(permission)) {
            plugin.msg().send(player, "no_perm");
            return;
        }

        com.aegisguard.util.OfflinePlayers.resolve(plugin, player, args[2], target -> {
            if (target == null) {
                sendLocalized(player, "player_not_found", "&cPlayer not found.");
                return;
            }
            UUID targetId = target.getUniqueId();
            String targetName = target.getName() == null ? args[2] : target.getName();
            if (viewOnly) {
                sendLocalized(player, "admin_blocks_view",
                        "&6{PLAYER} &7ClaimBlocks: total={TOTAL}, used={USED}, available={AVAILABLE}",
                        Vars.of(
                                "PLAYER", targetName,
                                "TOTAL", String.valueOf(plugin.claimBlocks().getTotalBlocks(targetId)),
                                "USED", String.valueOf(plugin.claimBlocks().getUsedBlocks(targetId)),
                                "AVAILABLE", String.valueOf(plugin.claimBlocks().getAvailableBlocks(targetId))
                        ));
                return;
            }
            if (!List.of("add", "remove", "set").contains(action) || args.length < 4) {
                sendLocalized(player, "admin_blocks_usage_mutate",
                        "&eUsage: /agadmin blocks <add|remove|set> <player> <amount> [reason]");
                return;
            }

            long amount;
            try {
                amount = Long.parseLong(args[3]);
            } catch (NumberFormatException ignored) {
                sendLocalized(player, "admin_blocks_amount_invalid", "&cAmount must be a whole number.");
                return;
            }
            long maximum = Math.max(1L, plugin.getConfig().getLong("admin.max_claimblock_adjustment", 1_000_000_000L));
            if (amount < 0L || amount > maximum) {
                sendLocalized(player, "admin_blocks_amount_range",
                        "&cAmount must be between 0 and {MAX}.",
                        Vars.of("MAX", String.valueOf(maximum)));
                return;
            }

            long newBalance = switch (action) {
                case "add" -> plugin.claimBlocks().adjustAvailableBlocks(targetId, amount);
                case "remove" -> plugin.claimBlocks().adjustAvailableBlocks(targetId, -amount);
                default -> plugin.claimBlocks().setAvailableBlocks(targetId, amount);
            };
            String reason = args.length > 4
                    ? String.join(" ", Arrays.copyOfRange(args, 4, args.length))
                    : plugin.gui().tr(player, "admin_blocks_reason_default", "No reason supplied");
            audit(player, action + " ClaimBlocks for " + targetName + " by " + amount + " (available=" + newBalance + ", reason=" + reason + ")");
            if (plugin.audit() != null) {
                plugin.audit().record(AuditCategory.CLAIM_BLOCK_ADJUST, player, targetName,
                        action + " ClaimBlocks by " + amount + " (available=" + newBalance + ", reason=" + reason + ")");
            }
            sendLocalized(player, "admin_blocks_updated",
                    "&aUpdated {PLAYER} to {AMOUNT} available ClaimBlocks.",
                    Vars.of("PLAYER", targetName, "AMOUNT", String.valueOf(newBalance)));
        });
    }

    private void handleServerMerge(Player player, String[] args) {
        if (!player.hasPermission("aegis.admin.merge") && !player.hasPermission("aegis.serverzone.manage")) {
            plugin.msg().send(player, "no_perm");
            return;
        }
        if (args.length < 3 || !args[2].equalsIgnoreCase("confirm")) {
            sendLocalized(player, "admin_merge_usage",
                    "&eUsage: /agadmin merge <north|south|east|west> confirm");
            return;
        }
        String direction = args[1].toLowerCase(Locale.ROOT);
        if (!List.of("north", "south", "east", "west").contains(direction)) {
            sendLocalized(player, "admin_merge_bad_direction",
                    "&cDirection must be north, south, east, or west.");
            return;
        }
        Plot current = plugin.store().getPlotAt(player.getLocation());
        if (current == null || !current.isServerZone()) {
            sendLocalized(player, "admin_merge_need_server_zone",
                    "&cStand inside the server zone that should remain after the merge.");
            return;
        }

        Plot adjacent = findMergeCandidate(current, direction);
        if (adjacent == null) {
            sendLocalized(player, "admin_merge_no_adjacent",
                    "&cNo perfectly aligned adjacent server zone exists in that direction.");
            return;
        }
        if (current.hasActiveRental() || adjacent.hasActiveRental() || current.isForSale() || adjacent.isForSale()
                || current.isForAuction() || adjacent.isForAuction()) {
            sendLocalized(player, "admin_merge_market_blocker",
                    "&cMarket or rental state must be cleared before merging server zones.");
            return;
        }

        int oldX1 = current.getX1(), oldZ1 = current.getZ1(), oldX2 = current.getX2(), oldZ2 = current.getZ2();
        List<Zone> transferredZones = new ArrayList<>(adjacent.getZones());
        // TradeStalls and beacons are physical assets — they carry to the
        // surviving zone instead of dying with the absorbed one (#209, #112).
        com.aegisguard.claim.MergeCarry carry =
                com.aegisguard.claim.MergeCarry.capture(plugin, adjacent, current);
        if (plugin.snapshots() != null) {
            plugin.snapshots().createSnapshot(current, ClaimSnapshot.SnapshotType.PRE_MERGE,
                    "Before server-zone merge by " + player.getName(), player.getUniqueId());
            plugin.snapshots().createSnapshot(adjacent, ClaimSnapshot.SnapshotType.PRE_MERGE,
                    "Before merge into " + current.getPlotId(), player.getUniqueId());
        }
        try {
            int x1 = Math.min(current.getX1(), adjacent.getX1());
            int z1 = Math.min(current.getZ1(), adjacent.getZ1());
            int x2 = Math.max(current.getX2(), adjacent.getX2());
            int z2 = Math.max(current.getZ2(), adjacent.getZ2());
            adjacent.getZones().clear();
            current.getZones().addAll(transferredZones);
            carry.apply();
            // Deletion may hop to the global region on Folia; commit or roll
            // back where the removal actually lands (#127 review).
            plugin.plotDeletion().delete(adjacent,
                    com.aegisguard.territory.PlotDeletionService.DeletionReason.MERGE,
                    player.getUniqueId(), result -> {
                        try {
                            if (!result.removed()) {
                                throw new IllegalStateException("removePlot failed", result.error());
                            }
                            plugin.store().updatePlotBounds(current, x1, z1, x2, z2);
                            plugin.store().savePlot(current);
                            if (plugin.beacons() != null) {
                                // beacons.yml is a whole-file write — keep it off the region thread (#126).
                                if (plugin.scheduler() != null) plugin.scheduler().runAsync(() -> plugin.beacons().save());
                                else plugin.beacons().save();
                            }
                            if (plugin.getMapHooks() != null) plugin.getMapHooks().reload();
                            plugin.territoryLife().logKey(current.getPlotId(), player.getUniqueId(), "SERVER_ZONE_MERGE",
                                    "activity_detail_server_zone_merge",
                                    "Merged adjacent server zone " + adjacent.getPlotId() + ".",
                                    Vars.of("PLOT", String.valueOf(adjacent.getPlotId())));
                            audit(player, "merged server zone " + adjacent.getPlotId() + " into " + current.getPlotId());
                            plugin.scheduler().runEntity(player, () -> sendLocalized(player, "admin_merge_success",
                                    "&aServer zones merged. Recovery snapshots were created."), null);
                        } catch (Exception error) {
                            current.getZones().removeAll(transferredZones);
                            adjacent.getZones().addAll(transferredZones);
                            carry.rollback();
                            plugin.store().updatePlotBounds(current, oldX1, oldZ1, oldX2, oldZ2);
                            plugin.store().addPlot(adjacent);
                            plugin.store().savePlot(adjacent);
                            plugin.scheduler().runEntity(player, () -> sendLocalized(player, "admin_merge_failed",
                                    "&cMerge failed and was rolled back: {ERROR}",
                                    Vars.of("ERROR", safeMessage(error))), null);
                        }
                    });
        } catch (Exception error) {
            current.getZones().removeAll(transferredZones);
            adjacent.getZones().addAll(transferredZones);
            carry.rollback();
            plugin.store().updatePlotBounds(current, oldX1, oldZ1, oldX2, oldZ2);
            plugin.store().addPlot(adjacent);
            plugin.store().savePlot(adjacent);
            sendLocalized(player, "admin_merge_failed",
                    "&cMerge failed and was rolled back: {ERROR}",
                    Vars.of("ERROR", safeMessage(error)));
        }
    }

    private Plot findMergeCandidate(Plot current, String direction) {
        return plugin.store().getAllPlots().stream()
                .filter(candidate -> candidate != null && candidate.isServerZone())
                .filter(candidate -> !candidate.getPlotId().equals(current.getPlotId()))
                .filter(candidate -> candidate.getWorld().equalsIgnoreCase(current.getWorld()))
                .filter(candidate -> switch (direction) {
                    case "north" -> candidate.getZ2() + 1 == current.getZ1()
                            && candidate.getX1() == current.getX1() && candidate.getX2() == current.getX2();
                    case "south" -> current.getZ2() + 1 == candidate.getZ1()
                            && candidate.getX1() == current.getX1() && candidate.getX2() == current.getX2();
                    case "east" -> current.getX2() + 1 == candidate.getX1()
                            && candidate.getZ1() == current.getZ1() && candidate.getZ2() == current.getZ2();
                    case "west" -> candidate.getX2() + 1 == current.getX1()
                            && candidate.getZ1() == current.getZ1() && candidate.getZ2() == current.getZ2();
                    default -> false;
                })
                .findFirst()
                .orElse(null);
    }

    private void handleAdminRentals(Player player, String[] args) {
        if (!player.hasPermission("aegis.admin.rentals")) {
            plugin.msg().send(player, "no_perm");
            return;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("retry-settlements")) {
            int settled = plugin.territoryLife().retrySettlements();
            sendLocalized(player, "admin_rentals_settlements_done",
                    "&aDelivered {SETTLED} pending settlement(s). Remaining: {REMAINING}",
                    Vars.of("SETTLED", String.valueOf(settled),
                            "REMAINING", String.valueOf(plugin.territoryLife().settlements().size())));
            return;
        }
        if (args.length < 4 || !args[1].equalsIgnoreCase("cancel") || !args[3].equalsIgnoreCase("confirm")) {
            sendLocalized(player, "admin_rentals_usage",
                    "&eUsage: /agadmin rentals cancel <plot-id> confirm");
            sendLocalized(player, "admin_rentals_usage_or",
                    "&7Or: /agadmin rentals retry-settlements");
            return;
        }
        Plot plot;
        UUID plotId;
        if (args[2].equalsIgnoreCase("here")) {
            plot = plugin.store().getPlotAt(player.getLocation());
            if (plot == null) {
                sendLocalized(player, "admin_rentals_need_plot",
                        "&cStand inside the rented plot or provide its UUID.");
                return;
            }
            plotId = plot.getPlotId();
        } else {
            try { plotId = UUID.fromString(args[2]); }
            catch (IllegalArgumentException error) {
                sendLocalized(player, "admin_rentals_bad_plot_id",
                        "&cPlot ID must be a valid UUID, or use 'here'.");
                return;
            }
            plot = plugin.store().getAllPlots().stream()
                    .filter(candidate -> candidate != null && plotId.equals(candidate.getPlotId())).findFirst().orElse(null);
        }
        TerritoryLifeService.RentalContract contract = plugin.territoryLife().contract(plotId);
        if (plot == null || contract == null) {
            sendLocalized(player, "admin_rentals_no_contract",
                    "&cNo active rental contract exists for that plot.");
            return;
        }
        plugin.territoryLife().removeContract(plotId);
        plugin.territoryLife().refundDeposit(contract, "Deposit after admin rental cancellation");
        plot.clearRenter();
        plugin.store().savePlot(plot);
        plugin.territoryLife().queueNoticeKey(contract.ownerId(), "admin_rental_ended_owner",
                "&eAn administrator ended rental contract &f{PLOT}&e.",
                Vars.of("PLOT", String.valueOf(plotId)));
        plugin.territoryLife().queueNoticeKey(contract.renterId(), "admin_rental_ended_renter",
                "&eAn administrator ended rental contract &f{PLOT}&e. Your deposit was refunded or queued.",
                Vars.of("PLOT", String.valueOf(plotId)));
        plugin.territoryLife().logKey(plotId, player.getUniqueId(), "ADMIN_RENTAL_CANCEL",
                "activity_detail_admin_rental_cancel", "Contract cancelled by administrator.", Vars.of());
        audit(player, "cancelled rental contract for plot " + plotId);
        sendLocalized(player, "admin_rentals_cancelled", "&aRental contract cancelled safely.");
    }

    private void handleAdminDiscover(Player player, String[] args) {
        if (!player.hasPermission("aegis.admin.discovery")) {
            plugin.msg().send(player, "no_perm");
            return;
        }
        Plot plot = plugin.store().getPlotAt(player.getLocation());
        if (plot == null) {
            sendLocalized(player, "admin_discover_need_plot",
                    "&cStand inside the plot you want to update.");
            return;
        }
        if (args.length < 2) {
            sendLocalized(player, "admin_discover_usage",
                    "&eUsage: /agadmin discover <feature|unfeature|show|hide>");
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        switch (action) {
            case "feature" -> plugin.territoryLife().setFeatured(plot.getPlotId(), true);
            case "unfeature" -> plugin.territoryLife().setFeatured(plot.getPlotId(), false);
            case "show" -> plugin.territoryLife().setVisible(plot.getPlotId(), true);
            case "hide" -> plugin.territoryLife().setVisible(plot.getPlotId(), false);
            default -> {
                sendLocalized(player, "admin_discover_usage",
                        "&eUsage: /agadmin discover <feature|unfeature|show|hide>");
                return;
            }
        }
        plugin.territoryLife().logKey(plot.getPlotId(), player.getUniqueId(), "ADMIN_DISCOVERY",
                "activity_detail_admin_discovery",
                "Discovery state changed: " + action + ".",
                Vars.of("ACTION", action));
        sendLocalized(player, "admin_discover_updated",
                "&aDiscovery state updated: {ACTION}.", Vars.of("ACTION", action));
    }

    private void handleAdminSeason(Player player, String[] args) {
        if (!player.hasPermission("aegis.admin.season") && !plugin.isAdmin(player)) {
            plugin.msg().send(player, "no_perm");
            return;
        }
        if (plugin.seasons() == null || !plugin.seasons().isEnabled()) {
            sendLocalized(player, "season_disabled", "&cStaff seasons are disabled.");
            return;
        }
        if (args.length < 2) {
            plugin.gui().seasons().open(player);
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        switch (action) {
            case "title" -> {
                if (args.length < 3) {
                    sendLocalized(player, "season_title_usage", "&eUsage: /agadmin season title <name>");
                    return;
                }
                plugin.seasons().setTitle(String.join(" ", Arrays.copyOfRange(args, 2, args.length)));
                sendLocalized(player, "season_title_set", "&aSeason title updated.");
            }
            case "desc", "description" -> {
                if (args.length < 3) {
                    sendLocalized(player, "season_desc_usage", "&eUsage: /agadmin season desc <text>");
                    return;
                }
                plugin.seasons().setDescription(String.join(" ", Arrays.copyOfRange(args, 2, args.length)));
                sendLocalized(player, "season_desc_set", "&aSeason description updated.");
            }
            case "feature" -> {
                Plot plot = plugin.store().getPlotAt(player.getLocation());
                if (plot == null) {
                    sendLocalized(player, "season_need_plot", "&cStand inside the plot you want to feature.");
                    return;
                }
                if (!plugin.seasons().featurePlot(plot.getPlotId())) {
                    sendLocalized(player, "season_plot_limit", "&cSeason plot limit reached.");
                    return;
                }
                plugin.territoryLife().setFeatured(plot.getPlotId(), true);
                sendLocalized(player, "season_plot_featured", "&aThis plot is featured for the current season.");
            }
            case "unfeature" -> {
                Plot plot = plugin.store().getPlotAt(player.getLocation());
                if (plot == null) {
                    sendLocalized(player, "season_need_plot", "&cStand inside the plot you want to feature.");
                    return;
                }
                plugin.seasons().unfeaturePlot(plot.getPlotId());
                sendLocalized(player, "season_plot_unfeatured", "&aThis plot is no longer a season feature.");
            }
            case "route" -> {
                if (args.length < 3) {
                    sendLocalized(player, "season_route_usage", "&eUsage: /agadmin season route <name>");
                    return;
                }
                UUID routeId = plugin.seasons().resolveRoute(String.join(" ", Arrays.copyOfRange(args, 2, args.length)));
                if (routeId == null) {
                    sendLocalized(player, "season_route_missing", "&cNo matching route.");
                    return;
                }
                if (!plugin.seasons().featureRoute(routeId)) {
                    sendLocalized(player, "season_route_limit", "&cSeason route limit reached.");
                    return;
                }
                sendLocalized(player, "season_route_featured", "&aThat route is featured for the current season.");
            }
            case "unroute" -> {
                if (args.length < 3) {
                    sendLocalized(player, "season_route_usage", "&eUsage: /agadmin season unroute <name>");
                    return;
                }
                UUID routeId = plugin.seasons().resolveRoute(String.join(" ", Arrays.copyOfRange(args, 2, args.length)));
                if (routeId == null) {
                    sendLocalized(player, "season_route_missing", "&cNo matching route.");
                    return;
                }
                plugin.seasons().unfeatureRoute(routeId);
                sendLocalized(player, "season_route_unfeatured", "&aThat route is no longer a season feature.");
            }
            case "clear" -> {
                plugin.seasons().clear();
                sendLocalized(player, "season_cleared", "&aStaff season cleared.");
            }
            default -> plugin.gui().seasons().open(player);
        }
    }

    private void handleAdminSkill(Player player, String[] args) {
        if (!player.hasPermission("aegis.admin.skill") && !plugin.isAdmin(player)) {
            plugin.msg().send(player, "no_perm");
            return;
        }
        if (plugin.flightSkills() == null || !plugin.flightSkills().isEnabled()) {
            sendLocalized(player, "flight_skill_disabled", "&cFlight skills are disabled.");
            return;
        }
        if (args.length < 3) {
            sendLocalized(player, "flight_skill_usage",
                    "&eUsage: /agadmin skill fly <player> [seconds] &7or &e/agadmin skill clear <player>");
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        Player target = Bukkit.getPlayerExact(args[2]);
        if (target == null) {
            sendLocalized(player, "player_not_found", "&cPlayer not found.");
            return;
        }
        if (action.equals("clear") || action.equals("revoke")) {
            plugin.flightSkills().clear(target.getUniqueId());
            plugin.flightSkills().refreshLater(target);
            sendLocalized(player, "flight_skill_cleared", "&aCleared flight skill for {PLAYER}.",
                    Vars.of("PLAYER", target.getName()));
            return;
        }
        if (!action.equals("fly") && !action.equals("flight")) {
            sendLocalized(player, "flight_skill_usage",
                    "&eUsage: /agadmin skill fly <player> [seconds] &7or &e/agadmin skill clear <player>");
            return;
        }
        int seconds = plugin.flightSkills().defaultSeconds();
        if (args.length >= 4) {
            try {
                seconds = Integer.parseInt(args[3]);
            } catch (NumberFormatException ignored) {
                sendLocalized(player, "flight_skill_usage",
                        "&eUsage: /agadmin skill fly <player> [seconds] &7or &e/agadmin skill clear <player>");
                return;
            }
        }
        plugin.flightSkills().grant(target.getUniqueId(), seconds);
        plugin.flightSkills().refreshLater(target);
        sendLocalized(player, "flight_skill_granted",
                "&aGranted flight skill to {PLAYER} for {SECONDS}s.",
                Vars.of("PLAYER", target.getName(), "SECONDS", String.valueOf(seconds)));
        target.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&',
                plugin.gui().tr(target, "flight_skill_received",
                        "&aA staff member granted you a temporary flight skill.")));
    }

    private void handleAdminActivity(Player player) {
        if (!player.hasPermission("aegis.admin.activity")) {
            plugin.msg().send(player, "no_perm");
            return;
        }
        Plot plot = plugin.store().getPlotAt(player.getLocation());
        if (plot == null) {
            sendLocalized(player, "admin_activity_need_plot",
                    "&cStand inside a plot to view its activity.");
            return;
        }
        List<TerritoryLifeService.ActivityEntry> entries = plugin.territoryLife().activity(plot.getPlotId(), 20);
        sendLocalized(player, "admin_activity_header",
                "&6Territory Activity: {PLOT}", Vars.of("PLOT", String.valueOf(plot.getPlotId())));
        if (entries.isEmpty()) {
            sendLocalized(player, "admin_activity_empty", "&7No activity recorded.");
        }
        for (TerritoryLifeService.ActivityEntry entry : entries) {
            sendLocalized(player, "admin_activity_line",
                    "&8- &e{TYPE} &7{DETAILS}",
                    Vars.of(
                            "TYPE", com.aegisguard.territory.ActivityText.resolveTypeLabel(plugin, player, entry.type()),
                            "DETAILS", com.aegisguard.territory.ActivityText.resolveDetails(
                                    plugin, player, entry.details() == null ? "" : entry.details())));
        }
    }

    private void audit(Player actor, String action) {
        plugin.console().info("log_admin_audit",
                "[Admin Audit] {PLAYER} {ACTION}.",
                "PLAYER", actor.getName(),
                "ACTION", action == null ? "" : action);
        if (plugin.notifications() != null) {
            // Permission node "aegis.admin" must remain an ASCII LuckPerms identifier.
            plugin.notifications().notifyAdmins(
                    "aegis.admin",
                    "admin_notify_action",
                    "&6[Admin] &e{PLAYER} &7{ACTION}.",
                    Vars.of("PLAYER", actor.getName(), "ACTION", action));
        }
    }

    /** Plugin version from plugin.yml, so admin text is not pinned to an old release. */
    private String pluginVersion() {
        String version = plugin.getDescription().getVersion();
        return version == null || version.isBlank() ? "unknown" : version;
    }

    private void sendLocalized(CommandSender sender, String key, String fallback) {
        sendLocalized(sender, key, fallback, Vars.of());
    }

    private void sendLocalized(CommandSender sender, String key, String fallback, Map<String, String> placeholders) {
        String message;
        if (sender instanceof Player player) {
            message = plugin.gui().tr(player, key, fallback, placeholders);
        } else if (plugin.codex() != null) {
            message = Safe.get(() -> plugin.codex().tr(key, placeholders == null ? Vars.of() : placeholders),
                    null, "AdminCommand.sendLocalized");
            if (message == null || message.isBlank() || message.equals(key)) {
                message = fallback;
                if (placeholders != null) {
                    for (Map.Entry<String, String> entry : placeholders.entrySet()) {
                        message = message.replace("{" + entry.getKey() + "}",
                                entry.getValue() == null ? "" : entry.getValue());
                    }
                }
            }
        } else {
            message = fallback;
            if (placeholders != null) {
                for (Map.Entry<String, String> entry : placeholders.entrySet()) {
                    message = message.replace("{" + entry.getKey() + "}",
                            entry.getValue() == null ? "" : entry.getValue());
                }
            }
        }
        sender.sendMessage(ChatColor.translateAlternateColorCodes('&', message));
    }

    private String safeMessage(Throwable throwable) {
        String message = throwable == null ? "unknown error" : throwable.getMessage();
        return (message == null || message.isBlank()) ? "unknown error" : message;
    }
}
