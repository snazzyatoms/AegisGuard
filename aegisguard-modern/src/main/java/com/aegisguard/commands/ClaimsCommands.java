package com.aegisguard.commands;

import com.aegisguard.util.Vars;
import com.aegisguard.AegisGuard;
import com.aegisguard.claimblocks.ClaimBlockManager;
import com.aegisguard.data.Plot;
import com.aegisguard.economy.ChargeMode;
import com.aegisguard.economy.ClaimPricingCalculator;  // ✅ NEW: Fair Pricing Calculator
import com.aegisguard.economy.CurrencyType;  // ✅ NEW: Currency Type enum
import com.aegisguard.economy.Payouts;
import com.aegisguard.selection.QuickClaimSizing;
import com.aegisguard.util.Safe;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import java.lang.reflect.Method;
import java.util.*;

final class ClaimsCommands extends CommandBase {

    ClaimsCommands(AegisGuard plugin) { super(plugin); }

    void handleClaim(Player p) {
        if (!plugin.selection().hasSelection(p)) {
            sendKey(p, "must_select", "&c❌ You must select two corners with the Wand first.");
            return;
        }

        // External protection compat
        if (isSelectionProtectedElsewhere(p)) {
            sendKey(p, "claim_denied_external_generic",
                    "&c⛔ Claim denied: protected by another plugin.");
            plugin.effects().playError(p);
            return;
        }

        long area = plugin.selection().getSelectionArea(p);
        if (area <= 0) return;

        // -------------------------------------------------------
        // Determine which economy systems are active
        // -------------------------------------------------------
        boolean useVault = plugin.cfg().raw().getBoolean("economy.enabled", true)
                && plugin.cfg().raw().getBoolean("economy.use_vault", true)
                && plugin.eco() != null
                && plugin.eco().isVaultEnabled();

        boolean useClaimBlocks = plugin.cfg().raw().getBoolean("claim_blocks.enabled", true)
                && plugin.getClaimBlockManager() != null;

        // Get pricing calculator (may be null if disabled)
        ClaimPricingCalculator pricing = plugin.getPricingCalculator();

        // -------------------------------------------------------
        // PATH A: Vault Economy (money-based claiming with fair pricing)
        // -------------------------------------------------------
        if (useVault && !useClaimBlocks) {
            double cost;

            // Use fair pricing if available, otherwise fall back to flat cost
            if (pricing != null && pricing.isEnabled()) {
                cost = pricing.calculateClaimCost(area);
            } else {
                cost = plugin.cfg().raw().getDouble("economy.claim_cost", 100.0);
            }

            // Refundable check: bypass must not count as able to pay, or a later refund mints the cost.
            if (!plugin.eco().has(p, cost, CurrencyType.VAULT, ChargeMode.REFUNDABLE)) {
                String formatted = plugin.eco().format(cost, CurrencyType.VAULT);

                // Show breakdown if fair pricing is active
                if (pricing != null && pricing.isEnabled()) {
                    ClaimPricingCalculator.CostBreakdown breakdown = pricing.getBreakdown(area);
                    sendKey(p, "claim_cost_breakdown", "&c❌ Cannot afford this claim.");
                    sendKey(p, "claim_breakdown_area", "&7Area: &e{AREA} blocks",
                            Vars.of("AREA", String.valueOf(area)));
                    if (breakdown.hasExtraCost()) {
                        sendKey(p, "claim_breakdown_base", "&7Base ({BLOCKS} blocks): &e{COST}",
                                Vars.of("BLOCKS", String.valueOf(breakdown.baseBlocks()),
                                        "COST", plugin.eco().format(breakdown.baseCost(), CurrencyType.VAULT)));
                        sendKey(p, "claim_breakdown_expansion", "&7Expansion ({BLOCKS} blocks): &e{COST}",
                                Vars.of("BLOCKS", String.valueOf(breakdown.extraBlocks()),
                                        "COST", plugin.eco().format(breakdown.extraCost(), CurrencyType.VAULT)));
                    }
                    sendKey(p, "claim_breakdown_total", "&7Total: &c{COST}",
                            Vars.of("COST", formatted));
                } else {
                    sendKey(p, "claim_cannot_afford",
                            "&c❌ You need {COST} to claim this area.",
                            Vars.of("COST", formatted));
                }
                plugin.effects().playError(p);
                return;
            }

            // Withdraw money and confirm claim; refund if validation rejects the claim.
            // REFUNDABLE: a bypass permission must not skip the charge and then collect the refund.
            String formatted = plugin.eco().format(cost, CurrencyType.VAULT);
            // Record the purchase price on the plot that was actually created —
            // the player may stand outside the selection, so a location lookup
            // can find nothing (or a different plot they own) (#188).
            Plot claimed = chargeAndConfirmClaim(p, cost, () -> plugin.selection().confirmClaimPlot(p));
            if (claimed == null) {
                return;
            }
            claimed.recordPurchase(cost, "VAULT", p.getUniqueId());
            plugin.store().savePlot(claimed);

            sendKey(p, "claim_success_vault",
                    "&a✔ Claimed &e{AREA}&a blocks for &6{COST}&a!",
                    Vars.of("AREA", String.valueOf(area), "COST", formatted));
            plugin.effects().playConfirm(p);
            return;
        }

        // -------------------------------------------------------
        // PATH B: Claim Blocks (block-based claiming with optional multiplier)
        // -------------------------------------------------------
        if (useClaimBlocks) {
            ClaimBlockManager blocks = plugin.getClaimBlockManager();
            UUID uuid = p.getUniqueId();

            // Calculate claim block cost (with optional fair pricing multiplier)
            long blockCost;
            if (pricing != null && pricing.isEnabled()) {
                blockCost = pricing.calculateClaimBlockCost(area);
            } else {
                blockCost = area;  // 1:1 ratio
            }

            if (!blocks.canAfford(uuid, blockCost)) {
                long missing = blockCost - blocks.getAvailableBlocks(uuid);

                // Show breakdown if fair pricing adds a multiplier
                if (pricing != null && pricing.isEnabled() && blockCost > area) {
                    sendKey(p, "claim_blocks_not_enough_fair",
                            "&c❌ You need {AMOUNT} more Claim Blocks.",
                            Vars.of("AMOUNT", String.valueOf(missing)));
                    sendKey(p, "claim_breakdown_area", "&7Area: &e{AREA} blocks",
                            Vars.of("AREA", String.valueOf(area)));
                    sendKey(p, "claim_breakdown_multiplier_cost", "&7Cost (with multiplier): &c{COST} claim blocks",
                            Vars.of("COST", String.valueOf(blockCost)));
                } else {
                    sendKey(p, "claim_blocks_not_enough",
                            "&c❌ You need {AMOUNT} more Claim Blocks.",
                            Vars.of("AMOUNT", String.valueOf(missing)));
                }
                plugin.effects().playError(p);
                return;
            }

            // First claim limit check — honour the same enabled toggle
            // SelectionService checks, so disabled really lifts the cap (#227).
            if (plugin.cfg().isFirstClaimLimitEnabled()
                    && !blocks.getOrCreate(uuid).hasClaimedStarter()
                    && !p.hasPermission("aegis.admin.bypass-limits")) {
                long maxStarter = plugin.cfg().getFirstClaimLimitMaxArea();
                // The cap cannot demand a claim below the world's minimum
                // radius — SelectionService applies the same floor (#227).
                int minRadius = Math.max(1, plugin.cfg().getWorldMinRadius(p.getWorld()));
                long minArea = (2L * minRadius + 1L) * (2L * minRadius + 1L);
                maxStarter = Math.max(maxStarter, minArea);
                if (area > maxStarter) {
                    sendKey(p, "claim_blocks_first_claim_limit",
                            "&c❌ First claim limit: max area &6{MAX}&c.",
                            Vars.of("MAX", String.valueOf(maxStarter)));
                    plugin.effects().playError(p);
                    return;
                }
            }

            // Confirm the claim (denial messages are sent by the selection service)
            Plot at = plugin.selection().confirmClaimPlot(p);
            if (at == null) return;

            if (uuid.equals(at.getOwner())
                    && !blocks.getOrCreate(uuid).hasClaimedStarter()) {
                blocks.setStarterClaimed(uuid, true);
            }
            // No purchase record on the ClaimBlocks path: the land is live
            // used area, not spendable money, so nothing is refundable (#198).

            // Show success with cost info if multiplier was applied
            if (pricing != null && pricing.isEnabled() && blockCost > area) {
                sendKey(p, "claim_success_blocks_fair",
                        "&a✔ Claimed &e{AREA}&a blocks (cost: &6{COST}&a claim blocks)!",
                        Vars.of("AREA", String.valueOf(area), "COST", String.valueOf(blockCost)));
            }
            return;
        }

        // -------------------------------------------------------
        // PATH C: No economy system (free claiming)
        // -------------------------------------------------------
        plugin.selection().confirmClaim(p);
    }

    /**
     * Charges {@code cost} as a refundable Vault withdrawal, then runs {@code confirmClaim}.
     * A rejected claim deposits exactly {@code cost} back. Returns true only when the claim
     * is confirmed. Bypass is never applied: skipping the charge and then refunding it mints money.
     */
    Plot chargeAndConfirmClaim(Player p, double cost, java.util.function.Supplier<Plot> confirmClaim) {
        String formatted = plugin.eco().format(cost, CurrencyType.VAULT);
        if (!plugin.eco().withdraw(p, cost, CurrencyType.VAULT, ChargeMode.REFUNDABLE)) {
            sendKey(p, "claim_cannot_afford",
                    "&c❌ You need {COST} to claim this area.",
                    Vars.of("COST", formatted));
            plugin.effects().playError(p);
            return null;
        }
        Plot plot = confirmClaim.get();
        if (plot == null) {
            Payouts.payOrQueue(plugin, p.getUniqueId(), cost, "Rejected claim refund");
            return null;
        }
        return plot;
    }

    public void runClaim(Player p) {
        handleClaim(p);
    }

    void handleQuickClaim(Player p, String[] args) {
        boolean enabled = plugin.cfg() == null
                || Safe.get(() -> plugin.cfg().raw().getBoolean("claims.quick_claim.enabled", true),
                        true, "ClaimsCommands.quickClaim.enabled");
        int defRadius = plugin.cfg() == null ? 5
                : Safe.get(() -> plugin.cfg().raw().getInt("claims.quick_claim.default_radius", 5),
                        5, "ClaimsCommands.quickClaim.defaultRadius");
        int maxRadius = plugin.cfg() == null ? 25
                : Safe.get(() -> plugin.cfg().raw().getInt("claims.quick_claim.max_radius", 25),
                        25, "ClaimsCommands.quickClaim.maxRadius");
        if (!enabled) {
            sendKey(p, "quickclaim_disabled", "&cQuick-Claim is disabled on this server.");
            plugin.effects().playError(p);
            return;
        }
        int radius = Math.max(1, defRadius);
        boolean defaulted = args.length < 2;
        if (!defaulted) {
            try {
                radius = Integer.parseInt(args[1]);
            } catch (NumberFormatException ex) {
                sendKey(p, "quickclaim_usage", "&eUsage: /ag quickclaim [radius]");
                plugin.effects().playError(p);
                return;
            }
        }
        if (radius < 1) {
            sendKey(p, "quickclaim_usage", "&eUsage: /ag quickclaim [radius]");
            plugin.effects().playError(p);
            return;
        }
        int cap = Math.max(1, maxRadius);
        if (radius > cap) {
            sendKey(p, "quickclaim_radius_capped", "&eRadius capped at {MAX}.",
                    Vars.of("MAX", String.valueOf(cap)));
            radius = cap;
        }
        if (defaulted) {
            // Only a defaulted radius shrinks to what the player may actually
            // claim; an explicit radius keeps the normal denial messages (#227).
            QuickClaimSizing.Result sized = new QuickClaimSizing(plugin).effectiveRadius(p, radius);
            if (sized.reduced()) {
                String reason = plugin.msg() == null ? null : plugin.msg().get(p, sized.reasonKey());
                sendKey(p, "quickclaim_radius_reduced",
                        "&eQuick-Claim radius reduced to &6{RADIUS}&e ({AREA} blocks): {REASON}",
                        Vars.of("RADIUS", String.valueOf(sized.radius()),
                                "AREA", String.valueOf(sized.area()),
                                "REASON", reason == null ? "" : reason));
                radius = sized.radius();
            }
        }
        plugin.selection().setSelectionAround(p, radius);
        handleClaim(p);
    }

    void handleCostPreview(Player p) {
        if (!plugin.selection().hasSelection(p)) {
            sendKey(p, "must_select", "&c❌ Select two corners first to preview cost.");
            return;
        }

        long area = plugin.selection().getSelectionArea(p);
        if (area <= 0) {
            sendKey(p, "invalid_selection", "&cInvalid selection.");
            return;
        }

        ClaimPricingCalculator pricing = plugin.getPricingCalculator();

        sendMsg(p, "&8&m--------------------------");
        sendKey(p, "cost_preview_title", "&6&l📊 Claim Cost Preview");
        sendMsg(p, "&8&m--------------------------");
        sendKey(p, "claim_breakdown_selection_area", "&7Selection Area: &e{AREA} blocks",
                Vars.of("AREA", String.valueOf(area)));

        // Show fair pricing breakdown if enabled
        if (pricing != null && pricing.isEnabled()) {
            ClaimPricingCalculator.CostBreakdown breakdown = pricing.getBreakdown(area);

            sendKey(p, "claim_breakdown_base_area", "&7Base Area: &a{BLOCKS} blocks",
                    Vars.of("BLOCKS", String.valueOf(breakdown.baseBlocks())));
            if (breakdown.hasExtraCost()) {
                sendKey(p, "claim_breakdown_expansion_area", "&7Expansion Area: &c{BLOCKS} blocks",
                        Vars.of("BLOCKS", String.valueOf(breakdown.extraBlocks())));
            }
            sendMsg(p, "&8&m--------------------------");

            // Vault money cost
            if (plugin.eco() != null && plugin.eco().isVaultEnabled()) {
                String baseCostStr = plugin.eco().format(breakdown.baseCost(), CurrencyType.VAULT);
                sendKey(p, "claim_breakdown_base_cost", "&7Base Cost: &a{COST}",
                        Vars.of("COST", baseCostStr));

                if (breakdown.hasExtraCost()) {
                    String extraCostStr = plugin.eco().format(breakdown.extraCost(), CurrencyType.VAULT);
                    sendKey(p, "claim_breakdown_expansion_cost", "&7Expansion Cost: &c{COST}",
                            Vars.of("COST", extraCostStr));
                }

                String totalCostStr = plugin.eco().format(breakdown.totalCost(), CurrencyType.VAULT);
                sendKey(p, "claim_breakdown_total_cost", "&6Total Cost: &e&l{COST}",
                        Vars.of("COST", totalCostStr));
            }
        } else {
            // Legacy flat pricing
            double cost = plugin.cfg().raw().getDouble("economy.claim_cost", 100.0);
            if (plugin.eco() != null && plugin.eco().isVaultEnabled()) {
                String formatted = plugin.eco().format(cost, CurrencyType.VAULT);
                sendKey(p, "claim_breakdown_flat_cost", "&7Flat Cost: &e{COST}",
                        Vars.of("COST", formatted));
            }
        }

        // Claim blocks cost
        if (plugin.getClaimBlockManager() != null) {
            long blockCost;
            if (pricing != null && pricing.isEnabled()) {
                blockCost = pricing.calculateClaimBlockCost(area);
            } else {
                blockCost = area;
            }
            sendKey(p, "claim_breakdown_blocks", "&7Claim Blocks: &b{COUNT}",
                    Vars.of("COUNT", String.valueOf(blockCost)));
            if (blockCost > area) {
                sendKey(p, "claim_breakdown_blocks_multiplier", "&8(Multiplier applied for large claim)");
            }
        }

        sendMsg(p, "&8&m--------------------------");
        plugin.effects().playConfirm(p);
    }

    private boolean isSelectionProtectedElsewhere(Player p) {
        try {
            if (plugin.protectionHooks() == null) return false;

            Object mgr = plugin.protectionHooks();

            try {
                Method isEnabled = mgr.getClass().getMethod("isEnabled");
                Object enabled = isEnabled.invoke(mgr);
                if (enabled instanceof Boolean b && !b) return false;
            } catch (ReflectiveOperationException e) {
                Safe.note("ClaimsCommands.hookEnabled", e);
            }

            try {
                Method getPol = mgr.getClass().getMethod("getOverlapPolicy");
                Object pol = getPol.invoke(mgr);
                if (pol != null && "AEGIS_WINS".equalsIgnoreCase(pol.toString())) {
                    return false;
                }
            } catch (ReflectiveOperationException e) {
                Safe.note("ClaimsCommands.overlapPolicy", e);
            }

            Location a = getSelectionCorner(p, true);
            Location b = getSelectionCorner(p, false);

            if (a == null || b == null || a.getWorld() == null || b.getWorld() == null || !a.getWorld().equals(b.getWorld())) {
                try {
                    Method isProt = mgr.getClass().getMethod("isProtectedElsewhere", Location.class);
                    Object result = isProt.invoke(mgr, p.getLocation());
                    return result instanceof Boolean bb && bb;
                } catch (ReflectiveOperationException e) {
                    Safe.note("ClaimsCommands.isProtectedElsewhere", e);
                    return false;
                }
            }

            int x1 = a.getBlockX();
            int z1 = a.getBlockZ();
            int x2 = b.getBlockX();
            int z2 = b.getBlockZ();
            String world = a.getWorld().getName();

            try {
                Method areaMethod = mgr.getClass().getMethod("isAreaProtectedElsewhere", String.class, int.class, int.class, int.class, int.class);
                Object result = areaMethod.invoke(mgr, world, x1, z1, x2, z2);
                return result instanceof Boolean bb && bb;
            } catch (ReflectiveOperationException e) {
                Safe.note("ClaimsCommands.areaProtectedProbe", e);
                try {
                    Method isProt = mgr.getClass().getMethod("isProtectedElsewhere", Location.class);
                    Object result = isProt.invoke(mgr, p.getLocation());
                    return result instanceof Boolean bb && bb;
                } catch (ReflectiveOperationException e2) {
                    Safe.note("ClaimsCommands.isProtectedElsewhere", e2);
                    return false;
                }
            }

        } catch (Exception e) {
            Safe.note("ClaimsCommands.isSelectionProtectedElsewhere", e);
            return false;
        }
    }

    private Location getSelectionCorner(Player p, boolean first) {
        Object sel = plugin.selection();
        if (sel == null) return null;

        String[] candidates = first
                ? new String[]{"getPos1", "getFirstPos", "getFirstPosition", "getSelectionPos1", "getPrimaryPos", "getPrimaryPosition"}
                : new String[]{"getPos2", "getSecondPos", "getSecondPosition", "getSelectionPos2", "getSecondaryPos", "getSecondaryPosition"};

        for (String name : candidates) {
            try {
                Method m = sel.getClass().getMethod(name, Player.class);
                Object out = m.invoke(sel, p);
                if (out instanceof Location loc) return loc;
            } catch (ReflectiveOperationException e) {
                Safe.note("ClaimsCommands.selectionProbe", e);
            }
        }

        for (String name : candidates) {
            try {
                Method m = sel.getClass().getMethod(name, UUID.class);
                Object out = m.invoke(sel, p.getUniqueId());
                if (out instanceof Location loc) return loc;
            } catch (ReflectiveOperationException e) {
                Safe.note("ClaimsCommands.selectionProbeUuid", e);
            }
        }

        return null;
    }

    void handleCreateSubplot(Player p, String[] args) {
        Plot plot = plugin.store().getPlotAt(p.getLocation());
        if (plot == null) {
            sendKey(p, "no_plot_here", "&c❌ You must be standing inside a plot to do that.");
            return;
        }

        if (!plugin.cfg().isZoningEnabled()) {
            sendKey(p, "zoning_disabled", "&cZoning is disabled.");
            return;
        }

        if (!plot.canManage(p, plugin)) {
            sendKey(p, "not_plot_owner", "&cYou cannot manage this plot.");
            return;
        }

        if (!plugin.selection().hasSelection(p)) {
            sendKey(p, "must_select", "&c❌ You must select two corners with the Wand first.");
            sendKey(p, "subplot_usage",
                    "&eUse &b/ag wand &e, mark two corners inside your claim, then run &b/ag subplot [name]&e.");
            return;
        }

        String customName = null;
        if (args.length >= 2) {
            customName = String.join(" ", Arrays.copyOfRange(args, 1, args.length)).trim();
            if (customName.isBlank()) {
                customName = null;
            }
        }

        boolean created = plugin.gui().zoning().createZoneFromSelection(p, plot, customName);
        if (created) {
            sendKey(p, "subplot_created_hint",
                    "&7This subplot now appears in the &bZone Manager&7 for rent, room, or market setup.");
        }
    }

    void handleBiome(Player p) {
        Plot plot = plugin.store().getPlotAt(p.getLocation());
        if (plot == null) {
            sendKey(p, "biome_not_in_plot", "&cStand inside your claim to change its biome.");
            return;
        }
        if (!plot.canManage(p, plugin)) {
            sendKey(p, "no_perm", "&cYou do not have permission to do that.");
            return;
        }
        if (plugin.gui().biome() == null) {
            sendKey(p, "biome_unavailable", "&cPlot biomes are unavailable on this server.");
            return;
        }
        plugin.gui().biome().open(p, plot);
    }

}