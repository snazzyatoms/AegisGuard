package com.aegisguard.protection;

import org.jetbrains.annotations.Nullable;

/**
 * Pure "may this player enter this claim" decision. Every entry path (walk,
 * teleport, respawn, join, and vehicle) must call {@link #decide} and add a
 * row to {@code EntryRulesTest}.
 *
 * <p>The ban flag is checked before the role override. {@code Plot#resolveRoleFlagOverride}
 * collapses a ban to {@code FALSE} and ownership to {@code TRUE}, so callers pass
 * {@code Plot#isBanned} separately — matching the walk-in check, which rejects a
 * ban before it consults the entry flag.
 */
public final class EntryRules {

    private EntryRules() {}

    public enum Verdict {
        ALLOW,
        DENY_BANNED,
        DENY_PRIVATE
    }

    /**
     * Mirrors the walk-in ban check plus {@code ProtectionManager} entry denial.
     *
     * @param banned             {@code Plot#isBanned(player)}
     * @param roleEntryOverride  {@code Plot#resolveRoleFlagOverride(player, "entry")}:
     *                           TRUE, FALSE, or null when the role inherits
     * @param entryFlagOpen      plot entry flag ({@code true} means the claim is public)
     * @param hasInteractTrust   player holds INTERACT on the claim
     * @param allianceEntry      alliance entry admits this player
     */
    public static Verdict decide(boolean banned,
                                 @Nullable Boolean roleEntryOverride,
                                 boolean entryFlagOpen,
                                 boolean hasInteractTrust,
                                 boolean allianceEntry) {
        if (banned) {
            return Verdict.DENY_BANNED;
        }
        if (roleEntryOverride != null) {
            return roleEntryOverride ? Verdict.ALLOW : Verdict.DENY_PRIVATE;
        }
        if (!entryFlagOpen && !hasInteractTrust && !allianceEntry) {
            return Verdict.DENY_PRIVATE;
        }
        return Verdict.ALLOW;
    }
}
