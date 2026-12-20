package com.aegisguard.snapshots;

import com.aegisguard.util.Log;
import com.aegisguard.util.Vars;
import com.aegisguard.AegisGuard;
import com.aegisguard.util.Safe;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * The single owner self-restore path shared by /ag backup and the backup browser.
 * Self-restores only rewind community and cosmetic state (roles, members, bans,
 * passes, boards, greetings, particles) — never money, land size, sale or rent
 * state, or progression — and build restores keep live container contents, so a
 * player restore can never duplicate items, ClaimBlocks, or funds. Staff restores
 * through the admin tools keep the full scope set. A short cooldown
 * ({@code self_backup.restore_cooldown_minutes}) also applies.
 *
 * <p>{@code self_backup.restore_mode} is read here. {@code self} runs immediately.
 * {@code staff} files a {@link RestoreRequest} and {@link #run(UUID, UUID)} refuses
 * to execute. An approved ticket uses {@link #runApproved(UUID, UUID)}, which is
 * the same safe scope and cooldown stamp as self mode.
 */
public final class SelfRestoreService {

    /**
     * What a player-facing restore attempt did. Execution, when it happens, is
     * always {@link #execute(UUID, UUID)} with {@link RestoreScope#selfService}.
     */
    public sealed interface Attempt {
        record Started(CompletableFuture<SnapshotManager.RestoreResult> future) implements Attempt {}
        record Queued(RestoreRequest request, boolean replaced) implements Attempt {}
        record Duplicate(RestoreRequest existing) implements Attempt {}
        record Cooldown(long remainingMillis) implements Attempt {}
        record Unavailable() implements Attempt {}
        /**
         * The filing fee could not be held, so no request was stored.
         * {@link RestoreRequestService} already told the player why.
         */
        record FeeRejected() implements Attempt {}
    }

    private final AegisGuard plugin;
    private final Log log;
    private final com.aegisguard.util.CooldownMap<UUID> lastRestoreAt = new com.aegisguard.util.CooldownMap<>();

    SelfRestoreService(AegisGuard plugin) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "SelfRestore");
    }

    /** {@code true} when owner restores must be filed for staff instead of run immediately. */
    public boolean staffMode() {
        return "staff".equalsIgnoreCase(
                plugin.getConfig().getString("self_backup.restore_mode", "self"));
    }

    /** Milliseconds until this player may restore again; {@code <= 0} means they may. */
    public long cooldownRemainingMillis(UUID playerId) {
        long cooldownMs = Math.max(0L, plugin.getConfig()
                .getLong("self_backup.restore_cooldown_minutes", 10L)) * 60_000L;
        if (cooldownMs <= 0L || playerId == null) return 0L;
        return lastRestoreAt.remaining(playerId, cooldownMs);
    }

    /**
     * Player entry used by /ag backup and the backup browser.
     * Staff mode files a request. Self mode runs {@link #run(UUID, UUID)}.
     */
    public Attempt attempt(Player player, com.aegisguard.data.Plot plot, ClaimSnapshot snapshot) {
        if (player == null || plot == null || snapshot == null || snapshot.getSnapshotId() == null) {
            return new Attempt.Unavailable();
        }
        // Self-restore is owner-only: co-owners and the moderator role manage a
        // plot but must not rewind its state, and a seller must not touch a plot
        // they no longer own.
        if (!plot.isOwner(player.getUniqueId())) {
            return new Attempt.Unavailable();
        }
        if (staffMode()) {
            RestoreRequestService requests = plugin.restoreRequests();
            if (requests == null) return new Attempt.Unavailable();
            return requests.file(player, plot, snapshot);
        }
        long remaining = cooldownRemainingMillis(player.getUniqueId());
        if (remaining > 0L) return new Attempt.Cooldown(remaining);
        return new Attempt.Started(run(snapshot.getSnapshotId(), player.getUniqueId()));
    }

    /**
     * Direct player execution. Refuses while restore mode is staff so a caller
     * cannot skip the approval queue. Approved tickets use {@link #runApproved}.
     */
    public CompletableFuture<SnapshotManager.RestoreResult> run(UUID snapshotId, UUID playerId) {
        if (staffMode()) {
            log.warn("log_selfrestore_staff_blocked", "Blocked a direct self-restore while restore_mode is staff.");
            return CompletableFuture.completedFuture(null);
        }
        return execute(snapshotId, playerId);
    }

    /**
     * Staff-approved owner restore. Same safe scope and success cooldown as self mode.
     * The optional request fee is settled by {@link RestoreRequestService}, not here.
     */
    public CompletableFuture<SnapshotManager.RestoreResult> runApproved(UUID snapshotId, UUID playerId) {
        return execute(snapshotId, playerId);
    }

    /** Tells the acting player what {@link #attempt} did. */
    public void announce(Player player, Attempt attempt) {
        if (player == null || attempt == null) return;
        switch (attempt) {
            case Attempt.Started started -> {
                sendKey(player, "backup_restoring", "&7Restoring your plot from the snapshot…");
                started.future().whenComplete((result, error) -> plugin.runMain(player, () -> {
                    if (error != null || result == null || !result.dataRestored()) {
                        sendKey(player, "backup_restore_failed",
                                "&cThe restore did not complete — staff can check the Audit Ledger.");
                        return;
                    }
                    sendKey(player, "backup_restored", "&aYour plot is back the way it was.");
                }));
            }
            case Attempt.Queued queued -> {
                Map<String, String> ph = Vars.of(
                        "PLOT", queued.request().plotName(),
                        "ID", queued.request().shortId());
                if (queued.replaced()) {
                    sendKey(player, "backup_restore_replaced",
                            "&eReplaced your earlier request for &f{PLOT}&e. Staff will review &f{ID}&e.", ph);
                } else {
                    sendKey(player, "backup_restore_queued",
                            "&aRestore request filed for &f{PLOT}&a. Staff will review it. &7Id &f{ID}&7.", ph);
                }
            }
            case Attempt.Duplicate duplicate -> sendKey(player, "backup_restore_duplicate",
                    "&eA restore of that point is already waiting for staff. Id &f{ID}&e.",
                    Vars.of("ID", duplicate.existing().shortId()));
            case Attempt.Cooldown cooldown -> sendKey(player, "backup_restore_cooldown",
                    "&eYou can restore again in &f{MINUTES}&e minute(s).",
                    Vars.of("MINUTES", String.valueOf(Math.max(1L, cooldown.remainingMillis() / 60_000L))));
            case Attempt.Unavailable ignored -> sendKey(player, "backup_restore_unavailable",
                    "&cRestore requests are unavailable right now.");
            case Attempt.FeeRejected ignored -> {
                // RestoreRequestService already sent the fee refusal.
            }
        }
    }

    /** Starts the restore through the durable pipeline and stamps the cooldown on success. */
    private CompletableFuture<SnapshotManager.RestoreResult> execute(UUID snapshotId, UUID playerId) {
        // Re-verify ownership at execution time — an approved request may outlive
        // a sale or transfer, and the snapshot must belong to the requester.
        ClaimSnapshot snapshot = plugin.snapshots().getSnapshot(snapshotId);
        com.aegisguard.data.Plot live = snapshot == null ? null
                : plugin.store().getPlotById(snapshot.getPlotId());
        if (snapshot == null || playerId == null
                || !playerId.equals(snapshot.getOwner())
                || (live != null && !live.isOwner(playerId))) {
            log.warn("log_selfrestore_nonowner_blocked", "Blocked a self-restore by a non-owner{PLAYER} of snapshot {SNAPSHOT}.", "PLAYER", playerId == null ? "" : " " + playerId, "SNAPSHOT", String.valueOf(snapshotId));
            return CompletableFuture.completedFuture(new SnapshotManager.RestoreResult(
                    snapshotId, snapshot == null ? null : snapshot.getPlotId(),
                    SnapshotManager.RestoreStatus.FAILED, null,
                    "Not authorized: only the plot owner may self-restore"));
        }
        return plugin.snapshots().restoreAsync(snapshotId, playerId,
                        RestoreScope.selfService(
                                plugin.getConfig().getBoolean("self_backup.block_copies", false)))
                .whenComplete((result, error) -> {
                    if (error == null && result != null && result.dataRestored()) {
                        lastRestoreAt.mark(playerId);
                    }
                });
    }

    private void sendKey(CommandSender sender, String key, String fallback) {
        sendKey(sender, key, fallback, Collections.emptyMap());
    }

    private void sendKey(CommandSender sender, String key, String fallback, Map<String, String> placeholders) {
        String tr = Safe.get(() -> (plugin.codex() != null && sender instanceof Player player)
                ? plugin.codex().tr(player, key, placeholders) : null,
                null, "SelfRestoreService.send");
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
