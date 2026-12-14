package com.aegisguard.economy;

import com.aegisguard.AegisGuard;
import org.bukkit.configuration.file.FileConfiguration;

/**
 * ClaimPricingCalculator - v1.2.5+
 * 
 * Implements "Fairer Initial Pricing" model:
 * - Creating a massive initial claim no longer bypasses expansion costs.
 * - Base price covers 1 chunk (16x16 = 256 blocks).
 * - Every additional block beyond the first chunk is charged at the expansion rate.
 * 
 * Formula:
 *   totalCost = baseCost + max(0, area - baseArea) * expansionRatePerBlock
 * 
 * Example (with defaults):
 *   - Base cost: $100 (covers 256 blocks / 1 chunk)
 *   - Expansion rate: $10 per block
 *   - Claim 1000 blocks: $100 + (1000 - 256) * $10 = $100 + $7,440 = $7,540
 *   - Claim 256 blocks: $100 + 0 = $100
 *   - Claim 100 blocks: $100 (still pays base, even if under threshold)
 */
public class ClaimPricingCalculator {

    // Default chunk size (Minecraft standard)
    public static final int CHUNK_SIZE = 16;
    public static final long DEFAULT_BASE_AREA = CHUNK_SIZE * CHUNK_SIZE; // 256 blocks

    private final AegisGuard plugin;

    /**
     * Cached config values, published as one immutable snapshot. Readers take a
     * single volatile read so a reload on the async worker can never leave a
     * claim priced from a mix of old and new settings (#232 Codex).
     */
    private volatile PricingSettings settings;

    private record PricingSettings(
            boolean fairPricingEnabled,
            double baseCost,
            long baseArea,
            double expansionRatePerBlock,
            boolean scaleBaseWithArea,
            double minimumCost) {}

    public ClaimPricingCalculator(AegisGuard plugin) {
        this.plugin = plugin;
        reload();
    }

    /**
     * Reload pricing configuration from config.yml.
     * Call this after /agadmin reload.
     */
    public void reload() {
        FileConfiguration cfg = plugin.cfg().raw();

        boolean fair = cfg.getBoolean("economy.fair_pricing.enabled", true);
        double base = cfg.getDouble("economy.fair_pricing.base_cost",
                cfg.getDouble("economy.claim_cost", 100.0));
        long area = cfg.getLong("economy.fair_pricing.base_area", DEFAULT_BASE_AREA);
        if (area <= 0) area = DEFAULT_BASE_AREA;
        double rate = cfg.getDouble("economy.fair_pricing.expansion_rate_per_block",
                cfg.getDouble("economy.expansion_cost_per_block",
                        cfg.getDouble("economy.resize_cost_per_block", 10.0)));
        boolean scale = cfg.getBoolean("economy.fair_pricing.scale_base_with_area", false);
        double min = cfg.getDouble("economy.fair_pricing.minimum_cost", 10.0);

        this.settings = new PricingSettings(fair, base, area, rate, scale, min);
    }

    // -------------------------------------------------------------------------
    // PUBLIC API
    // -------------------------------------------------------------------------

    /**
     * Check if fair pricing is enabled.
     */
    public boolean isEnabled() {
        return settings.fairPricingEnabled;
    }

    /**
     * Calculate the total cost for an initial claim of the given area.
     * 
     * @param area Total blocks in the claim (width * length)
     * @return The monetary cost for this claim
     */
    public double calculateClaimCost(long area) {
        PricingSettings s = settings;
        if (!s.fairPricingEnabled) {
            // Legacy flat cost mode
            return plugin.cfg().raw().getDouble("economy.claim_cost", 100.0);
        }

        if (area <= 0) return 0;

        double cost;

        if (area <= s.baseArea) {
            // Claim is at or under base threshold
            if (s.scaleBaseWithArea) {
                // Proportional: (area / baseArea) * baseCost
                cost = ((double) area / s.baseArea) * s.baseCost;
            } else {
                // Fixed: always pay full base cost
                cost = s.baseCost;
            }
        } else {
            // Claim exceeds base threshold
            // baseCost + (extraBlocks * expansionRate)
            long extraBlocks = area - s.baseArea;
            cost = s.baseCost + (extraBlocks * s.expansionRatePerBlock);
        }

        // Apply minimum floor
        return Math.max(cost, s.minimumCost);
    }

    /**
     * Calculate expansion cost when resizing an existing claim.
     * This only charges for the NEW blocks being added.
     * 
     * @param additionalBlocks Number of new blocks being added
     * @return The monetary cost for expanding
     */
    public double calculateExpansionCost(long additionalBlocks) {
        if (additionalBlocks <= 0) return 0;
        return additionalBlocks * settings.expansionRatePerBlock;
    }

    /**
     * Calculate refund when shrinking or unclaiming.
     *
     * @param removedBlocks Number of blocks being removed
     * @param refundPercent Percentage to refund (0-100)
     * @return The refund amount
     * @deprecated never called — unclaim refunds are computed from the plot's
     *             recorded purchase price in {@code PlotDeletionService} (#188)
     */
    @Deprecated
    public double calculateRefund(long removedBlocks, double refundPercent) {
        if (removedBlocks <= 0 || refundPercent <= 0) return 0;

        // Refund based on expansion rate (not base cost)
        double fullValue = removedBlocks * settings.expansionRatePerBlock;
        return fullValue * (refundPercent / 100.0);
    }

    /**
     * Calculate the claim block cost (if using claim blocks instead of Vault money).
     * With fair pricing, large claims cost proportionally more claim blocks.
     * 
     * @param area Total blocks in the claim
     * @return The claim block cost
     */
    public long calculateClaimBlockCost(long area) {
        PricingSettings s = settings;
        if (!s.fairPricingEnabled) {
            // Legacy: 1:1 area to claim blocks
            return area;
        }

        // With fair pricing enabled, we can optionally add a multiplier
        // for claims exceeding base area (configurable)
        double multiplier = plugin.cfg().raw().getDouble(
                "economy.fair_pricing.claimblock_multiplier", 1.0);

        if (multiplier <= 1.0 || area <= s.baseArea) {
            // No multiplier or under threshold
            return area;
        }

        // Apply multiplier only to excess blocks
        long extraBlocks = area - s.baseArea;
        long extraCost = (long) Math.ceil(extraBlocks * multiplier);
        return s.baseArea + extraCost;
    }

    // -------------------------------------------------------------------------
    // BREAKDOWN (for displaying costs to players)
    // -------------------------------------------------------------------------

    /**
     * Get a detailed cost breakdown for displaying to players.
     */
    public CostBreakdown getBreakdown(long area) {
        PricingSettings s = settings;
        if (!s.fairPricingEnabled) {
            double flatCost = plugin.cfg().raw().getDouble("economy.claim_cost", 100.0);
            return new CostBreakdown(area, 0, flatCost, 0, flatCost, false);
        }

        long baseBlocks = Math.min(area, s.baseArea);
        long extraBlocks = Math.max(0, area - s.baseArea);

        double basePortionCost;
        if (s.scaleBaseWithArea && area < s.baseArea) {
            basePortionCost = ((double) area / s.baseArea) * s.baseCost;
        } else {
            basePortionCost = s.baseCost;
        }

        double extraCost = extraBlocks * s.expansionRatePerBlock;
        double totalCost = Math.max(basePortionCost + extraCost, s.minimumCost);

        return new CostBreakdown(baseBlocks, extraBlocks, basePortionCost, extraCost, totalCost, true);
    }

    /**
     * Data class for cost breakdown display.
     */
    public record CostBreakdown(
            long baseBlocks,
            long extraBlocks,
            double baseCost,
            double extraCost,
            double totalCost,
            boolean fairPricingActive
    ) {
        public long totalBlocks() {
            return baseBlocks + extraBlocks;
        }

        public boolean hasExtraCost() {
            return extraBlocks > 0 && extraCost > 0;
        }
    }

    // -------------------------------------------------------------------------
    // GETTERS (for GUIs and other systems)
    // -------------------------------------------------------------------------

    public double getBaseCost() {
        return settings.baseCost;
    }

    public long getBaseArea() {
        return settings.baseArea;
    }

    public double getExpansionRatePerBlock() {
        return settings.expansionRatePerBlock;
    }

    public double getMinimumCost() {
        return settings.minimumCost;
    }

    public int getBaseAreaInChunks() {
        return (int) Math.ceil((double) settings.baseArea / (CHUNK_SIZE * CHUNK_SIZE));
    }
}
