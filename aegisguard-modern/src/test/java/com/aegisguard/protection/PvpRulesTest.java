package com.aegisguard.protection;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Specification of "may A hurt B". A new damage path must call {@link PvpRules#decide}
 * and add a row here.
 */
class PvpRulesTest {

    private final UUID attacker = UUID.randomUUID();
    private final UUID victim = UUID.randomUUID();
    private final UUID plot = UUID.randomUUID();

    @Test
    void victimProtectedIsDenied() {
        assertEquals(PvpRules.Verdict.DENY_VICTIM_PROTECTED, decide(false, true, true));
    }

    @Test
    void attackerProtectedIsDeniedWhenToggleOn() {
        assertEquals(PvpRules.Verdict.DENY_ATTACKER_PROTECTED, decide(true, false, true));
    }

    @Test
    void attackerProtectedIsAllowedWhenToggleOff() {
        assertEquals(PvpRules.Verdict.ALLOW, decide(true, false, false));
    }

    @Test
    void bothUnprotectedIsAllowed() {
        assertEquals(PvpRules.Verdict.ALLOW, decide(false, false, true));
    }

    @Test
    void selfDamageIsAllowedEvenWhenProtected() {
        PvpRules.Side protectedSide = new PvpRules.Side(plot, true);
        assertEquals(PvpRules.Verdict.ALLOW,
                PvpRules.decide(attacker, attacker, protectedSide, protectedSide, true));
    }

    @Test
    void nullPlotsAreAllowed() {
        PvpRules.Side wilderness = new PvpRules.Side(null, false);
        assertEquals(PvpRules.Verdict.ALLOW,
                PvpRules.decide(attacker, victim, wilderness, wilderness, true));
    }

    @Test
    void bothSidesProtectedDeniesTheVictimFirst() {
        assertEquals(PvpRules.Verdict.DENY_VICTIM_PROTECTED, decide(true, true, true));
    }

    @Test
    void matrixCoversWhoIsInsideAProtectedClaim() {
        assertEquals(PvpRules.Verdict.DENY_VICTIM_PROTECTED, decide(false, true, true), "victim inside");
        assertEquals(PvpRules.Verdict.DENY_ATTACKER_PROTECTED, decide(true, false, true), "attacker inside");
        assertEquals(PvpRules.Verdict.DENY_VICTIM_PROTECTED, decide(true, true, true), "both inside");
        assertEquals(PvpRules.Verdict.ALLOW, decide(false, false, true), "neither inside");
    }

    @Test
    void projectileTntAndTamedPetShareTheProtectedVictimDecision() {
        // DamageSources attributes an arrow, primed TNT, and a tamed pet to the
        // owning player before this decision. Each source then denies the same way.
        PvpRules.Side outside = new PvpRules.Side(null, false);
        PvpRules.Side inside = new PvpRules.Side(plot, true);
        assertEquals(PvpRules.Verdict.DENY_VICTIM_PROTECTED,
                PvpRules.decide(attacker, victim, outside, inside, true), "projectile");
        assertEquals(PvpRules.Verdict.DENY_VICTIM_PROTECTED,
                PvpRules.decide(attacker, victim, outside, inside, true), "tnt");
        assertEquals(PvpRules.Verdict.DENY_VICTIM_PROTECTED,
                PvpRules.decide(attacker, victim, outside, inside, true), "tamed pet");
    }

    private PvpRules.Verdict decide(boolean attackerProtected, boolean victimProtected, boolean blockFromProtected) {
        return PvpRules.decide(
                attacker,
                victim,
                new PvpRules.Side(attackerProtected ? plot : null, attackerProtected),
                new PvpRules.Side(victimProtected ? plot : null, victimProtected),
                blockFromProtected);
    }
}
