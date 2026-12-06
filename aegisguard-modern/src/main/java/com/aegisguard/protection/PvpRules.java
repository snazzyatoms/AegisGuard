package com.aegisguard.protection;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Pure "may A hurt B" decision. Every player-damage path (hit, potion, combust)
 * must call {@link #decide} and add a row to {@code PvpRulesTest}.
 *
 * <p>{@code protectedHere} is already resolved by the caller the way claim PvP
 * is resolved today: plot flag, role-flag override, admin handling. A null plot
 * is {@code protectedHere == false}. The claim flag {@code pvp} is true when
 * protection is active.
 */
public final class PvpRules {

    private PvpRules() {}

    /** One end of a hit. */
    public record Side(@Nullable UUID plotId, boolean protectedHere) {}

    public enum Verdict {
        ALLOW,
        DENY_VICTIM_PROTECTED,
        DENY_ATTACKER_PROTECTED
    }

    public static Verdict decide(UUID attackerId, UUID victimId, Side attacker, Side victim,
                                 boolean blockFromProtected) {
        if (attackerId != null && attackerId.equals(victimId)) {
            return Verdict.ALLOW;
        }
        if (victim.protectedHere()) {
            return Verdict.DENY_VICTIM_PROTECTED;
        }
        if (blockFromProtected && attacker.protectedHere()) {
            return Verdict.DENY_ATTACKER_PROTECTED;
        }
        return Verdict.ALLOW;
    }
}
