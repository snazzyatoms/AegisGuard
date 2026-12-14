package com.aegisguard.selection;

import com.aegisguard.AegisGuard;
import com.aegisguard.claimblocks.ClaimBlockManager;
import com.aegisguard.economy.ChargeMode;
import com.aegisguard.economy.ClaimPricingCalculator;
import com.aegisguard.economy.CurrencyType;
import org.bukkit.entity.Player;

/**
 * Resolves the radius a no-argument quick-claim should actually use (#227):
 * the configured default clamped by the world radius limit, the first-claim
 * area cap, and what the player can afford under the active claiming economy.
 * An explicit radius argument never goes through here — it keeps the normal
 * validation and denial messages.
 */
public final class QuickClaimSizing {

    /**
     * The resolved radius, its square area in blocks, and the lang key of the
     * reason the radius was reduced (null when the default stands).
     */
    public record Result(int radius, long area, String reasonKey) {
        public boolean reduced() { return reasonKey != null; }
    }

    private final AegisGuard plugin;

    public QuickClaimSizing(AegisGuard plugin) {
        this.plugin = plugin;
    }

    public Result effectiveRadius(Player player, int requestedRadius) {
        int radius = Math.max(1, requestedRadius);
        String reason = null;

        int worldMax = worldMaxRadius(player);
        if (worldMax < radius) {
            radius = worldMax;
            reason = "quickclaim_reason_world";
        }

        int firstClaim = firstClaimRadius(player);
        if (firstClaim < radius) {
            radius = firstClaim;
            reason = "quickclaim_reason_first_claim";
        }

        int affordable = affordableRadius(player, radius);
        if (affordable < radius) {
            radius = affordable;
            reason = "quickclaim_reason_balance";
        }

        // A radius below the configured minimum can never produce a legal
        // claim, so the attempt floors at it. When the floor restores the
        // requested radius the result is not a reduction and needs no reason.
        radius = Math.max(radius, minRadius(player));
        if (radius >= Math.max(1, requestedRadius)) reason = null;
        return new Result(radius, area(radius), reason);
    }

    public static long area(int radius) {
        long side = 2L * Math.max(0, radius) + 1L;
        return side * side;
    }

    private int worldMaxRadius(Player player) {
        if (plugin.cfg() == null) return Integer.MAX_VALUE;
        int max = plugin.cfg().getWorldMaxRadius(player == null ? null : player.getWorld());
        return Math.max(1, max);
    }

    private int minRadius(Player player) {
        if (plugin.cfg() == null) return 1;
        return Math.max(1, plugin.cfg().getWorldMinRadius(player == null ? null : player.getWorld()));
    }

    /**
     * The largest radius a first claim may take ({@code floor((floor(sqrt(
     * maxArea)) - 1) / 2)}, so 100 → radius 4 = 9×9 = 81), or unbounded when
     * the cap is disabled, claim blocks are off, or the player already claimed
     * or bypasses. Mirrors the check in {@code SelectionService}.
     */
    private int firstClaimRadius(Player player) {
        if (plugin.cfg() == null || !plugin.cfg().isFirstClaimLimitEnabled()) return Integer.MAX_VALUE;
        if (plugin.cfg().raw() == null
                || !plugin.cfg().raw().getBoolean("claim_blocks.enabled", true)) return Integer.MAX_VALUE;
        ClaimBlockManager blocks = plugin.getClaimBlockManager();
        if (blocks == null || player == null) return Integer.MAX_VALUE;
        if (player.hasPermission("aegis.admin.bypass-limits")) return Integer.MAX_VALUE;
        if (blocks.getOrCreate(player.getUniqueId()).hasClaimedStarter()) return Integer.MAX_VALUE;
        long maxArea = plugin.cfg().getFirstClaimLimitMaxArea();
        if (maxArea <= 0) return 0;
        return Math.max(0, (int) ((Math.floor(Math.sqrt((double) maxArea)) - 1) / 2));
    }

    /**
     * The largest radius up to {@code requested} whose cost the player can
     * pay, mirroring the {@code handleClaim} economy split: ClaimBlocks win
     * when enabled, Vault only when it is the sole economy, nothing otherwise.
     */
    private int affordableRadius(Player player, int requested) {
        if (plugin.cfg() == null || plugin.cfg().raw() == null || player == null) return requested;
        boolean useVault = plugin.cfg().raw().getBoolean("economy.enabled", true)
                && plugin.cfg().raw().getBoolean("economy.use_vault", true)
                && plugin.eco() != null
                && plugin.eco().isVaultEnabled();
        boolean useClaimBlocks = plugin.cfg().raw().getBoolean("claim_blocks.enabled", true)
                && plugin.getClaimBlockManager() != null;

        if (!useClaimBlocks && !useVault) return requested;

        for (int r = requested; r >= 1; r--) {
            if (useClaimBlocks) {
                if (plugin.getClaimBlockManager().canAfford(player.getUniqueId(), claimBlockCost(area(r)))) {
                    return r;
                }
            } else if (plugin.eco().has(player, vaultCost(area(r)),
                    CurrencyType.VAULT, ChargeMode.REFUNDABLE)) {
                return r;
            }
        }
        return 0;
    }

    /** Claim-block price of an area under the active pricing rules (#228 previews show this). */
    public long claimBlockCost(long area) {
        ClaimPricingCalculator pricing = plugin.getPricingCalculator();
        if (pricing != null && pricing.isEnabled()) {
            return pricing.calculateClaimBlockCost(area);
        }
        return area;
    }

    /** Vault price of an area under the active pricing rules (#228 previews show this). */
    public double vaultCost(long area) {
        ClaimPricingCalculator pricing = plugin.getPricingCalculator();
        if (pricing != null && pricing.isEnabled()) {
            return pricing.calculateClaimCost(area);
        }
        return plugin.cfg().raw().getDouble("economy.claim_cost", 100.0);
    }
}
