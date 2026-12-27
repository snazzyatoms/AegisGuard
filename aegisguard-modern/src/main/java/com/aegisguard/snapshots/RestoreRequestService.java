package com.aegisguard.snapshots;

import com.aegisguard.util.Log;
import com.aegisguard.util.Vars;
import com.aegisguard.AegisGuard;
import com.aegisguard.audit.AuditCategory;
import com.aegisguard.data.Plot;
import com.aegisguard.economy.EconomyManager;
import com.aegisguard.economy.Payouts;
import com.aegisguard.scheduler.AegisScheduler;
import com.aegisguard.util.Safe;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Staff-mode restore queue ({@code self_backup.restore_mode: staff}).
 *
 * <p>Persistence is a YAML sidecar ({@code restore-requests.yml}), the same shape
 * as the audit ledger and expansion requests — not a new {@code IDataStore} table.
 * One pending request per plot. Pending rows survive restarts. Decided rows are
 * pruned after 14 days.
 *
 * <p><b>Cost.</b> {@code self_backup.cost} is the snapshot-creation fee and is not
 * touched here. {@code self_backup.staff_requests.cost} (default 0) is the restore
 * fee. When {@code self_backup.staff_requests.charge_on_request} is true (the
 * default), that fee is withdrawn when the request is filed and stored on the
 * ticket with {@link RestoreRequest#recordCharge(double)} so a restart still
 * knows the hold exists. Deny, withdraw, expiry, a newer request, or a failed
 * restore returns it through {@link Payouts#payOrQueue} — a direct deposit that
 * the provider rejects, or an offline requester, is queued instead of dropped.
 * The hold is released once; a repeated terminal transition does not pay it
 * again. Setting {@code charge_on_request} to false keeps the older path: the
 * balance is checked at approval and the fee is taken only after the restore
 * reports {@code dataRestored()}. A ticket that already has a recorded charge
 * is never charged a second time. The self-restore cooldown is checked again
 * at approval and stamped only on success inside {@link SelfRestoreService}.
 */
public final class RestoreRequestService {

    public static final String PERMISSION = "aegis.admin.restorequeue";
    private static final long DECIDED_KEEP_MS = 14L * 86_400_000L;
    private static final int DECIDED_KEEP = 200;

    private final AegisGuard plugin;
    private final Log log;
    private final RestoreRequestQueue queue = new RestoreRequestQueue();
    private final File file;
    private FileConfiguration data;
    private boolean loaded;
    private volatile boolean dirty;

    public RestoreRequestService(AegisGuard plugin) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "RestoreQueue");
        this.file = new File(plugin.getDataFolder(), "restore-requests.yml");
    }

    public boolean isDirty() { return dirty; }

    public List<RestoreRequest> pending() {
        return queue.pending();
    }

    /**
     * Files a staff-mode request. Does not restore. When
     * {@code charge_on_request} is on and the fee is above zero, the fee is
     * held before the ticket is accepted. A charge that does not land, or a
     * submit that does not accept the ticket, leaves no request and no hold.
     */
    public SelfRestoreService.Attempt file(Player player, Plot plot, ClaimSnapshot snapshot) {
        long remaining = plugin.snapshots().selfRestore().cooldownRemainingMillis(player.getUniqueId());
        if (remaining > 0L) return new SelfRestoreService.Attempt.Cooldown(remaining);

        RestoreRequest existing = queue.pendingForPlot(plot.getPlotId());
        if (existing != null && snapshot.getSnapshotId() != null
                && snapshot.getSnapshotId().equals(existing.snapshotId())) {
            return new SelfRestoreService.Attempt.Duplicate(existing);
        }

        double cost = requestCost();
        boolean hold = cost > 0.0D && chargeOnRequest();
        if (hold) {
            SelfRestoreService.Attempt rejected = holdFee(player, cost);
            if (rejected != null) return rejected;
        }

        long now = System.currentTimeMillis();
        long expiry = expiryMillis();
        RestoreRequest incoming = new RestoreRequest(
                UUID.randomUUID(),
                plot.getPlotId(),
                snapshot.getSnapshotId(),
                player.getUniqueId(),
                player.getName() == null ? "" : player.getName(),
                plotName(plot),
                snapshot.getTimestamp(),
                now,
                expiry <= 0L ? 0L : now + expiry,
                hold ? cost : 0.0D);
        RestoreRequestQueue.SubmitResult result;
        try {
            result = queue.submit(incoming);
        } catch (RuntimeException ex) {
            if (hold) refundRecorded(incoming);
            throw ex;
        }
        if (result.kind() == RestoreRequestQueue.SubmitKind.DUPLICATE) {
            // The same snapshot won the race after the hold was taken.
            if (hold) refundRecorded(incoming);
            return new SelfRestoreService.Attempt.Duplicate(result.current());
        }
        if (result.replaced() != null) {
            refundRecorded(result.replaced());
            noticeRequester(result.replaced(), "backup_restore_superseded_you",
                    "&eYour restore request for &f{PLOT}&e was replaced by a newer one.",
                    Vars.of("PLOT", result.replaced().plotName()));
            audit(player, result.replaced(), ledger("audit_restore_superseded",
                    "Superseded by a newer restore request", Vars.of()));
        }
        dirty = true;
        save();
        if (hold) {
            sendKey(player, "backup_restore_charged",
                    "&7Charged &f{AMOUNT}&7 when the restore request was filed.",
                    Vars.of("AMOUNT", money(cost)));
        }
        audit(player, result.current(), ledger("audit_restore_filed",
                "Filed restore request {ID}", Vars.of("ID", result.current().shortId())));
        notifyStaff(result.current());
        return new SelfRestoreService.Attempt.Queued(result.current(),
                result.kind() == RestoreRequestQueue.SubmitKind.REPLACED);
    }

    public void sendList(Player staff) {
        if (!canReview(staff)) {
            sendKey(staff, "backup_restore_staff_denied_perm", "&cYou cannot review restore requests.");
            return;
        }
        List<RestoreRequest> pending = queue.pending();
        if (pending.isEmpty()) {
            sendKey(staff, "backup_restore_staff_empty", "&7No pending restore requests.");
            return;
        }
        sendKey(staff, "backup_restore_staff_header", "&bPending restore requests (&f{COUNT}&b):",
                Vars.of("COUNT", String.valueOf(pending.size())));
        SimpleDateFormat fmt = new SimpleDateFormat("MMM d, HH:mm", Locale.ROOT);
        int shown = 0;
        for (RestoreRequest request : pending) {
            if (++shown > 12) break;
            sendKey(staff, "backup_restore_staff_line",
                    "&8[&e{ID}&8] &f{PLAYER}&7 — &f{PLOT}&7 — {TIME}",
                    Vars.of(
                            "ID", request.shortId(),
                            "PLAYER", request.requesterName(),
                            "PLOT", request.plotName(),
                            "TIME", fmt.format(new Date(request.snapshotTimestamp()))));
        }
        sendKey(staff, "backup_restore_staff_usage",
                "&eUsage: &f/agadmin restores &7[list|approve <id>|deny <id>]");
    }

    public void approve(Player staff, String token) {
        if (!canReview(staff)) {
            sendKey(staff, "backup_restore_staff_denied_perm", "&cYou cannot review restore requests.");
            return;
        }
        RestoreRequest request = resolvePending(staff, token);
        if (request == null) return;
        long now = System.currentTimeMillis();
        long remaining = plugin.snapshots().selfRestore().cooldownRemainingMillis(request.requesterId());
        if (remaining > 0L) {
            sendKey(staff, "backup_restore_staff_cooldown",
                    "&e{PLAYER}&e can restore again in &f{MINUTES}&e minute(s). The request stays pending.",
                    Vars.of("PLAYER", request.requesterName(),
                            "MINUTES", String.valueOf(Math.max(1L, remaining / 60_000L))));
            return;
        }
        double cost = requestCost();
        // An upfront hold is already on the ticket. Checking the live balance
        // again would refuse the restore after the player spent what was left,
        // or charge them a second time once the restore finishes.
        boolean chargeLater = !chargeOnRequest() && request.costCharged() <= 0.0D;
        if (chargeLater && cost > 0.0D && !economyReady()) {
            sendKey(staff, "backup_restore_no_economy",
                    "&cThis restore has a fee of &f{AMOUNT}&c, but the economy is unavailable.",
                    Vars.of("AMOUNT", money(cost)));
            return;
        }
        OfflinePlayer payer = Bukkit.getOfflinePlayer(request.requesterId());
        if (chargeLater && cost > 0.0D && (plugin.vault() == null || !plugin.vault().has(payer, cost))) {
            sendKey(staff, "backup_restore_cannot_afford",
                    "&cApproving this restore costs &f{AMOUNT}&c, and that balance is not available.",
                    Vars.of("AMOUNT", money(cost)));
            return;
        }
        RestoreRequestQueue.Decision decision = queue.decide(request.id(), RestoreRequest.Status.APPROVED,
                staff.getUniqueId(), staff.getName(), now);
        if (decision.kind() == RestoreRequestQueue.DecisionKind.EXPIRED) {
            finishExpired(decision.request());
            sendKey(staff, "backup_restore_staff_expired",
                    "&eThat request expired before it could be reviewed.");
            return;
        }
        if (decision.kind() != RestoreRequestQueue.DecisionKind.APPLIED || decision.request() == null) {
            sendKey(staff, "backup_restore_staff_missing",
                    "&cNo pending restore request matches &f{ID}&c.",
                    Vars.of("ID", token == null ? "" : token));
            return;
        }
        dirty = true;
        save();
        audit(staff, decision.request(), ledger("audit_restore_approved",
                "Approved restore request {ID}", Vars.of("ID", decision.request().shortId())));
        sendKey(staff, "backup_restore_staff_approved",
                "&aApproved the restore for &f{PLAYER}&a on &f{PLOT}&a.",
                Vars.of("PLAYER", decision.request().requesterName(),
                        "PLOT", decision.request().plotName()));
        noticeRequester(decision.request(), "backup_restore_approved_you",
                "&aStaff approved your restore of &f{PLOT}&a. Rolling it back now.",
                Vars.of("PLOT", decision.request().plotName()));
        UUID staffId = staff.getUniqueId();
        plugin.snapshots().selfRestore()
                .runApproved(decision.request().snapshotId(), decision.request().requesterId())
                .whenComplete((result, error) -> settleOnOwner(decision.request().requesterId(), () ->
                        settleApproved(decision.request(), staffId, cost, result, error)));
    }

    public void deny(Player staff, String token) {
        if (!canReview(staff)) {
            sendKey(staff, "backup_restore_staff_denied_perm", "&cYou cannot review restore requests.");
            return;
        }
        RestoreRequest request = resolvePending(staff, token);
        if (request == null) return;
        RestoreRequestQueue.Decision decision = queue.decide(request.id(), RestoreRequest.Status.DENIED,
                staff.getUniqueId(), staff.getName(), System.currentTimeMillis());
        if (decision.kind() == RestoreRequestQueue.DecisionKind.EXPIRED) {
            finishExpired(decision.request());
            sendKey(staff, "backup_restore_staff_expired",
                    "&eThat request expired before it could be reviewed.");
            return;
        }
        if (decision.kind() != RestoreRequestQueue.DecisionKind.APPLIED || decision.request() == null) {
            sendKey(staff, "backup_restore_staff_missing",
                    "&cNo pending restore request matches &f{ID}&c.",
                    Vars.of("ID", token == null ? "" : token));
            return;
        }
        refundRecorded(decision.request());
        dirty = true;
        save();
        audit(staff, decision.request(), ledger("audit_restore_denied",
                "Denied restore request {ID}", Vars.of("ID", decision.request().shortId())));
        sendKey(staff, "backup_restore_staff_denied",
                "&eDenied the restore request from &f{PLAYER}&e.",
                Vars.of("PLAYER", decision.request().requesterName()));
        noticeRequester(decision.request(), "backup_restore_denied_you",
                "&cStaff denied your restore request for &f{PLOT}&c.",
                Vars.of("PLOT", decision.request().plotName()));
    }

    public void withdraw(Player player, Plot plot) {
        if (player == null || plot == null) return;
        RestoreRequestQueue.Decision decision = queue.withdraw(plot.getPlotId(), player.getUniqueId(),
                System.currentTimeMillis());
        if (decision.kind() == RestoreRequestQueue.DecisionKind.EXPIRED) {
            finishExpired(decision.request());
            return;
        }
        if (decision.kind() != RestoreRequestQueue.DecisionKind.APPLIED || decision.request() == null) {
            sendKey(player, "backup_restore_none", "&7This plot has no pending restore request.");
            return;
        }
        refundRecorded(decision.request());
        dirty = true;
        save();
        audit(player, decision.request(), ledger("audit_restore_withdrawn",
                "Withdrew restore request {ID}", Vars.of("ID", decision.request().shortId())));
        sendKey(player, "backup_restore_withdrawn",
                "&7Withdrew your restore request for &f{PLOT}&7.",
                Vars.of("PLOT", decision.request().plotName()));
    }

    public void sendStatus(Player player, Plot plot) {
        if (player == null || plot == null) return;
        RestoreRequest request = queue.pendingForPlot(plot.getPlotId());
        if (request == null || !request.requesterId().equals(player.getUniqueId())) {
            sendKey(player, "backup_restore_none", "&7This plot has no pending restore request.");
            return;
        }
        String when = new SimpleDateFormat("MMM d, HH:mm", Locale.ROOT)
                .format(new Date(request.createdAt()));
        sendKey(player, "backup_restore_status",
                "&7Pending restore &f{ID}&7 for &f{PLOT}&7, filed {TIME}.",
                Vars.of("ID", request.shortId(), "PLOT", request.plotName(), "TIME", when));
    }

    /** Expires due tickets. Called from the Folia-safe global repeating task. */
    public void sweep() {
        List<RestoreRequest> expired = queue.expire(System.currentTimeMillis());
        for (RestoreRequest request : expired) finishExpired(request);
        int pruned = queue.pruneDecided(System.currentTimeMillis(), DECIDED_KEEP_MS, DECIDED_KEEP);
        if (!expired.isEmpty() || pruned > 0) {
            dirty = true;
            save();
        }
    }

    public synchronized void load() {
        try {
            if (!file.exists()) {
                File parent = file.getParentFile();
                if (parent != null) parent.mkdirs();
                file.createNewFile();
            }
        } catch (IOException e) {
            log.severe("log_restorereq_create_failed", "Failed to create restore-requests.yml: {ERROR}", e);
        }
        data = YamlConfiguration.loadConfiguration(file);
        List<RestoreRequest> disk = new ArrayList<>();
        ConfigurationSection section = data.getConfigurationSection("requests");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                try {
                    UUID id = UUID.fromString(key);
                    ConfigurationSection row = section.getConfigurationSection(key);
                    if (row == null) continue;
                    Map<String, Object> values = new LinkedHashMap<>();
                    for (String child : row.getKeys(false)) values.put(child, row.get(child));
                    RestoreRequest request = RestoreRequest.fromMap(id, values);
                    if (request != null) disk.add(request);
                } catch (Exception ex) {
                    log.warn("log_restorereq_invalid", "Skipping invalid restore request: {KEY}: {ERROR}", ex, "KEY", key);
                }
            }
        }
        queue.loadMerge(disk);
        loaded = true;
        if (dirty) save();
    }

    public synchronized void save() {
        if (!loaded) return;
        if (data == null) data = new YamlConfiguration();
        data.set("requests", null);
        for (RestoreRequest request : queue.all()) {
            String path = "requests." + request.id();
            for (Map.Entry<String, Object> entry : request.toMap().entrySet()) {
                data.set(path + "." + entry.getKey(), entry.getValue());
            }
        }
        try {
            data.save(file);
            dirty = false;
        } catch (IOException e) {
            log.severe("log_restorereq_save_failed", "Failed to save restore-requests.yml: {ERROR}", e);
        }
    }

    /**
     * Same region hop as a paid self-backup: the owner's region while they are online,
     * otherwise the global region. Charge-on-success and any refund run there.
     */
    private void settleOnOwner(UUID ownerId, Runnable task) {
        AtomicBoolean once = new AtomicBoolean();
        Runnable onceTask = () -> {
            if (once.compareAndSet(false, true)) task.run();
        };
        AegisScheduler scheduler = plugin.scheduler();
        if (scheduler == null) {
            onceTask.run();
            return;
        }
        Player online = ownerId == null ? null : Bukkit.getPlayer(ownerId);
        Runnable retired = () -> {
            if (!scheduler.runGlobal(onceTask).accepted()) onceTask.run();
        };
        if (online != null && scheduler.runEntity(online, onceTask, retired).accepted()) return;
        if (!scheduler.runGlobal(onceTask).accepted()) onceTask.run();
    }

    private void settleApproved(RestoreRequest request, UUID staffId, double cost,
                                SnapshotManager.RestoreResult result, Throwable error) {
        boolean ok = error == null && result != null && result.dataRestored();
        Player staff = staffId == null ? null : Bukkit.getPlayer(staffId);
        if (!ok) {
            queue.markFailed(request.id(), System.currentTimeMillis(), "restore failed");
            refundRecorded(request);
            dirty = true;
            save();
            audit(null, "System", request, ledger("audit_restore_failed",
                    "Approved restore failed for {ID}", Vars.of("ID", request.shortId())));
            noticeRequester(request, "backup_restore_failed_you",
                    "&cThe approved restore of &f{PLOT}&c did not finish.",
                    Vars.of("PLOT", request.plotName()));
            if (staff != null) {
                sendKey(staff, "backup_restore_staff_failed",
                        "&cThe restore for &f{PLAYER}&c on &f{PLOT}&c did not finish.",
                        Vars.of("PLAYER", request.requesterName(), "PLOT", request.plotName()));
            }
            return;
        }
        // Legacy charge-on-approval. A fee already recorded at filing (or by an
        // earlier pass through here) is not taken again.
        if (cost > 0.0D && request.costCharged() <= 0.0D && !chargeOnRequest()) {
            OfflinePlayer payer = Bukkit.getOfflinePlayer(request.requesterId());
            if (plugin.vault() != null && plugin.vault().charge(payer, cost)) {
                request.recordCharge(cost);
                dirty = true;
                save();
                noticeRequester(request, "backup_restore_charged",
                        "&7Charged &f{AMOUNT}&7 for the approved restore.",
                        Vars.of("AMOUNT", money(cost)));
            } else {
                noticeRequester(request, "backup_restore_charge_failed",
                        "&cThe restore finished, but the fee of &f{AMOUNT}&c could not be collected.",
                        Vars.of("AMOUNT", money(cost)));
                if (staff != null) {
                    sendKey(staff, "backup_restore_charge_failed",
                            "&cThe restore finished, but the fee of &f{AMOUNT}&c could not be collected.",
                            Vars.of("AMOUNT", money(cost)));
                }
            }
        }
        noticeRequester(request, "backup_restore_done_you",
                "&aYour plot &f{PLOT}&a is back the way it was.",
                Vars.of("PLOT", request.plotName()));
    }

    private RestoreRequest resolvePending(Player staff, String token) {
        RestoreRequestQueue.Find found = queue.findPending(token);
        if (found.kind() == RestoreRequestQueue.FindKind.AMBIGUOUS) {
            sendKey(staff, "backup_restore_staff_ambiguous",
                    "&c{ID} matches more than one request. Use a longer id.",
                    Vars.of("ID", token == null ? "" : token));
            return null;
        }
        if (found.kind() != RestoreRequestQueue.FindKind.FOUND || found.request() == null) {
            sendKey(staff, "backup_restore_staff_missing",
                    "&cNo pending restore request matches &f{ID}&c.",
                    Vars.of("ID", token == null ? "" : token));
            return null;
        }
        long now = System.currentTimeMillis();
        if (found.request().expiredAt(now)) {
            for (RestoreRequest expired : queue.expire(now)) finishExpired(expired);
            sendKey(staff, "backup_restore_staff_expired",
                    "&eThat request expired before it could be reviewed.");
            return null;
        }
        return found.request();
    }

    private void finishExpired(RestoreRequest request) {
        if (request == null) return;
        refundRecorded(request);
        dirty = true;
        save();
        audit(null, "System", request, ledger("audit_restore_expired",
                "Restore request expired {ID}", Vars.of("ID", request.shortId())));
        noticeRequester(request, "backup_restore_expired_you",
                "&eYour restore request for &f{PLOT}&e expired before staff reviewed it.",
                Vars.of("PLOT", request.plotName()));
    }

    /**
     * Returns a recorded fee exactly once. The hold is cleared before the
     * payout so a repeated or overlapping terminal transition cannot pay it
     * twice. {@link Payouts#payOrQueue} deposits when it can and otherwise
     * queues a settlement, including when the requester is offline or the
     * provider rejects the deposit.
     */
    private void refundRecorded(RestoreRequest request) {
        if (request == null) return;
        double amount;
        synchronized (request) {
            amount = request.costCharged();
            if (!(amount > 0.0D) || !Double.isFinite(amount)) return;
            request.recordCharge(0.0D);
        }
        dirty = true;
        boolean paid = Payouts.payOrQueue(plugin, request.requesterId(), amount, "Restore request refund");
        if (paid || plugin.territoryLife() != null) {
            noticeRequester(request, "backup_restore_refunded",
                    "&7Refunded &f{AMOUNT}&7 because the restore did not finish.",
                    Vars.of("AMOUNT", money(amount)));
        }
    }

    /**
     * Takes the filing fee or refuses the request. A false {@code charge}
     * does not withdraw, so a refusal here leaves no partial hold and no ticket.
     */
    private SelfRestoreService.Attempt holdFee(Player player, double cost) {
        if (!economyReady()) {
            sendKey(player, "backup_restore_no_economy",
                    "&cThis restore has a fee of &f{AMOUNT}&c, but the economy is unavailable.",
                    Vars.of("AMOUNT", money(cost)));
            return new SelfRestoreService.Attempt.FeeRejected();
        }
        OfflinePlayer payer = Bukkit.getOfflinePlayer(player.getUniqueId());
        if (plugin.vault() == null || !plugin.vault().has(payer, cost) || !plugin.vault().charge(payer, cost)) {
            sendKey(player, "backup_restore_request_cannot_afford",
                    "&cA restore request costs &f{AMOUNT}&c.",
                    Vars.of("AMOUNT", money(cost)));
            return new SelfRestoreService.Attempt.FeeRejected();
        }
        return null;
    }

    private void notifyStaff(RestoreRequest request) {
        if (!plugin.getConfig().getBoolean("self_backup.staff_requests.notify_staff", true)) return;
        Map<String, String> ph = Vars.of(
                "PLAYER", request.requesterName(),
                "PLOT", request.plotName(),
                "ID", request.shortId());
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (online == null || !canReview(online)) continue;
            if (online.getUniqueId().equals(request.requesterId())) continue;
            plugin.runMain(online, () -> sendKey(online, "backup_restore_staff_notice",
                    "&e{PLAYER}&e asked to restore &f{PLOT}&e (&f{ID}&e). &f/agadmin restores", ph));
        }
    }

    private void noticeRequester(RestoreRequest request, String key, String fallback, Map<String, String> ph) {
        if (request == null || request.requesterId() == null) return;
        if (plugin.territoryLife() != null) {
            plugin.territoryLife().queueNoticeKey(request.requesterId(), key, fallback, ph);
            return;
        }
        Player online = Bukkit.getPlayer(request.requesterId());
        if (online != null) sendKey(online, key, fallback, ph);
    }

    /** Ledger text is resolved from the language packs, then stored on the audit row. */
    private String ledger(String key, String fallback, Map<String, String> placeholders) {
        String tr = Safe.get(() -> plugin.codex() != null ? plugin.codex().tr(key, placeholders) : null,
                null, "RestoreRequestService.ledger");
        return (tr != null && !tr.isBlank() && !tr.equalsIgnoreCase(key)) ? tr : apply(fallback, placeholders);
    }

    private void audit(Player actor, RestoreRequest request, String summary) {
        audit(actor == null ? null : actor.getUniqueId(),
                actor == null ? "System" : actor.getName(), request, summary);
    }

    private void audit(UUID actorId, String actorName, RestoreRequest request, String summary) {
        if (plugin.audit() == null || request == null) return;
        plugin.audit().record(AuditCategory.RESTORE_REQUEST, actorId,
                actorName == null ? "System" : actorName,
                request.plotName(), summary);
    }

    public boolean canReview(Player player) {
        return player != null && (player.hasPermission(PERMISSION) || plugin.isAdmin(player));
    }

    private boolean economyReady() {
        return plugin.vault() != null && plugin.vault().isEnabled();
    }

    private double requestCost() {
        return Math.max(0.0D, plugin.getConfig().getDouble("self_backup.staff_requests.cost", 0.0D));
    }

    /** {@code false} keeps the legacy charge-after-success path. */
    private boolean chargeOnRequest() {
        return plugin.getConfig().getBoolean("self_backup.staff_requests.charge_on_request", true);
    }

    private long expiryMillis() {
        long hours = plugin.getConfig().getLong("self_backup.request_expiry_hours", 72L);
        if (hours <= 0L) return 0L;
        return hours * 3_600_000L;
    }

    private static String plotName(Plot plot) {
        String name = plot.getPlotName();
        return name == null || name.isBlank() ? "plot" : name;
    }

    private String money(double amount) {
        if (plugin.eco() != null) {
            String formatted = plugin.eco().formatMoney(amount);
            if (formatted != null && !formatted.isBlank()) return formatted;
        }
        return EconomyManager.formatPlain(amount);
    }

    private void sendKey(CommandSender sender, String key, String fallback) {
        sendKey(sender, key, fallback, Vars.of());
    }

    private void sendKey(CommandSender sender, String key, String fallback, Map<String, String> placeholders) {
        if (sender == null) return;
        String tr = Safe.get(() -> {
            if (plugin.codex() == null) return null;
            return sender instanceof Player player
                    ? plugin.codex().tr(player, key, placeholders)
                    : plugin.codex().tr(key, placeholders);
        }, null, "RestoreRequestService.send");
        String msg = (tr != null && !tr.isBlank() && !tr.equalsIgnoreCase(key))
                ? tr : apply(fallback, placeholders);
        sender.sendMessage(ChatColor.translateAlternateColorCodes('&', msg));
    }

    private static String apply(String input, Map<String, String> placeholders) {
        if (input == null || placeholders == null || placeholders.isEmpty()) return input;
        String out = input;
        for (Map.Entry<String, String> entry : placeholders.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isEmpty()) continue;
            out = out.replace("{" + entry.getKey() + "}", entry.getValue() == null ? "" : entry.getValue());
        }
        return out;
    }
}
