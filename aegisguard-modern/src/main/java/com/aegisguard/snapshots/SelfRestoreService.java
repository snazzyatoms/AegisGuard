package com.aegisguard.snapshots;

import com.aegisguard.AegisGuard;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The single owner self-restore path shared by /ag backup and the backup browser.
 * Self-restores only rewind community and cosmetic state (roles, members, bans,
 * passes, boards, greetings, particles) — never money, land size, sale or rent
 * state, or progression — and build restores keep live container contents, so a
 * player restore can never duplicate items, ClaimBlocks, or funds. Staff restores
 * through the admin tools keep the full scope set. A short cooldown
 * ({@code self_backup.restore_cooldown_minutes}) also applies.
 */
public final class SelfRestoreService {

    private final AegisGuard plugin;
    private final Map<UUID, Long> lastRestoreAt = new ConcurrentHashMap<>();

    SelfRestoreService(AegisGuard plugin) {
        this.plugin = plugin;
    }

    /** Milliseconds until this player may restore again; {@code <= 0} means they may. */
    public long cooldownRemainingMillis(UUID playerId) {
        long cooldownMs = Math.max(0L, plugin.getConfig()
                .getLong("self_backup.restore_cooldown_minutes", 10L)) * 60_000L;
        if (cooldownMs <= 0L || playerId == null) return 0L;
        return lastRestoreAt.getOrDefault(playerId, 0L) + cooldownMs - System.currentTimeMillis();
    }

    /** Starts the restore through the durable pipeline and stamps the cooldown on success. */
    public CompletableFuture<SnapshotManager.RestoreResult> run(UUID snapshotId, UUID playerId) {
        return plugin.snapshots().restoreAsync(snapshotId, playerId,
                        RestoreScope.selfService(
                                plugin.getConfig().getBoolean("self_backup.block_copies", false)))
                .whenComplete((result, error) -> {
                    if (error == null && result != null && result.dataRestored()) {
                        lastRestoreAt.put(playerId, System.currentTimeMillis());
                    }
                });
    }
}
