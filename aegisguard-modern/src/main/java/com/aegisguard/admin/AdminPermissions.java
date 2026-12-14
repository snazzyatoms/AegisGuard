package com.aegisguard.admin;

import org.bukkit.permissions.Permissible;

import java.util.Locale;

/**
 * /agadmin subcommand → permission node table (#229).
 *
 * The command itself only requires {@link #ACCESS} ({@code aegis.admin.access}),
 * which {@code aegis.admin} and every granular {@code aegis.admin.*} node grants
 * as a plugin.yml child — so a moderator given one leaf node can run just that
 * subcommand while ops keep everything. Subcommands not mapped here fall back
 * to {@code aegis.admin}: nothing becomes more open than it was.
 */
public final class AdminPermissions {

    /** Lets /agadmin run at all; every granular node grants it as a child. */
    public static final String ACCESS = "aegis.admin.access";

    /** The historical bundle — ops and old groups keep every ability. */
    public static final String ROOT = "aegis.admin";

    private AdminPermissions() { }

    /**
     * The node guarding a subcommand. Subcommands without a dedicated node
     * fall back to {@link #ROOT}; a few map to the node their handler already
     * enforced so split staff roles work end to end.
     */
    public static String nodeFor(String sub, String[] args) {
        if (sub == null) return ROOT;
        String action = args != null && args.length > 1 && args[1] != null
                ? args[1].toLowerCase(Locale.ROOT) : "";
        return switch (sub.toLowerCase(Locale.ROOT)) {
            // Dedicated nodes added by #229
            case "reload" -> "aegis.admin.reload";
            case "snapshot" -> "aegis.admin.snapshot";
            case "restore" -> "aegis.admin.restore";
            case "inspect" -> "aegis.admin.inspect";
            case "plots" -> "aegis.admin.plots";
            case "health" -> "aegis.admin.health";
            case "network" -> ("broadcast".equals(action) || "bc".equals(action))
                    ? "aegis.admin.network.broadcast" : "aegis.admin.network";
            // Pre-existing leaf nodes the handlers already check — mapping them
            // lets a single leaf node unlock its subcommand on its own.
            case "audit" -> "aegis.admin.audit";
            case "migrate" -> "aegis.admin.migrate";
            case "rentals" -> "aegis.admin.rentals";
            case "discover" -> "aegis.admin.discovery";
            case "activity" -> "aegis.admin.activity";
            case "restores", "restorequeue" -> "aegis.admin.restorequeue";
            case "season" -> "aegis.admin.season";
            case "skill" -> "aegis.admin.skill";
            case "staffchat", "sc" -> "aegis.admin.staffchat";
            case "discord" -> "aegis.admin.discord";
            case "wand" -> "aegis.admin.wand";
            case "bypass" -> "aegis.admin.bypass";
            case "merge" -> "aegis.admin.merge";
            case "manage", "setowner", "heir" -> "aegis.admin.manage";
            case "claim" -> "aegis.serverzone.manage";
            case "convert" -> "aegis.convert";
            case "blocks" -> "get".equals(action)
                    ? "aegis.admin.blocks.view" : "aegis.admin.blocks.manage";
            case "doctor" -> "repair".equals(action)
                    ? "aegis.admin.doctor.repair" : ROOT;
            default -> ROOT;
        };
    }

    /**
     * Whether the sender may run the subcommand: the mapped node, or any of its
     * alternate grants (overlap nodes some handlers accept side by side).
     */
    public static boolean canUse(Permissible who, String sub, String[] args) {
        if (who == null) return false;
        String node = nodeFor(sub, args);
        if (who.hasPermission(node)) return true;
        return switch (node) {
            // Broadcast pre-dates its dedicated node — keep the old grant valid.
            case "aegis.admin.network.broadcast" -> who.hasPermission("aegis.admin.broadcast");
            // Server-zone managers merge and claim without the admin bundle.
            case "aegis.admin.merge", "aegis.serverzone.manage" ->
                    who.hasPermission("aegis.admin.merge")
                            || who.hasPermission("aegis.serverzone.manage")
                            || who.hasPermission("aegis.admin.manage");
            default -> false;
        };
    }
}
