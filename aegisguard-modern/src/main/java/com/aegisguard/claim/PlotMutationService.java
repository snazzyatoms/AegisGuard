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
        String state = value ? "on" : "off";
        record(actor, plot, "WARD_CHANGED", "activity_ward_changed",
                "Ward " + flagKey + " set to " + state + ".",
                Map.of("FLAG", flagKey, "STATE", state));
        audit(actor, plot, "flag " + flagKey + " -> " + state);
        return Outcome.OK;
    }

    /** Applies a protection preset (multi-flag write); owner/manage-flags only. */
    public Outcome applyPreset(Player actor, Plot plot, ProtectionPreset preset) {
        if (preset == null) return Outcome.UNKNOWN_FLAG;
        if (plot == null || !plot.canManageFlags(actor, plugin)) return Outcome.NO_PERMISSION;
        preset.apply(plot);
        persist(plot);
        String presetName = preset.name();
        record(actor, plot, "PRESET_APPLIED", "activity_preset_applied",
                "Preset " + presetName + " applied.",
                Map.of("PRESET", presetName));
        audit(actor, plot, "preset " + presetName);
        return Outcome.OK;
    }

    // ------------------------------------------------------------------
    // Member roles (RolesGUI)
    // ------------------------------------------------------------------

    /** Assigns/changes a member's role; hierarchy-gated, capacity-checked. */
    public Outcome setRole(Player actor, Plot plot, UUID member, String role) {
        if (plot == null || member == null || role == null || role.isBlank()) return Outcome.NO_PERMISSION;
        if (!canManage(actor, plot)) return Outcome.NO_PERMISSION;
        if (!plot.canModifyMember(actor, member, plugin)) return Outcome.HIERARCHY_DENIED;
        if (!plot.canAssignRole(actor, role, plugin)) return Outcome.HIERARCHY_DENIED;

        String existing = plot.getRole(member);
        boolean alreadyCounted = existing != null
                && !existing.isBlank()
                && !existing.equalsIgnoreCase("visitor")
                && !existing.equalsIgnoreCase("default")
                && !existing.equalsIgnoreCase("none");
        if (!alreadyCounted && plot.isAtMemberCapacity()) return Outcome.CAPACITY_FULL;

        tagRoleActor(plot, actor);
        plugin.store().addPlayerRole(plot, member, role);
        String memberName = memberName(member);
        record(actor, plot, "MEMBER_ROLE", "activity_member_role",
                memberName + " is now " + role + ".",
                Map.of("PLAYER", memberName, "ROLE", role));
        audit(actor, plot, "role " + memberName + " -> " + role);
        return Outcome.OK;
    }

    /** Removes a member's role; store call self-persists. */
    public Outcome removeRole(Player actor, Plot plot, UUID member) {
        if (plot == null || member == null) return Outcome.NO_PERMISSION;
        if (!canManage(actor, plot)) return Outcome.NO_PERMISSION;
        if (!plot.canModifyMember(actor, member, plugin)) return Outcome.HIERARCHY_DENIED;
        tagRoleActor(plot, actor);
        plugin.store().removePlayerRole(plot, member);
        String memberName = memberName(member);
        record(actor, plot, "MEMBER_REMOVED", "activity_member_removed",
                memberName + " was removed.",
                Map.of("PLAYER", memberName));
        audit(actor, plot, "removed member " + memberName);
        return Outcome.OK;
    }

    /** Tags who pressed the role button so a later undo can rank-check them (#241). */
    private void tagRoleActor(Plot plot, Player actor) {
        plot.tagRoleChangeActor(actor.getUniqueId(), plot.editorPriority(actor, plugin));
    }

    /**
     * Undoes the last role change by replaying it through the normal store path —
     * the same {@code canModifyMember}/{@code canAssignRole} gates as a fresh edit
     * apply, plus the undoing actor must outrank whoever made the change (#241).
     * The replay itself is recorded, so undoing an undo restores the change.
     */
    public Outcome undoRoleChange(Player actor, Plot plot) {
        if (plot == null || !canManage(actor, plot)) return Outcome.NO_PERMISSION;
        Plot.RoleChange last = plot.peekLastRoleChange();
        if (last == null) return Outcome.NO_CHANGE;
        java.util.UUID target = last.target();
        if (!java.util.Objects.equals(plot.getPlayerRoles().get(target), last.next())) {
            return Outcome.NO_CHANGE;
        }
        if (plot.isMemberLocked(target) || plot.isOwner(target)
                || !plot.canModifyMember(actor, target, plugin)) {
            return Outcome.HIERARCHY_DENIED;
        }
        if (last.previous() != null && !last.previous().isBlank()
                && !plot.canAssignRole(actor, last.previous(), plugin)) {
            return Outcome.HIERARCHY_DENIED;
        }
        int required = last.actorRank() >= 0 ? last.actorRank()
                : plot.rolePriority("owner", plugin);
        int editorRank = plot.editorPriority(actor, plugin);
        // A different known actor must strictly outrank whoever made the
        // change; the original actor may undo their own edit at the same
        // rank, and unknown-actor (system/legacy) records keep the old
        // at-or-above gate.
        boolean strict = last.actor() != null && actor != null
                && !actor.getUniqueId().equals(last.actor());
        if (strict ? editorRank <= required : editorRank < required) {
            return Outcome.HIERARCHY_DENIED;
        }

        boolean restoring = last.previous() != null && !last.previous().isBlank();
        tagRoleActor(plot, actor);
        // Non-bypass replay: fires PlotRoleChangeEvent, honours the member lock —
        // exactly what store().add/removePlayerRole does before persisting.
        if (restoring) plot.setRole(target, last.previous());
        else plot.removeRole(target);
        String now = plot.getPlayerRoles().get(target);
        boolean applied = restoring ? last.previous().equalsIgnoreCase(now) : now == null;
        if (!applied) return Outcome.NO_CHANGE; // lock or a cancelled PlotRoleChangeEvent
        plot.dropRoleChange(last);
        // The replay recorded its own history entry — consume it too, or a
        // second undo would silently redo the change.
        Plot.RoleChange tail = plot.peekLastRoleChange();
        if (tail != null && tail != last && java.util.Objects.equals(tail.target(), target)) {
            plot.dropRoleChange(tail);
        }
        persist(plot);
        audit(actor, plot, "Undid last role change");
        return Outcome.OK;
    }

    /** Locks/unlocks a member; audits "lock {name}" / "unlock {name}". */
    public Outcome setMemberLocked(Player actor, Plot plot, UUID member, String memberName, boolean locked) {
        if (plot == null || member == null) return Outcome.NO_PERMISSION;
        if (!canManage(actor, plot)) return Outcome.NO_PERMISSION;
        if (!plot.canModifyMember(actor, member, plugin)) return Outcome.HIERARCHY_DENIED;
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
        String stateName = state == null ? "INHERIT" : state.name();
        record(actor, plot, "ROLE_FLAG", "activity_role_flag",
                "Role " + role + ": " + flagKey + " -> " + stateName + ".",
                Map.of("ROLE", role, "FLAG", flagKey, "STATE", stateName));
        audit(actor, plot, "role flag " + role + " " + flagKey + " -> " + stateName);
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
        String memberName = memberName(member);
        record(actor, plot, "MEMBER_ROLE", "activity_member_nickname",
                memberName + " nicknamed " + nickname + ".",
                Map.of("PLAYER", memberName, "NAME", nickname));
        audit(actor, plot, "nickname " + memberName + " -> " + nickname);
        return Outcome.OK;
    }

    /** Clears a member nickname; saves the plot (no dirty flag, as before). */
    public Outcome clearRoleNickname(Player actor, Plot plot, UUID member) {
        if (plot == null || member == null) return Outcome.NO_PERMISSION;
        if (!canManage(actor, plot) || !plot.canModifyMember(actor, member, plugin)) {
            return Outcome.NO_PERMISSION;
        }
        String cleared = memberName(member);
        plot.clearRoleNickname(member);
        plugin.store().savePlot(plot);
        record(actor, plot, "MEMBER_ROLE", "activity_member_nickname",
                cleared + "'s nickname cleared.",
                Map.of("PLAYER", cleared, "NAME", ""));
        audit(actor, plot, "nickname " + cleared + " cleared");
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
        String targetName = memberName(target);
        record(actor, plot, "PLAYER_BANNED", "activity_player_banned",
                targetName + " was banned from the plot.",
                Map.of("PLAYER", targetName));
        audit(actor, plot, com.aegisguard.audit.AuditCategory.MODERATION, "banned " + targetName);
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
        String targetName = memberName(target);
        record(actor, plot, "PLAYER_UNBANNED", "activity_player_unbanned",
                targetName + "'s ban was lifted.",
                Map.of("PLAYER", targetName));
        audit(actor, plot, com.aegisguard.audit.AuditCategory.MODERATION, "unbanned " + targetName);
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

    /**
     * Records a completed kick in the owner-visible activity log and the staff
     * audit ledger. Called by the kick path after the target is teleported out.
     */
    public void logKick(Player actor, Plot plot, UUID target) {
        if (plot == null || target == null) return;
        String targetName = memberName(target);
        record(actor, plot, "PLAYER_KICKED", "activity_player_kicked",
                targetName + " was kicked from the plot.",
                Map.of("PLAYER", targetName));
        audit(actor, plot, com.aegisguard.audit.AuditCategory.MODERATION, "kicked " + targetName);
    }

    private void persist(Plot plot) {
        plugin.store().savePlot(plot);
        plugin.store().setDirty(true);
    }

    /** Writes one owner-visible activity entry; TYPE stays a program ID. */
    private void record(Player actor, Plot plot, String type, String detailsKey,
                        String englishFallback, Map<String, String> vars) {
        if (plugin.territoryLife() != null) {
            plugin.territoryLife().logKey(plot.getPlotId(),
                    actor == null ? null : actor.getUniqueId(),
                    type, detailsKey, englishFallback, vars);
        }
    }

    /** Display name for a member UUID; falls back to the short id for unseen players. */
    private String memberName(UUID member) {
        String name = com.aegisguard.util.Safe.get(() -> {
            org.bukkit.OfflinePlayer offline = org.bukkit.Bukkit.getOfflinePlayer(member);
            return offline == null ? null : offline.getName();
        }, null, "PlotMutationService.memberName");
        return name == null || name.isBlank()
                ? member.toString().substring(0, 8)
                : name;
    }

    private void audit(Player actor, Plot plot, String detail) {
        audit(actor, plot, com.aegisguard.audit.AuditCategory.ROLE_CHANGE, detail);
    }

    private void audit(Player actor, Plot plot, com.aegisguard.audit.AuditCategory category, String detail) {
        if (plugin.audit() != null) {
            plugin.audit().record(category, actor, plot.getPlotName(), detail);
        }
    }
}
