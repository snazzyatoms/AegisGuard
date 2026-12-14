package com.aegisguard.selection;

import com.aegisguard.AegisGuard;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.UUID;

/**
 * Shared per-player claim-cap check for every path that hands a player a new
 * plot: claiming, buying, and auction wins already enforce it; transfers did
 * not (#226), which let alt accounts farm capped first claims and gift the
 * land to a main account.
 */
public final class ClaimLimits {

    private ClaimLimits() { }

    /** The recipient-side transfer cap toggle ({@code transfer.enforce_claim_limit}). */
    public static boolean transferClaimLimitEnabled(AegisGuard plugin) {
        return plugin == null || plugin.cfg() == null || plugin.cfg().raw() == null
                || plugin.cfg().raw().getBoolean("transfer.enforce_claim_limit", true);
    }

    /** The world's claim cap ({@code claims.max_claims_per_player} and per-world overrides). */
    public static int maxClaims(AegisGuard plugin, World world) {
        return plugin == null || plugin.cfg() == null ? 0 : plugin.cfg().getWorldMaxClaims(world);
    }

    /**
     * Whether {@code recipient} may take ownership of one more plot in
     * {@code world}: under the cap, or past it while online with the admin or
     * limits-bypass permission. An offline recipient gets only the numeric
     * check — permission lookups are not safe offline.
     */
    public static boolean canReceive(AegisGuard plugin, UUID recipient, World world) {
        if (plugin == null || recipient == null) return true;
        int max = maxClaims(plugin, world);
        if (max <= 0) return true;
        if (plugin.store() == null
                || plugin.store().getPlots(recipient).size() < max) return true;
        Player online = Bukkit.getPlayer(recipient);
        return online != null
                && (plugin.isAdmin(online) || online.hasPermission("aegis.admin.bypass-limits"));
    }
}
