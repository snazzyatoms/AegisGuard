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

    private PvpRules.Verdict decide(boolean attackerProtected, boolean victimProtected, boolean blockFromProtected) {
        return PvpRules.decide(
                attacker,
                victim,
                new PvpRules.Side(attackerProtected ? plot : null, attackerProtected),
                new PvpRules.Side(victimProtected ? plot : null, victimProtected),
                blockFromProtected);
    }
}
