package com.aegisguard.protection;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Specification of "may this player enter". A new entry path must call
 * {@link EntryRules#decide} and add a row here.
 */
class EntryRulesTest {

    @Test
    void bannedBeatsARoleOverrideThatAllows() {
        assertEquals(EntryRules.Verdict.DENY_BANNED,
                EntryRules.decide(true, Boolean.TRUE, true, true, true));
    }

    @Test
    void roleOverrideTrueAllowsAClosedClaim() {
        assertEquals(EntryRules.Verdict.ALLOW,
                EntryRules.decide(false, Boolean.TRUE, false, false, false));
    }

    @Test
    void roleOverrideFalseDeniesAnOpenClaim() {
        assertEquals(EntryRules.Verdict.DENY_PRIVATE,
                EntryRules.decide(false, Boolean.FALSE, true, true, true));
    }

    @Test
    void closedClaimWithInteractTrustAllows() {
        assertEquals(EntryRules.Verdict.ALLOW,
                EntryRules.decide(false, null, false, true, false));
    }

    @Test
    void closedClaimWithAllianceEntryAllows() {
        assertEquals(EntryRules.Verdict.ALLOW,
                EntryRules.decide(false, null, false, false, true));
    }

    @Test
    void closedClaimWithNothingDenies() {
        assertEquals(EntryRules.Verdict.DENY_PRIVATE,
                EntryRules.decide(false, null, false, false, false));
    }

    @Test
    void openClaimAllows() {
        assertEquals(EntryRules.Verdict.ALLOW,
                EntryRules.decide(false, null, true, false, false));
    }

    @Test
    void staffBypassIsNotARuleInput() {
        // No staff argument. A closed claim still denies; ProtectionManager
        // skips this call for admins and bypass mode.
        assertEquals(EntryRules.Verdict.DENY_PRIVATE,
                EntryRules.decide(false, null, false, false, false));
    }
}
