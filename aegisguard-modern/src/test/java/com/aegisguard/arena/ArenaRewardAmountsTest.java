package com.aegisguard.arena;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins the equal-share plus score-bonus split that used to live inline in
 * {@code ArenaService.issueRewards}.
 */
class ArenaRewardAmountsTest {

    @Test
    void equalSharePlusScoreBonus() {
        // Pot 200, two fighters, 25% score bonus, party score 100.
        // A scored 30 → 100 + 200 * 0.25 * 0.30 = 115, blocks = 11.
        // B scored 70 → 100 + 35 = 135, blocks = 13.
        ArenaRewardAmounts fighterA = ArenaRewardAmounts.forPlayer(200.0D, 2, 0.25D, 100, 30, 15.9D);
        ArenaRewardAmounts fighterB = ArenaRewardAmounts.forPlayer(200.0D, 2, 0.25D, 100, 70, 15.9D);

        assertEquals(115.0D, fighterA.money(), 0.0001D);
        assertEquals(11L, fighterA.claimBlocks());
        assertEquals(15, fighterA.xp());

        assertEquals(135.0D, fighterB.money(), 0.0001D);
        assertEquals(13L, fighterB.claimBlocks());
        assertEquals(15, fighterB.xp());
    }

    @Test
    void zeroPartyScoreStillPaysTheEqualShare() {
        ArenaRewardAmounts solo = ArenaRewardAmounts.forPlayer(200.0D, 1, 0.25D, 0, 0, 0.0D);
        assertEquals(200.0D, solo.money(), 0.0001D);
        assertEquals(20L, solo.claimBlocks());
        assertEquals(0, solo.xp());
    }
}
