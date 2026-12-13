package com.aegisguard.protection;

import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.CauldronLevelChangeEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Behavioral rulings for the piston, fire-spread, cauldron, and empty-bucket wards.
 * Plot ids stand in for claims; {@code null} is wilderness.
 */
class ClaimBorderWardsTest {

    private static final String CLAIM = "claim";
    private static final String OTHER = "other";

    @Test
    void samePlotExtendAndRetractAreAllowed() {
        // Extend and retract both ask cancelsPistonMove. Staying inside the claim is not a
        // border crossing, even when piston-use is on for that claim.
        assertFalse(ClaimBorderWards.cancelsPistonMove(CLAIM, true, CLAIM, true));

        // A retract that pulls nothing does not invent a head crossing.
        assertFalse(ClaimBorderWards.pistonHeadIsTheMovedBlock(false, true));
        // An extend that already pushes blocks checks those blocks, not a second head move.
        assertFalse(ClaimBorderWards.pistonHeadIsTheMovedBlock(true, false));

        // An extend into air inside the same claim: the head target is still this claim.
        assertTrue(ClaimBorderWards.pistonHeadIsTheMovedBlock(true, true));
        assertFalse(ClaimBorderWards.cancelsPistonMove(CLAIM, true, CLAIM, true));
    }

    @Test
    void pistonMovesThatCrossAProtectedBorderAreBlocked() {
        assertTrue(ClaimBorderWards.cancelsPistonMove(CLAIM, true, null, false),
                "claim → wilderness while the source claim is protected");
        assertTrue(ClaimBorderWards.cancelsPistonMove(null, false, CLAIM, true),
                "wilderness → claim");
        assertTrue(ClaimBorderWards.cancelsPistonMove(CLAIM, true, OTHER, false),
                "claim A → claim B when A is protected");
        assertTrue(ClaimBorderWards.cancelsPistonMove(CLAIM, false, OTHER, true),
                "claim A → claim B when B is protected");
        assertFalse(ClaimBorderWards.cancelsPistonMove(CLAIM, false, OTHER, false),
                "neither claim has the ward");
        assertFalse(ClaimBorderWards.cancelsPistonMove(null, false, null, false),
                "wilderness to wilderness");

        // Empty extend whose head leaves a protected claim.
        assertTrue(ClaimBorderWards.pistonHeadIsTheMovedBlock(true, true));
        assertTrue(ClaimBorderWards.cancelsPistonMove(CLAIM, true, null, false));
        assertTrue(ClaimBorderWards.cancelsPistonMove(null, false, CLAIM, true));
    }

    @Test
    void ownerFlintAndSteelAndFireChargeUseTheBuildCheck() {
        assertEquals(ClaimBorderWards.IgniteRuling.BUILD_CHECK,
                ClaimBorderWards.fireSpreadIgnite(BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL, true));
        assertEquals(ClaimBorderWards.IgniteRuling.BUILD_CHECK,
                ClaimBorderWards.fireSpreadIgnite(BlockIgniteEvent.IgniteCause.FIREBALL, true));
    }

    @Test
    void sourceLessIgnitesCancelAndLightningStaysWithTheStormWard() {
        assertEquals(ClaimBorderWards.IgniteRuling.CANCEL,
                ClaimBorderWards.fireSpreadIgnite(BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL, false));
        assertEquals(ClaimBorderWards.IgniteRuling.CANCEL,
                ClaimBorderWards.fireSpreadIgnite(BlockIgniteEvent.IgniteCause.FIREBALL, false));
        assertEquals(ClaimBorderWards.IgniteRuling.CANCEL,
                ClaimBorderWards.fireSpreadIgnite(BlockIgniteEvent.IgniteCause.SPREAD, false));
        assertEquals(ClaimBorderWards.IgniteRuling.CANCEL,
                ClaimBorderWards.fireSpreadIgnite(BlockIgniteEvent.IgniteCause.SPREAD, true));
        assertEquals(ClaimBorderWards.IgniteRuling.CANCEL,
                ClaimBorderWards.fireSpreadIgnite(BlockIgniteEvent.IgniteCause.LAVA, false));
        assertEquals(ClaimBorderWards.IgniteRuling.CANCEL,
                ClaimBorderWards.fireSpreadIgnite(BlockIgniteEvent.IgniteCause.ARROW, true));
        assertEquals(ClaimBorderWards.IgniteRuling.CANCEL,
                ClaimBorderWards.fireSpreadIgnite(BlockIgniteEvent.IgniteCause.ENDER_CRYSTAL, false));
        assertEquals(ClaimBorderWards.IgniteRuling.CANCEL,
                ClaimBorderWards.fireSpreadIgnite(BlockIgniteEvent.IgniteCause.EXPLOSION, false));
        assertEquals(ClaimBorderWards.IgniteRuling.ALLOW,
                ClaimBorderWards.fireSpreadIgnite(BlockIgniteEvent.IgniteCause.LIGHTNING, false));
        assertEquals(ClaimBorderWards.IgniteRuling.ALLOW,
                ClaimBorderWards.fireSpreadIgnite(BlockIgniteEvent.IgniteCause.LIGHTNING, true));
    }

    @Test
    void soulFireSpreadsLikeFire() {
        assertTrue(ClaimBorderWards.isSpreadingFire(Material.FIRE));
        assertTrue(ClaimBorderWards.isSpreadingFire(Material.SOUL_FIRE));
        assertFalse(ClaimBorderWards.isSpreadingFire(Material.NETHERRACK));
        assertFalse(ClaimBorderWards.isSpreadingFire(Material.CAMPFIRE));
    }

    @Test
    void rainSnowEvaporationAndExtinguishPass() {
        assertFalse(cauldron(CauldronLevelChangeEvent.ChangeReason.NATURAL_FILL, false, false, null, CLAIM, true),
                "rain and snow have no dripstone actor");
        assertFalse(cauldron(CauldronLevelChangeEvent.ChangeReason.EVAPORATE, false, false, null, CLAIM, true));
        assertFalse(cauldron(CauldronLevelChangeEvent.ChangeReason.EXTINGUISH, false, true, null, CLAIM, true));
        assertFalse(cauldron(CauldronLevelChangeEvent.ChangeReason.BUCKET_EMPTY, true, true, null, CLAIM, true),
                "players stay on the interactables ward");
    }

    @Test
    void sameClaimDripstoneAndDispensersPass() {
        assertFalse(cauldron(CauldronLevelChangeEvent.ChangeReason.NATURAL_FILL, false, true, CLAIM, CLAIM, true));
        assertFalse(cauldron(CauldronLevelChangeEvent.ChangeReason.BUCKET_EMPTY, false, true, CLAIM, CLAIM, true));
        assertFalse(cauldron(CauldronLevelChangeEvent.ChangeReason.BUCKET_FILL, false, true, CLAIM, CLAIM, true));
        assertFalse(cauldron(CauldronLevelChangeEvent.ChangeReason.BOTTLE_EMPTY, false, true, CLAIM, CLAIM, true));
    }

    @Test
    void crossBorderDripstoneAndDispensersAreBlocked() {
        assertTrue(cauldron(CauldronLevelChangeEvent.ChangeReason.NATURAL_FILL, false, true, null, CLAIM, true),
                "dripstone in the wilderness filling a protected cauldron");
        assertTrue(cauldron(CauldronLevelChangeEvent.ChangeReason.NATURAL_FILL, false, true, OTHER, CLAIM, true),
                "dripstone in another claim");
        assertTrue(cauldron(CauldronLevelChangeEvent.ChangeReason.BUCKET_EMPTY, false, true, null, CLAIM, true),
                "dispenser outside the claim");
        assertTrue(cauldron(CauldronLevelChangeEvent.ChangeReason.BUCKET_FILL, false, true, OTHER, CLAIM, true));
        assertFalse(cauldron(CauldronLevelChangeEvent.ChangeReason.BUCKET_EMPTY, false, true, null, CLAIM, false),
                "liquid-flow ward off");
        assertFalse(cauldron(CauldronLevelChangeEvent.ChangeReason.BUCKET_EMPTY, false, false, null, CLAIM, true),
                "no facing dispenser");
        assertFalse(cauldron(CauldronLevelChangeEvent.ChangeReason.NATURAL_FILL, false, true, CLAIM, null, false),
                "cauldron in the wilderness");
    }

    @Test
    void emptyBucketScoopsOnlyASourceInAnotherProtectedPlot() {
        assertTrue(ClaimBorderWards.isDrainableFluid(Material.WATER, true, false));
        assertTrue(ClaimBorderWards.isDrainableFluid(Material.LAVA, true, false));
        assertTrue(ClaimBorderWards.isDrainableFluid(Material.POWDER_SNOW, true, false));
        assertFalse(ClaimBorderWards.isDrainableFluid(Material.WATER, false, false),
                "flowing water is not a bucket source");
        assertTrue(ClaimBorderWards.isDrainableFluid(Material.OAK_SLAB, false, true),
                "waterlogged blocks can be scooped");
        assertFalse(ClaimBorderWards.isDrainableFluid(Material.STONE, true, false));

        assertTrue(ClaimBorderWards.cancelsInboundLiquid(true, null, CLAIM, true),
                "dispenser in the wilderness, source inside the claim");
        assertFalse(ClaimBorderWards.cancelsInboundLiquid(true, CLAIM, CLAIM, true),
                "dispenser and source in the same claim");
        assertFalse(ClaimBorderWards.cancelsInboundLiquid(true, null, null, false),
                "source in the wilderness");
        assertFalse(ClaimBorderWards.cancelsInboundLiquid(true, null, CLAIM, false),
                "liquid-flow ward off");
        assertFalse(ClaimBorderWards.cancelsInboundLiquid(false, null, CLAIM, true),
                "no actor");
    }


    @Test
    void farmMobsAndSamePlotFallsPassWhenTheSubOptionAllows() {
        // mob-griefing-farm (default allow) treats farm mechanics as owner
        // mechanics, not griefing.
        assertEquals(ClaimBorderWards.MobChangeRuling.ALLOW,
                ClaimBorderWards.mobChange(EntityType.SHEEP, false, true));
        assertEquals(ClaimBorderWards.MobChangeRuling.ALLOW,
                ClaimBorderWards.mobChange(EntityType.VILLAGER, false, true));
        assertEquals(ClaimBorderWards.MobChangeRuling.ALLOW,
                ClaimBorderWards.mobChange(EntityType.ALLAY, false, true));
        assertEquals(ClaimBorderWards.MobChangeRuling.ALLOW,
                ClaimBorderWards.mobChange(EntityType.FOX, false, true));
        assertEquals(ClaimBorderWards.MobChangeRuling.ALLOW,
                ClaimBorderWards.mobChange(EntityType.RABBIT, false, true));

        // Sand that starts and lands in the same plot is a build mechanic —
        // but only while the farm sub-option allows it; farm=false freezes it.
        assertEquals(ClaimBorderWards.MobChangeRuling.ALLOW,
                ClaimBorderWards.mobChange(EntityType.FALLING_BLOCK, true, true));
        assertEquals(ClaimBorderWards.MobChangeRuling.CANCEL,
                ClaimBorderWards.mobChange(EntityType.FALLING_BLOCK, true, false));
    }

    @Test
    void griefingMobsAndBorderCrossingFallsStayCancelled() {
        // The ward's real targets never pass, whatever the sub-option says.
        for (EntityType type : new EntityType[]{
                EntityType.ENDERMAN, EntityType.RAVAGER, EntityType.SILVERFISH,
                EntityType.WITHER, EntityType.SNOWMAN, EntityType.CREEPER}) {
            assertEquals(ClaimBorderWards.MobChangeRuling.CANCEL,
                    ClaimBorderWards.mobChange(type, true, true), type.name());
        }
        // A fall whose origin is outside (or unknown) is a border crossing.
        assertEquals(ClaimBorderWards.MobChangeRuling.CANCEL,
                ClaimBorderWards.mobChange(EntityType.FALLING_BLOCK, false, true));
        // farm-mobs=false freezes farm mechanics again.
        assertEquals(ClaimBorderWards.MobChangeRuling.CANCEL,
                ClaimBorderWards.mobChange(EntityType.SHEEP, false, false));
        assertEquals(ClaimBorderWards.MobChangeRuling.CANCEL,
                ClaimBorderWards.mobChange(EntityType.VILLAGER, false, false));
    }

    @Test
    void sculkSpreadCrossingABorderIsCancelledOnlyWhenProtected() {
        // Sculk charge converting a block inside the claim.
        assertTrue(ClaimBorderWards.cancelsSpread(Material.SCULK, null, CLAIM, true),
                "wilderness catalyst into a protected claim");
        assertTrue(ClaimBorderWards.cancelsSpread(Material.SCULK_VEIN, OTHER, CLAIM, true),
                "claim A catalyst coating claim B");
        assertFalse(ClaimBorderWards.cancelsSpread(Material.SCULK, CLAIM, CLAIM, true),
                "same-claim sculk farm keeps working");
        assertFalse(ClaimBorderWards.cancelsSpread(Material.SCULK, null, CLAIM, false),
                "mob-griefing ward off");
        assertFalse(ClaimBorderWards.cancelsSpread(Material.SCULK, null, null, true),
                "target outside any claim");

        // Cosmetic spreads are never touched.
        for (Material cosmetic : new Material[]{
                Material.GRASS_BLOCK, Material.MYCELIUM, Material.VINE, Material.BROWN_MUSHROOM}) {
            assertFalse(ClaimBorderWards.cancelsSpread(cosmetic, null, CLAIM, true),
                    cosmetic.name() + " stays allowed");
        }
    }

    private static boolean cauldron(CauldronLevelChangeEvent.ChangeReason reason, boolean player,
                                   boolean actorFound, String actorPlot, String cauldronPlot, boolean ward) {
        return ClaimBorderWards.cancelsCauldron(reason, player, actorFound, actorPlot, cauldronPlot, ward);
    }
}
