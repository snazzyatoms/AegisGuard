package com.aegisguard.config;

/**
 * Canonical config key paths and their single defaults.
 *
 * <p>Each constant pairs a path with the value shipped in
 * {@code src/main/resources/config.yml}; every read of that key must go through
 * the {@link AGConfig} accessor so all call sites agree when a key is absent.
 * {@code ConfigDefaultsTest} pins each default to the shipped file and
 * {@code ConfigFallbackAuditTest} blocks raw reads of these paths.
 */
public final class ConfigKeys {

    private ConfigKeys() {}

    /** First-claim area cap. config.yml ships 100. */
    public static final String FIRST_CLAIM_MAX_AREA = "claim_blocks.first_claim_limit.max_area";
    public static final long FIRST_CLAIM_MAX_AREA_DEFAULT = 100L;

    /** Starting claim-block balance. config.yml ships 500. */
    public static final String STARTING_BLOCKS = "claim_blocks.starting_blocks";
    public static final long STARTING_BLOCKS_DEFAULT = 500L;

    /** Legacy alias for {@link #STARTING_BLOCKS}, kept for migration reads only. */
    public static final String STARTER_AMOUNT_LEGACY = "claim_blocks.starter_amount";

    /** Master switch for the active mob barrier. config.yml ships true. */
    public static final String MOB_BARRIER_ENABLED = "mob_barrier.enabled";
    public static final boolean MOB_BARRIER_ENABLED_DEFAULT = true;

    /** Absolute maximum expansion radius. config.yml ships 200. */
    public static final String EXPANSION_MAX_RADIUS_GLOBAL = "expansions.max_radius_global";
    public static final int EXPANSION_MAX_RADIUS_GLOBAL_DEFAULT = 200;

    /** ClaimBlocks price to merge two claims. config.yml ships 500. */
    public static final String CLAIMS_MERGING_COST = "claims.merging.cost";
    public static final double CLAIMS_MERGING_COST_DEFAULT = 500.0D;
}
