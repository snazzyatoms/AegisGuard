package com.aegisguard.protection;

import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.CauldronLevelChangeEvent;

import java.util.EnumSet;
import java.util.Set;

/**
 * Pure border decisions for the piston, fire, cauldron, and dispenser wards.
 * Event handlers in {@link BlockProtectionListener} supply plot ids and flags;
 * these methods stay free of world lookups so the rulings can be unit-tested.
 */
public final class ClaimBorderWards {

    private ClaimBorderWards() {}

    /**
     * How {@code fire-spread} treats an ignition. Lightning stays with the storm
     * ward. A player's flint and steel or fire charge is a normal build check
     * (owners and trusted builders pass). Spread, lava, and source-less causes
     * stay cancelled while the ward is on.
     */
    public enum IgniteRuling {
        ALLOW,
        BUILD_CHECK,
        CANCEL
    }

    public static IgniteRuling fireSpreadIgnite(BlockIgniteEvent.IgniteCause cause, boolean playerAttributed) {
        if (cause == BlockIgniteEvent.IgniteCause.LIGHTNING) {
            return IgniteRuling.ALLOW;
        }
        if (playerAttributed && (cause == BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL
                || cause == BlockIgniteEvent.IgniteCause.FIREBALL)) {
            return IgniteRuling.BUILD_CHECK;
        }
        return IgniteRuling.CANCEL;
    }

    /** Soul fire spreads the same way fire does and uses the same ward. */
    public static boolean isSpreadingFire(Material type) {
        return type == Material.FIRE || type == Material.SOUL_FIRE;
    }

    /**
     * A piston move crosses a protected border when the block's from and to plots
     * differ (wilderness counts as no plot) and either side has {@code piston-use}.
     * A move that stays inside one plot is allowed, including the piston's own claim.
     */
    public static boolean cancelsPistonMove(String fromPlotId, boolean fromWard,
                                            String toPlotId, boolean toWard) {
        if (samePlot(fromPlotId, toPlotId)) {
            return false;
        }
        return fromWard || toWard;
    }

    /**
     * Empty extends have no entries in {@code getBlocks()}; the piston head's
     * target is the block that can cross the border. A retract that moves no
     * block does not.
     */
    public static boolean pistonHeadIsTheMovedBlock(boolean extend, boolean movedBlocksEmpty) {
        return extend && movedBlocksEmpty;
    }

    /**
     * Inbound liquid change (dispenser place or scoop, dispenser cauldron, dripstone
     * fill). Cancels only when the target plot has the ward and the actor is not
     * already in that plot. A missing actor (rain, snow, no dispenser) is not cancelled.
     */
    public static boolean cancelsInboundLiquid(boolean actorFound, String actorPlotId,
                                               String targetPlotId, boolean targetWard) {
        if (!actorFound || targetPlotId == null || !targetWard) {
            return false;
        }
        return !samePlot(actorPlotId, targetPlotId);
    }

    /**
     * Non-player cauldron changes. Players stay on the interactables ward.
     * Evaporation and extinguish always pass. Rain and snow are natural fills
     * with no dripstone actor. Anything else needs a real cross-border actor.
     */
    public static boolean cancelsCauldron(CauldronLevelChangeEvent.ChangeReason reason, boolean playerActor,
                                          boolean actorFound, String actorPlotId,
                                          String cauldronPlotId, boolean cauldronWard) {
        if (playerActor) {
            return false;
        }
        if (reason == CauldronLevelChangeEvent.ChangeReason.EVAPORATE
                || reason == CauldronLevelChangeEvent.ChangeReason.EXTINGUISH) {
            return false;
        }
        return cancelsInboundLiquid(actorFound, actorPlotId, cauldronPlotId, cauldronWard);
    }

    /** Empty-bucket dispensers scoop a source block or a waterlogged block. Flowing fluid is not a source. */
    public static boolean isDrainableFluid(Material type, boolean sourceLevel, boolean waterlogged) {
        if (waterlogged) {
            return true;
        }
        if (!sourceLevel) {
            return false;
        }
        return type == Material.WATER || type == Material.LAVA || type == Material.POWDER_SNOW;
    }

    /**
     * How {@code mob-griefing} treats a non-player block change. Farm mechanics
     * (sheep grazing, villager/allay/fox/bee/rabbit crop work) pass while the
     * {@code mob-griefing-farm} sub-option allows them; a falling block passes
     * only when it started and lands inside the same plot — the same sub-option
     * governs it, so {@code farmMobsAllowed=false} (or a server/safe zone)
     * keeps the plot fully frozen. Endermen, ravagers, silverfish, the wither,
     * snow-golem trails, and border-crossing falls stay cancelled while the
     * ward is on.
     */
    public enum MobChangeRuling {
        ALLOW,
        CANCEL
    }

    public static MobChangeRuling mobChange(EntityType type,
                                            boolean samePlotFallingBlock,
                                            boolean farmMobsAllowed) {
        if (type == EntityType.FALLING_BLOCK) {
            return samePlotFallingBlock && farmMobsAllowed
                    ? MobChangeRuling.ALLOW : MobChangeRuling.CANCEL;
        }
        if (farmMobsAllowed && FARM_MOB_TYPES.contains(type)) {
            return MobChangeRuling.ALLOW;
        }
        return MobChangeRuling.CANCEL;
    }

    /** Mobs whose block changes are farm mechanics, not griefing. */
    private static final Set<EntityType> FARM_MOB_TYPES = EnumSet.of(
            EntityType.SHEEP,
            EntityType.VILLAGER,
            EntityType.ALLAY,
            EntityType.FOX,
            EntityType.BEE,
            EntityType.RABBIT);

    /**
     * Sculk charges from a catalyst convert sculk_replaceable blocks into
     * {@code SCULK} and coat neighbours with {@code SCULK_VEIN} — a real
     * cross-border grief vector, unlike grass, mycelium, vines, or mushrooms
     * (cosmetic; blocking those would surprise owners). Cancels only when the
     * spread crosses into a plot with the {@code mob-griefing} ward on.
     */
    public static boolean cancelsSpread(Material newType, String sourcePlotId,
                                        String targetPlotId, boolean targetProtected) {
        if (newType != Material.SCULK && newType != Material.SCULK_VEIN) {
            return false;
        }
        if (!targetProtected || targetPlotId == null) {
            return false;
        }
        return !samePlot(sourcePlotId, targetPlotId);
    }

    static boolean samePlot(String left, String right) {
        if (left == null || right == null) {
            return left == right;
        }
        return left.equals(right);
    }
}
