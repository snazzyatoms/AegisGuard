package com.aegisguard.commands;

import com.aegisguard.util.Vars;
import com.aegisguard.AegisGuard;
import com.aegisguard.config.Modules;
import com.aegisguard.data.Plot;
import com.aegisguard.scheduler.AegisScheduler;
import com.aegisguard.snapshots.ClaimSnapshot;
import com.aegisguard.util.Safe;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.util.StringUtil;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * /ag backup — player self-backups. An owner snapshots the plot they are
 * standing on (a data restore point; build copies ride the existing
 * snapshots.build_backup opt-in), browses the history, and rolls back through
 * the same durable restore pipeline staff use. Cooldown, per-plot cap, and an
 * optional Vault cost keep storage honest.
 */
final class BackupCommands extends CommandBase {

    private static final String SELF_REASON = "Self-backup";
    private static final long CONFIRM_MS = 30_000L;
    private static final List<String> BACKUP_SUBCOMMANDS = List.of("create", "list", "restore");

    private static final class PendingRestore {
        final UUID snapshotId;
        final long expiresAt;
        PendingRestore(UUID snapshotId) {
            this.snapshotId = snapshotId;
            this.expiresAt = System.currentTimeMillis() + CONFIRM_MS;
        }
    }

    private final com.aegisguard.util.CooldownMap<UUID> lastBackupAt = new com.aegisguard.util.CooldownMap<>();
    private final Map<UUID, PendingRestore> pending = new ConcurrentHashMap<>();
    /** One in-flight self-backup per player and per plot. Released on every exit, including failure. */
    private final Set<UUID> playersCreating = ConcurrentHashMap.newKeySet();
    private final Set<UUID> plotsCreating = ConcurrentHashMap.newKeySet();

    BackupCommands(AegisGuard plugin) { super(plugin); }

    private boolean enabled() {
        boolean on = plugin.getConfig().getBoolean("self_backup.enabled", true);
        on = on && Safe.get(() -> plugin.modules().on(Modules.Id.SELF_BACKUP), true, "BackupCommands.enabled");
        return on;
    }

    void handleBackup(Player p, String[] args) {
        if (!enabled()) {
            sendKey(p, "backup_disabled", "&cSelf-backups are disabled on this server.");
            return;
        }
        if (!p.hasPermission("aegis.backup") && !plugin.isAdmin(p)) {
            sendKey(p, "backup_denied", "&cYou don't have permission to use self-backups.");
            return;
        }
        Plot plot = plugin.store() == null ? null : plugin.store().getPlotAt(p.getLocation());
        if (plot == null || (!plot.isOwner(p.getUniqueId()) && !plugin.isAdmin(p))) {
            sendKey(p, "backup_stand_on_own_plot",
                    "&cStand on a plot you own to manage its backups.");
            return;
        }
        String sub = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "";
        switch (sub) {
            case "list", "l", "history" -> list(p, plot);
            case "restore", "revert", "undo" -> restore(p, plot, args);
            case "cancel", "withdraw" -> {
                if (plugin.restoreRequests() != null) plugin.restoreRequests().withdraw(p, plot);
            }
            case "status", "request" -> {
                if (plugin.restoreRequests() != null) plugin.restoreRequests().sendStatus(p, plot);
            }
            case "create", "new", "save" -> create(p, plot,
                    args.length > 2 ? String.join(" ", Arrays.copyOfRange(args, 2, args.length)) : "");
            case "" -> {
                if (plugin.gui() != null && plugin.gui().backup() != null) {
                    plugin.gui().backup().open(p, plot, 0);
                } else {
                    create(p, plot, "");
                }
            }
            default -> sendKey(p, "backup_usage",
                    "&eUsage: &f/ag backup &7| &flist &7| &fcreate [label] &7| &frestore <id>");
        }
    }

    /** Tab-complete for /ag backup: subcommands, then this plot's restore-point ids. */
    List<String> complete(CommandSender sender, String[] args) {
        if (args == null || args.length < 2) return List.of();
        return Safe.get(() -> {
            if (args.length == 2) {
                List<String> options = new ArrayList<>(BACKUP_SUBCOMMANDS);
                options.add("cancel");
                options.add("status");
                return partial(args[1], options);
            }
            if (args.length == 3 && isRestoreVerb(args[1]) && sender instanceof Player player) {
                return partial(args[2], restorePointNames(player));
            }
            return List.of();
        }, List.of(), "BackupCommands.complete");
    }

    // ------------------------------------------------------------ create

    private void create(Player p, Plot plot) {
        create(p, plot, "");
    }

    /** Player labels are stripped of formatting codes and capped so they stay readable in the GUI. */
    private String sanitizeLabel(String raw) {
        if (raw == null) return "";
        String cleaned = raw.replaceAll("[§&][0-9A-FK-ORXa-fk-orx]", "")
                .replaceAll("\\p{Cntrl}", "").trim();
        return cleaned.length() > 40 ? cleaned.substring(0, 40) : cleaned;
    }

    private void create(Player p, Plot plot, String rawLabel) {
        String label = sanitizeLabel(rawLabel);
        long cooldownMs = Math.max(0L,
                plugin.getConfig().getLong("self_backup.cooldown_minutes", 30L)) * 60_000L;
        long wait = lastBackupAt.remaining(p.getUniqueId(), cooldownMs);
        if (cooldownMs > 0L && wait > 0L) {
            sendKey(p, "backup_cooldown", "&eNext self-backup in &f{MINUTES}&e minute(s).",
                    Vars.of("MINUTES", String.valueOf(Math.max(1L, wait / 60_000L))));
            return;
        }
        UUID playerId = p.getUniqueId();
        UUID plotId = plot.getPlotId();
        if (!holdCreate(p, playerId, plotId)) return;

        boolean handedOff = false;
        try {
            double cost = Math.max(0.0D, plugin.getConfig().getDouble("self_backup.cost", 0.0D));
            // Balance is checked up front so a player who cannot pay never starts a snapshot.
            // Vault is charged only after the snapshot is durable. A failed charge drops it.
            boolean bill = cost > 0.0D && plugin.vault() != null && plugin.vault().isEnabled();
            if (bill && !plugin.vault().has(p, cost)) {
                sendKey(p, "backup_cannot_afford", "&cA self-backup costs &f{AMOUNT}&c.",
                        Vars.of("AMOUNT", money(cost)));
                return;
            }
            String reason = label.isEmpty() ? SELF_REASON : SELF_REASON + ": " + label;
            sendKey(p, "backup_working", "&7Snapshotting your plot…");
            CompletableFuture<ClaimSnapshot> future = plugin.snapshots().createSnapshotDurableAsync(
                    plot, ClaimSnapshot.SnapshotType.MANUAL, reason, playerId);
            future.whenComplete((snapshot, error) ->
                    settleCreate(p, playerId, plotId, plot, label, cost, bill, snapshot, error));
            handedOff = true;
        } catch (Exception e) {
            Safe.note("BackupCommands.createBackup", e);
            sendKey(p, "backup_failed", "&cThe backup could not be saved.");
        } finally {
            if (!handedOff) releaseCreate(playerId, plotId);
        }
    }

    /**
     * Hop the economy settlement onto the player's region. If they have already left,
     * settle on the global region without touching the retired entity. The once-flag
     * covers Folia calling the retired callback and a rejected dispatch together.
     */
    private void settleCreate(Player player, UUID playerId, UUID plotId, Plot plot, String label,
                              double cost, boolean bill, ClaimSnapshot snapshot, Throwable error) {
        AtomicBoolean once = new AtomicBoolean();
        Runnable online = () -> {
            if (once.compareAndSet(false, true)) {
                finishCreate(player, playerId, plotId, plot, label, cost, bill, snapshot, error);
            }
        };
        Runnable offline = () -> {
            if (once.compareAndSet(false, true)) {
                finishCreate(null, playerId, plotId, plot, label, cost, bill, snapshot, error);
            }
        };
        AegisScheduler scheduler = plugin.scheduler();
        if (scheduler == null) {
            online.run();
            return;
        }
        Runnable retired = () -> {
            if (!scheduler.runGlobal(offline).accepted()) offline.run();
        };
        if (!scheduler.runEntity(player, online, retired).accepted()) {
            if (!scheduler.runGlobal(offline).accepted()) offline.run();
        }
    }

    /** Charge only after a durable snapshot. A failed charge deletes that snapshot. */
    private void finishCreate(Player player, UUID playerId, UUID plotId, Plot plot, String label,
                              double cost, boolean bill, ClaimSnapshot snapshot, Throwable error) {
        try {
            Player audience = player != null && player.isOnline() ? player : null;
            if (error != null || snapshot == null) {
                if (audience != null) {
                    sendKey(audience, "backup_failed", "&cThe backup could not be saved.");
                }
                return;
            }
            if (bill) {
                OfflinePlayer payer = audience != null ? audience : Bukkit.getOfflinePlayer(playerId);
                if (plugin.vault() == null || !plugin.vault().charge(payer, cost)) {
                    plugin.snapshots().deleteSnapshot(snapshot.getSnapshotId());
                    if (audience != null) {
                        sendKey(audience, "backup_cannot_afford", "&cA self-backup costs &f{AMOUNT}&c.",
                                Vars.of("AMOUNT", money(cost)));
                    }
                    return;
                }
            }
            lastBackupAt.mark(playerId);
            pruneSelfBackups(plot);
            if (audience != null) {
                sendKey(audience, "backup_created",
                        "&aBackup saved{LABEL}&a. &f/ag backup list&a shows your restore points.",
                        Vars.of("LABEL", label.isEmpty() ? "" : "&a — &f" + label));
            }
        } finally {
            releaseCreate(playerId, plotId);
        }
    }

    private boolean holdCreate(Player p, UUID playerId, UUID plotId) {
        if (!playersCreating.add(playerId)) {
            sendKey(p, "backup_in_progress",
                    "&eA self-backup is already running. Wait for it to finish.");
            return false;
        }
        if (plotId != null && !plotsCreating.add(plotId)) {
            playersCreating.remove(playerId);
            sendKey(p, "backup_in_progress",
                    "&eA self-backup is already running. Wait for it to finish.");
            return false;
        }
        return true;
    }

    private void releaseCreate(UUID playerId, UUID plotId) {
        playersCreating.remove(playerId);
        if (plotId != null) plotsCreating.remove(plotId);
    }

    private static String money(double cost) {
        return String.format(Locale.US, "%.2f", cost);
    }

    /** Drop oldest self-tagged snapshots beyond the per-plot cap (never touches staff/system snapshots). */
    private void pruneSelfBackups(Plot plot) {
        int max = Math.max(1, plugin.getConfig().getInt("self_backup.max_per_plot", 5));
        List<ClaimSnapshot> mine = new ArrayList<>();
        for (ClaimSnapshot snap : plugin.snapshots().getSnapshotsForPlot(plot.getPlotId())) {
            String reason = snap == null ? null : snap.getReason();
            if (reason != null && (reason.equals(SELF_REASON)
                    || reason.startsWith(SELF_REASON + ":"))) mine.add(snap);
        }
        if (mine.size() <= max) return;
        mine.sort(Comparator.comparingLong(ClaimSnapshot::getTimestamp));
        for (int i = 0; i < mine.size() - max; i++) {
            plugin.snapshots().deleteSnapshot(mine.get(i).getSnapshotId());
        }
    }

    // -------------------------------------------------------------- list

    private void list(Player p, Plot plot) {
        List<ClaimSnapshot> snapshots = new ArrayList<>(
                plugin.snapshots().getSnapshotsForPlot(plot.getPlotId()));
        if (snapshots.isEmpty()) {
            sendKey(p, "backup_list_empty",
                    "&7No restore points yet — run &f/ag backup&7 to save one.");
            return;
        }
        snapshots.sort(Comparator.comparingLong(ClaimSnapshot::getTimestamp).reversed());
        String name = plot.getPlotName();
        if (name == null || name.isBlank()) name = "plot";
        sendKey(p, "backup_list_header", "&bRestore points for &f{PLOT}&b:",
                Vars.of("PLOT", name));
        SimpleDateFormat fmt = new SimpleDateFormat("MMM d, HH:mm", Locale.ROOT);
        int shown = 0;
        for (ClaimSnapshot snap : snapshots) {
            if (snap == null || ++shown > 8) break;
            String id = snap.getSnapshotId().toString().substring(0, 8);
            String type = snap.getType() == null ? "manual"
                    : snap.getType().name().toLowerCase(Locale.ROOT);
            String reason = snap.getReason() == null || snap.getReason().isBlank()
                    ? "" : " — " + snap.getReason();
            sendMsg(p, "  &8[&e" + id + "&8] &f" + fmt.format(new Date(snap.getTimestamp()))
                    + " &7(" + type + reason + "&7)");
        }
        if (plugin.snapshots().selfRestore().staffMode()) {
            sendKey(p, "backup_list_hint_staff",
                    "&7File a request: &f/ag backup restore <id>&7 — staff approve it before anything changes.");
        } else {
            sendKey(p, "backup_list_hint",
                    "&7Roll back: &f/ag backup restore <id>&7 — settings, roles, and members return.");
        }
    }

    // ----------------------------------------------------------- restore

    private void restore(Player p, Plot plot, String[] args) {
        if (args.length < 3) {
            sendKey(p, "backup_restore_usage",
                    "&eUsage: &f/ag backup restore <id>&e — find ids with &f/ag backup list&e.");
            return;
        }
        List<ClaimSnapshot> matches = matchingSnapshots(
                plugin.snapshots().getSnapshotsForPlot(plot.getPlotId()), args[2]);
        if (matches.isEmpty()) {
            sendKey(p, "backup_restore_not_found",
                    "&cNo restore point with that id. Check &f/ag backup list&c.");
            return;
        }
        if (matches.size() > 1) {
            StringBuilder ids = new StringBuilder();
            for (ClaimSnapshot snap : matches) {
                if (ids.length() > 0) ids.append("&7, ");
                ids.append("&e").append(snap.getSnapshotId().toString().substring(0, 8));
            }
            sendKey(p, "backup_restore_ambiguous",
                    "&cThat id matches &f{COUNT}&c restore points ({IDS}&c). Type more characters.",
                    Vars.of("COUNT", String.valueOf(matches.size()), "IDS", ids.toString()));
            return;
        }
        ClaimSnapshot target = matches.get(0);
        PendingRestore wait = pending.get(p.getUniqueId());
        if (wait != null && wait.snapshotId.equals(target.getSnapshotId())
                && wait.expiresAt > System.currentTimeMillis()) {
            pending.remove(p.getUniqueId());
            plugin.snapshots().selfRestore().announce(p,
                    plugin.snapshots().selfRestore().attempt(p, plot, target));
            return;
        }
        pending.put(p.getUniqueId(), new PendingRestore(target.getSnapshotId()));
        String when = new SimpleDateFormat("MMM d, HH:mm", Locale.ROOT)
                .format(new Date(target.getTimestamp()));
        if (plugin.snapshots().selfRestore().staffMode()) {
            String name = plot.getPlotName();
            sendKey(p, "backup_restore_confirm_staff",
                    "&eThis asks staff to roll &f{PLOT}&e back to &f{TIME}&e. Run &f/ag backup restore {ID}&e again within 30s to file the request.",
                    Vars.of("PLOT", name == null || name.isBlank() ? "plot" : name,
                            "TIME", when,
                            "ID", args[2]));
            return;
        }
        sendKey(p, "backup_restore_confirm",
                "&eThis rolls your plot back to &f{TIME}&e. Run &f/ag backup restore {ID}&e again within 30s to confirm.",
                Vars.of("TIME", when, "ID", args[2]));
    }

    /**
     * Snapshot lookup by full id or the 8-char prefix shown in the list. An
     * exact id match wins outright; otherwise every prefix match is returned
     * so the caller can reject ambiguous input instead of silently restoring
     * whichever snapshot happened to be listed first.
     */
    static List<ClaimSnapshot> matchingSnapshots(List<ClaimSnapshot> snapshots, String raw) {
        if (snapshots == null || raw == null || raw.isBlank()) return List.of();
        String needle = raw.trim().toLowerCase(Locale.ROOT);
        List<ClaimSnapshot> prefix = new ArrayList<>();
        for (ClaimSnapshot snap : snapshots) {
            if (snap == null || snap.getSnapshotId() == null) continue;
            String id = snap.getSnapshotId().toString().toLowerCase(Locale.ROOT);
            if (id.equals(needle)) return List.of(snap);
            if (id.startsWith(needle)) prefix.add(snap);
        }
        return prefix;
    }

    /** Ids the list prints, limited to the plot this player is allowed to manage. */
    private List<String> restorePointNames(Player player) {
        if (plugin.store() == null || plugin.snapshots() == null) return List.of();
        Plot plot = plugin.store().getPlotAt(player.getLocation());
        if (plot == null || plot.getPlotId() == null) return List.of();
        if (!plot.isOwner(player.getUniqueId()) && !plugin.isAdmin(player)) return List.of();
        List<String> names = new ArrayList<>();
        for (ClaimSnapshot snap : plugin.snapshots().getSnapshotsForPlot(plot.getPlotId())) {
            if (snap == null || snap.getSnapshotId() == null) continue;
            names.add(snap.getSnapshotId().toString().substring(0, 8));
            if (names.size() >= 32) break;
        }
        return names;
    }

    private static boolean isRestoreVerb(String sub) {
        if (sub == null) return false;
        return switch (sub.toLowerCase(Locale.ROOT)) {
            case "restore", "revert", "undo" -> true;
            default -> false;
        };
    }

    private static List<String> partial(String token, List<String> options) {
        List<String> out = new ArrayList<>();
        StringUtil.copyPartialMatches(token == null ? "" : token, options, out);
        return out;
    }
}
