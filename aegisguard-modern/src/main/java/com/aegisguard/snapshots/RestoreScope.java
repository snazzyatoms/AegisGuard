package com.aegisguard.snapshots;

import java.util.EnumSet;
import java.util.Set;

/** Independently restorable portions of a claim snapshot. */
public enum RestoreScope {
    IDENTITY_AND_BOUNDS,
    FLAGS,
    MEMBERS_AND_ROLES,
    BANS,
    GUEST_PASSES,
    ALLIANCE_ACCESS,
    LOCKDOWN,
    NOTICEBOARD,
    PLOT_SETTINGS,
    ECONOMY,
    PROGRESSION,
    SOCIAL,
    ZONES_AND_STALLS,
    BUILD,
    FULL_DATA,
    /** Cosmetic identity only: name, greetings, titles, particles, arrival style. */
    PRESENTATION,
    /**
     * Marker for owner-initiated restores. Strips every scope that carries money, land,
     * sale/rent state, or progression, and makes build restores keep live container contents.
     */
    SELF_SERVICE;

    private static final EnumSet<RestoreScope> DATA_SCOPES = EnumSet.of(
            IDENTITY_AND_BOUNDS, FLAGS, MEMBERS_AND_ROLES, BANS,
            GUEST_PASSES, ALLIANCE_ACCESS, LOCKDOWN, NOTICEBOARD,
            PLOT_SETTINGS, ECONOMY, PROGRESSION, SOCIAL, ZONES_AND_STALLS);

    private static final EnumSet<RestoreScope> SELF_SERVICE_SCOPES = EnumSet.of(
            SELF_SERVICE, FLAGS, MEMBERS_AND_ROLES, BANS, GUEST_PASSES,
            ALLIANCE_ACCESS, LOCKDOWN, NOTICEBOARD, PRESENTATION);

    private static final EnumSet<RestoreScope> SELF_SERVICE_FORBIDDEN = EnumSet.of(
            FULL_DATA, IDENTITY_AND_BOUNDS, PLOT_SETTINGS, ECONOMY,
            PROGRESSION, SOCIAL, ZONES_AND_STALLS);

    public static EnumSet<RestoreScope> normalize(Set<RestoreScope> requested) {
        EnumSet<RestoreScope> scopes = requested == null || requested.isEmpty()
                ? EnumSet.of(FULL_DATA, BUILD)
                : EnumSet.copyOf(requested);
        if (scopes.contains(SELF_SERVICE)) {
            scopes.removeAll(SELF_SERVICE_FORBIDDEN);
            // A bare marker still means "owner restore" — guarantee the safe subset
            // rather than restoring nothing because the caller forgot to add scopes.
            scopes.addAll(SELF_SERVICE_SCOPES);
            return scopes;
        }
        if (scopes.remove(FULL_DATA)) scopes.addAll(DATA_SCOPES);
        return scopes;
    }

    public static EnumSet<RestoreScope> fullData() {
        return EnumSet.copyOf(DATA_SCOPES);
    }

    /** The only scopes a plot owner may restore on their own. */
    public static EnumSet<RestoreScope> selfService(boolean includeBuild) {
        EnumSet<RestoreScope> scopes = EnumSet.copyOf(SELF_SERVICE_SCOPES);
        if (includeBuild) scopes.add(BUILD);
        return scopes;
    }

    public static boolean isSelfService(Set<RestoreScope> scopes) {
        return scopes != null && scopes.contains(SELF_SERVICE);
    }

    public static boolean includesData(Set<RestoreScope> scopes) {
        if (scopes == null) return false;
        for (RestoreScope scope : scopes) {
            if (scope != BUILD && scope != SELF_SERVICE) return true;
        }
        return false;
    }
}
