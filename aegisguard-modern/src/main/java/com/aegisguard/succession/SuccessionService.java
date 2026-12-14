package com.aegisguard.succession;

import com.aegisguard.AegisGuard;
import com.aegisguard.audit.AuditCategory;
import com.aegisguard.data.Plot;
import com.aegisguard.territory.OwnershipChange;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Guardian Succession: co-owner locks, heir inactivity, transfer cooldown + rollback window.
 */
public final class SuccessionService {

    /** Why a rollback row exists — the two flows share the window but not the rule (#240). */
    public enum Kind { GIFT, SUCCESSION }

    /** assume()/rollback() outcome so callers can send the right denial key. */
    public enum Outcome { DONE, DENIED, STAFF_ONLY, BUSY }

    public record PendingRollback(UUID plotId, UUID previousOwner, String previousOwnerName,
                                  UUID newOwner, long completedAtMs, Kind kind) {}

    private final AegisGuard plugin;
    private final com.aegisguard.util.CooldownMap<UUID> lastTransferAt = new com.aegisguard.util.CooldownMap<>();
    private final Map<UUID, PendingRollback> pending = new ConcurrentHashMap<>();

    public SuccessionService(AegisGuard plugin) {
        this.plugin = plugin;
    }

    public boolean enabled() {
        return plugin.modules() != null && plugin.modules().on(com.aegisguard.config.Modules.Id.SUCCESSION)
                && plugin.getConfig().getBoolean("succession.enabled", true);
    }

    public long inactivityDays() {
        return Math.max(1L, plugin.getConfig().getLong("succession.inactivity_days", 30L));
    }

    public long transferCooldownMs() {
        return Math.max(0L, plugin.getConfig().getLong("succession.transfer_cooldown_seconds", 3600L)) * 1000L;
    }

    public long rollbackWindowMs() {
        return Math.max(0L, plugin.getConfig().getLong("succession.rollback_window_seconds", 300L)) * 1000L;
    }

    public static boolean isInactive(long lastSeenMs, long nowMs, long inactivityDays) {
        if (lastSeenMs <= 0L) return false;
        return nowMs - lastSeenMs >= inactivityDays * 86_400_000L;
    }

    public static long remainingCooldownMs(long lastTransferMs, long nowMs, long cooldownMs) {
        if (lastTransferMs <= 0L || cooldownMs <= 0L) return 0L;
        return Math.max(0L, (lastTransferMs + cooldownMs) - nowMs);
    }

    public long remainingTransferCooldown(UUID plotId) {
        return lastTransferAt.remaining(plotId, transferCooldownMs());
    }

    public boolean canTransferNow(Plot plot) {
        if (plot == null) return false;
        if (!enabled()) return true;
        return remainingTransferCooldown(plot.getPlotId()) <= 0L;
    }

    public void recordTransfer(Plot plot, UUID previousOwner, String previousName, UUID newOwner,
                               Player actor, Kind kind) {
        if (plot == null || newOwner == null) return;
        long now = System.currentTimeMillis();
        lastTransferAt.mark(plot.getPlotId());
        pending.put(plot.getPlotId(), new PendingRollback(plot.getPlotId(), previousOwner,
                previousName == null ? "Unknown" : previousName, newOwner, now,
                kind == null ? Kind.GIFT : kind));
        if (plugin.audit() != null && actor != null) {
            plugin.audit().record(AuditCategory.OWNERSHIP_TRANSFER, actor, plot.getPlotName(),
                    "Transferred to " + newOwner);
        }
    }

    public PendingRollback pendingRollback(UUID plotId) {
        PendingRollback row = pending.get(plotId);
        if (row == null) return null;
        if (System.currentTimeMillis() - row.completedAtMs() > rollbackWindowMs()) {
            pending.remove(plotId);
            return null;
        }
        return row;
    }

    /** The window exists so staff can undo a bad handoff — a gifter is not staff (#240). */
    private boolean allowPreviousOwnerOnGift() {
        return plugin.getConfig().getBoolean("succession.rollback.allow_previous_owner_on_gift", false);
    }

    private boolean keepBansOnAssume() {
        return plugin.getConfig().getBoolean("succession.keep_bans_on_assume", true);
    }

    private boolean keepMembersOnAssume() {
        return plugin.getConfig().getBoolean("succession.keep_members_on_assume", false);
    }

    /** Who may undo a recorded transfer — pinned by the kind matrix test. */
    public static boolean mayRollback(Kind kind, boolean isStaff, boolean isPreviousOwner,
                                      boolean allowPreviousOwnerOnGift) {
        if (kind == Kind.GIFT) {
            return isStaff || (allowPreviousOwnerOnGift && isPreviousOwner);
        }
        return isPreviousOwner || isStaff;
    }

    private boolean mayRollback(UUID actorId, PendingRollback row, boolean isStaff) {
        return row != null && actorId != null
                && mayRollback(row.kind(), isStaff, actorId.equals(row.previousOwner()),
                        allowPreviousOwnerOnGift());
    }

    public Outcome rollback(Player actor, Plot plot) {
        if (!enabled() || actor == null || plot == null) return Outcome.DENIED;
        PendingRollback row = pendingRollback(plot.getPlotId());
        if (row == null) return Outcome.DENIED;
        boolean staff = plugin.isAdmin(actor) || actor.hasPermission("aegis.admin.succession.rollback");
        if (!mayRollback(actor.getUniqueId(), row, staff)) {
            return row.kind() == Kind.GIFT ? Outcome.STAFF_ONLY : Outcome.DENIED;
        }
        // The rollback window only protects the immediate transfer — if the plot
        // has already moved on to a third party (a resale), undoing now would
        // claw it back from an uninvolved owner.
        if (!row.newOwner().equals(plot.getOwner())) {
            pending.remove(plot.getPlotId());
            return Outcome.DENIED;
        }
        OwnershipChange.Result res = plugin.ownershipChange() == null ? OwnershipChange.Result.BUSY
                : plugin.ownershipChange().change(plot, row.previousOwner(), row.previousOwnerName(),
                        actor.getUniqueId(),
                        row.kind() == Kind.GIFT ? OwnershipChange.Reason.GIFT : OwnershipChange.Reason.SUCCESSION,
                        new OwnershipChange.Options(keepBansOnAssume(), keepMembersOnAssume()));
        if (res != OwnershipChange.Result.DONE) return Outcome.BUSY;
        if (plugin.territoryLife() != null) {
            plugin.territoryLife().queueNoticeKey(row.newOwner(), "succession_rollback_recipient_notice",
                    "&e{PLAYER} rolled back the transfer of &f{PLOT}&e; you no longer own it.",
                    com.aegisguard.util.Vars.of("PLAYER", actor.getName(), "PLOT", plot.getPlotName()));
        }
        if (plugin.territoryLife() != null) {
            // The refund-payer migration reads this handoff evidence (#212).
            plugin.territoryLife().logKey(plot.getPlotId(), actor.getUniqueId(),
                    "OWNERSHIP_TRANSFER_SETTLE",
                    "activity_detail_transfer_settle",
                    "Ownership transfer rolled back to " + row.previousOwnerName() + ".",
                    com.aegisguard.util.Vars.of());
        }
        pending.remove(plot.getPlotId());
        if (plugin.audit() != null) {
            plugin.audit().record(AuditCategory.OWNERSHIP_TRANSFER, actor, plot.getPlotName(),
                    "Rolled back ownership transfer");
        }
        return Outcome.DONE;
    }

    public boolean ownerInactive(Plot plot) {
        if (plot == null || plot.getOwner() == null) return false;
        OfflinePlayer owner = Bukkit.getOfflinePlayer(plot.getOwner());
        long last = owner.getLastPlayed();
        if (last <= 0L) last = plot.getLastUpkeepPayment();
        return isInactive(last, System.currentTimeMillis(), inactivityDays());
    }

    public boolean canAssume(Player player, Plot plot) {
        if (!enabled() || player == null || plot == null) return false;
        UUID heir = plot.getHeir();
        if (heir == null || !heir.equals(player.getUniqueId())) return false;
        if (plot.isOwner(player.getUniqueId())) return false;
        return ownerInactive(plot);
    }

    public Outcome assume(Player player, Plot plot) {
        if (!canAssume(player, plot)) return Outcome.DENIED;
        UUID previous = plot.getOwner();
        String previousName = plot.getOwnerName();
        OwnershipChange.Result res = plugin.ownershipChange() == null ? OwnershipChange.Result.BUSY
                : plugin.ownershipChange().change(plot, player.getUniqueId(), player.getName(),
                        player.getUniqueId(), OwnershipChange.Reason.SUCCESSION,
                        new OwnershipChange.Options(keepBansOnAssume(), keepMembersOnAssume()));
        if (res != OwnershipChange.Result.DONE) return Outcome.BUSY;
        if (previous != null) {
            plot.setRole(previous, "co_owner", true);
            plot.lockMember(previous);
        }
        plot.setHeir(null);
        plugin.store().savePlot(plot);
        if (plugin.territoryLife() != null) {
            // The refund-payer migration reads this handoff evidence (#212).
            plugin.territoryLife().logKey(plot.getPlotId(), player.getUniqueId(),
                    "OWNERSHIP_TRANSFER_SETTLE",
                    "activity_detail_transfer_settle",
                    "Heir " + player.getName() + " assumed ownership from " + previousName + ".",
                    com.aegisguard.util.Vars.of());
        }
        recordTransfer(plot, previous, previousName, player.getUniqueId(), player, Kind.SUCCESSION);
        return Outcome.DONE;
    }
}
