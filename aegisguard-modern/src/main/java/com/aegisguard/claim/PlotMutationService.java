package com.aegisguard.claim;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.flags.TriState;
import com.aegisguard.protection.ProtectionPreset;
import org.bukkit.entity.Player;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * #133 — intent-level mutations for plot flags and member roles.
 *
 * <p>Each method re-checks the permission exactly as the GUI checked it,
 * mutates the plot, persists ({@code savePlot} + {@code setDirty}, or the
 * store-level role call that self-persists), writes the same audit entry the
 * GUI wrote, and returns an {@link Outcome} the caller maps to the same
 * player-facing message as before. No UI code lives here.
 */
public class PlotMutationService {

    public enum Outcome { OK, NO_PERMISSION, UNKNOWN_FLAG, HIERARCHY_DENIED, CAPACITY_FULL, NO_CHANGE }

    private final AegisGuard plugin;

    public PlotMutationService(AegisGuard plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------
    // Flags (PlotFlagsGUI)
    // ------------------------------------------------------------------

    /** Toggles a plot protection flag; owner/manage-flags only. */
    public Outcome setFlag(Player actor, Plot plot, String flagKey, boolean value) {
        if (flagKey == null || flagKey.isBlank()) return Outcome.UNKNOWN_FLAG;
        if (plot == null || !plot.canManageFlags(actor, plugin)) return Outcome.NO_PERMISSION;
        Boolean stored = rawFlags(plot).get(flagKey.toLowerCase(Locale.ROOT));
        if (stored != null && stored == value) return Outcome.NO_CHANGE;
        plot.setFlag(flagKey, value);
        persist(plot);
        return Outcome.OK;
    }

    /** Applies a protection preset (multi-flag write); owner/manage-flags only. */
    public Outcome applyPreset(Player actor, Plot plot, ProtectionPreset preset) {
        if (preset == null) return Outcome.UNKNOWN_FLAG;
        if (plot == null || !plot.canManageFlags(actor, plugin)) return Outcome.NO_PERMISSION;
        preset.apply(plot);
        persist(plot);
        return Outcome.OK;
    }

    // ------------------------------------------------------------------
    // Member roles (RolesGUI)
    // ------------------------------------------------------------------

    /** Assigns/changes a member's role; hierarchy-gated, capacity-checked. */
    public Outcome setRole(Player actor, Plot plot, UUID member, String role) {
        if (plot == null || member == null || role == null || role.isBlank()) return Outcome.NO_PERMISSION;
        if (!canManage(actor, plot)) return Outcome.NO_PERMISSION;
        if (!plot.canAssignRole(actor, role, plugin)) return Outcome.HIERARCHY_DENIED;

        String existing = plot.getRole(member);
        boolean alreadyCounted = existing != null
                && !existing.isBlank()
                && !existing.equalsIgnoreCase("visitor")
                && !existing.equalsIgnoreCase("default")
                && !existing.equalsIgnoreCase("none");
        if (!alreadyCounted && plot.isAtMemberCapacity()) return Outcome.CAPACITY_FULL;

        plugin.store().addPlayerRole(plot, member, role);
        return Outcome.OK;
    }

    /** Removes a member's role; store call self-persists. */
    public Outcome removeRole(Player actor, Plot plot, UUID member) {
        if (plot == null || member == null) return Outcome.NO_PERMISSION;
        if (!canManage(actor, plot) || !plot.canModifyMember(actor, member, plugin)) {
            return Outcome.NO_PERMISSION;
        }
        plugin.store().removePlayerRole(plot, member);
        return Outcome.OK;
    }

    /** Undoes the last role change; audits as the GUI did. */
    public Outcome undoRoleChange(Player actor, Plot plot) {
        if (plot == null || !canManage(actor, plot)) return Outcome.NO_PERMISSION;
        if (!plot.undoLastRoleChange()) return Outcome.NO_CHANGE;
        persist(plot);
        audit(actor, plot, "Undid last role change");
        return Outcome.OK;
    }

    /** Locks/unlocks a member; audits "lock {name}" / "unlock {name}". */
    public Outcome setMemberLocked(Player actor, Plot plot, UUID member, String memberName, boolean locked) {
        if (plot == null || member == null) return Outcome.NO_PERMISSION;
        if (!canManage(actor, plot)) return Outcome.NO_PERMISSION;
        boolean changed = locked ? plot.lockMember(member) : plot.unlockMember(member);
        if (!changed) return Outcome.NO_CHANGE;
        persist(plot);
        audit(actor, plot, (locked ? "lock " : "unlock ") + (memberName == null ? "Unknown" : memberName));
        return Outcome.OK;
    }

    /** Sets a per-role flag override (INHERIT/ALLOW/DENY); store call self-persists. */
    public Outcome setRoleFlag(Player actor, Plot plot, UUID member, String role, String flagKey, TriState state) {
        if (plot == null || role == null || flagKey == null) return Outcome.NO_PERMISSION;
        boolean visitors = "visitor".equalsIgnoreCase(role);
        if (member == null && !visitors) return Outcome.NO_PERMISSION;
        if (!canManage(actor, plot)) return Outcome.NO_PERMISSION;
        if (!visitors && !plot.canModifyMember(actor, member, plugin)) {
            return Outcome.NO_PERMISSION;
        }
        try {
            plugin.store().setRoleFlagState(plot, role, flagKey, state);
        } catch (NoSuchMethodError ignored) {}
        return Outcome.OK;
    }

    /**
     * Sets a per-member flag override (#216): member overrides sit above the
     * role layer, so hierarchy rules apply to the member being edited exactly
     * like any other member mutation. Audited like the GUI writes were.
     */
    public Outcome setMemberFlag(Player actor, Plot plot, UUID member, String flagKey, TriState state) {
        if (plot == null || member == null || flagKey == null) return Outcome.NO_PERMISSION;
        if (!canManage(actor, plot) || !plot.canModifyMember(actor, member, plugin)) {
            return Outcome.NO_PERMISSION;
        }
        try {
            plugin.store().setMemberFlagState(plot, member, flagKey, state);
        } catch (NoSuchMethodError ignored) {}
        audit(actor, plot, "member flag " + flagKey + "=" + state + " for " + member);
        return Outcome.OK;
    }

    /**
     * Sets a member nickname. Returns {@code NO_PERMISSION} on guard failure,
     * {@code NO_CHANGE} when the name was rejected (caller shows the invalid
     * message), or {@code OK}; the applied value is readable via
     * {@code plot.getRoleNickname(member)}.
     */
    public Outcome setRoleNickname(Player actor, Plot plot, UUID member, String nickname) {
        if (plot == null || member == null) return Outcome.NO_PERMISSION;
        if (!canManage(actor, plot) || !plot.canModifyMember(actor, member, plugin)) {
            return Outcome.NO_PERMISSION;
        }
        plot.setRoleNickname(member, nickname);
        if (plot.getRoleNickname(member) == null) return Outcome.NO_CHANGE;
        plugin.store().savePlot(plot);
        return Outcome.OK;
    }

    /** Clears a member nickname; saves the plot (no dirty flag, as before). */
    public Outcome clearRoleNickname(Player actor, Plot plot, UUID member) {
        if (plot == null || member == null) return Outcome.NO_PERMISSION;
        if (!canManage(actor, plot) || !plot.canModifyMember(actor, member, plugin)) {
            return Outcome.NO_PERMISSION;
        }
        plot.clearRoleNickname(member);
        plugin.store().savePlot(plot);
        return Outcome.OK;
    }

    // ------------------------------------------------------------------
    // Moderation (RealmCommands, ModerationGUI) — #185
    // ------------------------------------------------------------------

    /**
     * Bans a target: strips their role/guest pass and records the issuer.
     * Members with a role may only be banned by someone {@link Plot#canModifyMember
     * hierarchy-permitted} to edit them — a moderator can never strip a co-owner.
     */
    public Outcome ban(Player actor, Plot plot, UUID target) {
        if (plot == null || target == null) return Outcome.NO_PERMISSION;
        if (!canManage(actor, plot)) return Outcome.NO_PERMISSION;
        if (isProtectedTarget(actor, plot, target)) return Outcome.HIERARCHY_DENIED;
        if (holdsRole(plot, target) && !plot.canModifyMember(actor, target, plugin)) {
            return Outcome.HIERARCHY_DENIED;
        }
        if (plot.isBanned(target)) return Outcome.NO_CHANGE;
        plot.addBan(target, actor.getUniqueId());
        persist(plot);
        return Outcome.OK;
    }

    /**
     * Lifts a ban. A ban recorded against a higher-ranked issuer (or a legacy
     * ban with no recorded issuer, treated as owner-level) may only be lifted
     * by someone who outranks that issuer.
     */
    public Outcome unban(Player actor, Plot plot, UUID target) {
        if (plot == null || target == null) return Outcome.NO_PERMISSION;
        if (!canManage(actor, plot)) return Outcome.NO_PERMISSION;
        if (!plot.isBanned(target)) return Outcome.NO_CHANGE;
        if (!mayLiftBan(actor, plot, target)) return Outcome.HIERARCHY_DENIED;
        plot.removeBan(target);
        persist(plot);
        return Outcome.OK;
    }

    /** Pre-flight for kicking: same target guards as {@link #ban}. */
    public Outcome canKick(Player actor, Plot plot, UUID target) {
        if (plot == null || target == null) return Outcome.NO_PERMISSION;
        if (!canManage(actor, plot)) return Outcome.NO_PERMISSION;
        if (isProtectedTarget(actor, plot, target)) return Outcome.HIERARCHY_DENIED;
        if (holdsRole(plot, target) && !plot.canModifyMember(actor, target, plugin)) {
            return Outcome.HIERARCHY_DENIED;
        }
        return Outcome.OK;
    }

    /** Owner, server plots, self, and online bypass/OP players can never be targeted. */
    private boolean isProtectedTarget(Player actor, Plot plot, UUID target) {
        if (actor.getUniqueId().equals(target)
                || plot.isOwner(target)
                || Plot.SERVER_OWNER_UUID.equals(target)) return true;
        Player online = com.aegisguard.util.Safe.get(() -> org.bukkit.Bukkit.getPlayer(target), null, "moderation-target");
        return online != null && (online.hasPermission("aegis.admin.bypass") || online.isOp());
    }

    private boolean holdsRole(Plot plot, UUID target) {
        String role = plot.getRole(target);
        return role != null && !role.isBlank()
                && !role.equalsIgnoreCase("visitor")
                && !role.equalsIgnoreCase("default")
                && !role.equalsIgnoreCase("none");
    }

    private boolean mayLiftBan(Player actor, Plot plot, UUID target) {
        UUID issuer = plot.getBanIssuer(target);
        int actorPriority = plot.editorPriority(actor, plugin);
        if (issuer == null) {
            // Legacy bans have no recorded issuer — treat as owner-level:
            // only the owner, elevated staff, or a top-rank member may lift.
            return actorPriority >= plot.rolePriority("co_owner", plugin);
        }
        int issuerPriority = plot.isOwner(issuer) || !holdsRole(plot, issuer)
                ? plot.rolePriority("owner", plugin)
                : plot.rolePriority(plot.getRole(issuer), plugin);
        return actorPriority >= issuerPriority;
    }

    // ------------------------------------------------------------------

    private boolean canManage(Player actor, Plot plot) {
        return actor != null && plot.canManage(actor, plugin);
    }

    private Map<String, Boolean> rawFlags(Plot plot) {
        Map<String, Boolean> flags = plot.getFlags();
        return flags == null ? Map.of() : flags;
    }

    private void persist(Plot plot) {
        plugin.store().savePlot(plot);
        plugin.store().setDirty(true);
    }

    private void audit(Player actor, Plot plot, String detail) {
        if (plugin.audit() != null) {
            plugin.audit().record(com.aegisguard.audit.AuditCategory.ROLE_CHANGE,
                    actor, plot.getPlotName(), detail);
        }
    }
}
