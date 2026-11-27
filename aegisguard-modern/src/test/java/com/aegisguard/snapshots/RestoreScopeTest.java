package com.aegisguard.snapshots;

import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The self-restore safety contract: owner restores must never carry money, land,
 * sale/rent state, or progression, no matter how the scope set was assembled.
 */
class RestoreScopeTest {

    @Test
    void emptyAndNullRequestsMeanFullStaffRestore() {
        for (Set<RestoreScope> request : new Set[] { null, Set.of() }) {
            EnumSet<RestoreScope> scopes = RestoreScope.normalize(request);
            assertTrue(scopes.contains(RestoreScope.ECONOMY)
                    && scopes.contains(RestoreScope.PROGRESSION)
                    && scopes.contains(RestoreScope.IDENTITY_AND_BOUNDS));
            assertTrue(scopes.contains(RestoreScope.BUILD));
            assertFalse(scopes.contains(RestoreScope.FULL_DATA), "marker expands, never stays");
        }
    }

    @Test
    void fullDataExpandsToEveryDataScope() {
        EnumSet<RestoreScope> scopes = RestoreScope.normalize(Set.of(RestoreScope.FULL_DATA));
        for (RestoreScope data : new RestoreScope[] {
                RestoreScope.IDENTITY_AND_BOUNDS, RestoreScope.ECONOMY,
                RestoreScope.PROGRESSION, RestoreScope.PLOT_SETTINGS,
                RestoreScope.SOCIAL, RestoreScope.ZONES_AND_STALLS }) {
            assertTrue(scopes.contains(data), data + " should be restored by FULL_DATA");
        }
        assertFalse(scopes.contains(RestoreScope.FULL_DATA), "marker expands, never stays");
        assertFalse(scopes.contains(RestoreScope.BUILD), "build is opt-in, not implied");
    }

    @Test
    void selfServiceScopesCarryTheMarkerAndSkipMoneyLandAndProgression() {
        EnumSet<RestoreScope> scopes = RestoreScope.selfService(true);
        assertTrue(scopes.contains(RestoreScope.SELF_SERVICE));
        assertTrue(scopes.contains(RestoreScope.PRESENTATION));
        assertTrue(scopes.contains(RestoreScope.BUILD));
        assertTrue(scopes.contains(RestoreScope.MEMBERS_AND_ROLES));
        for (RestoreScope forbidden : new RestoreScope[] {
                RestoreScope.ECONOMY, RestoreScope.IDENTITY_AND_BOUNDS,
                RestoreScope.PLOT_SETTINGS, RestoreScope.PROGRESSION,
                RestoreScope.SOCIAL, RestoreScope.ZONES_AND_STALLS }) {
            assertFalse(scopes.contains(forbidden), forbidden + " must stay staff-only");
        }
        assertFalse(RestoreScope.selfService(false).contains(RestoreScope.BUILD));
    }

    @Test
    void normalizeStripsForbiddenScopesEvenWhenSelfServiceIsMixedWithFullData() {
        // A caller asking for SELF_SERVICE + FULL_DATA (the exact bug that enabled the
        // dupe exploits) must still come out as the safe subset.
        EnumSet<RestoreScope> scopes = RestoreScope.normalize(
                EnumSet.of(RestoreScope.SELF_SERVICE, RestoreScope.FULL_DATA, RestoreScope.BUILD));
        assertTrue(scopes.contains(RestoreScope.SELF_SERVICE));
        assertTrue(scopes.contains(RestoreScope.BUILD));
        for (RestoreScope forbidden : new RestoreScope[] {
                RestoreScope.FULL_DATA, RestoreScope.ECONOMY,
                RestoreScope.IDENTITY_AND_BOUNDS, RestoreScope.PLOT_SETTINGS,
                RestoreScope.PROGRESSION, RestoreScope.SOCIAL,
                RestoreScope.ZONES_AND_STALLS }) {
            assertFalse(scopes.contains(forbidden), forbidden + " must be stripped from self-service");
        }
    }

    @Test
    void bareSelfServiceMarkerExpandsToTheSafeSubset() {
        // normalize must read a lone SELF_SERVICE as "an owner restore" — never an
        // empty restore that silently does nothing.
        EnumSet<RestoreScope> scopes = RestoreScope.normalize(Set.of(RestoreScope.SELF_SERVICE));
        assertTrue(scopes.contains(RestoreScope.MEMBERS_AND_ROLES));
        assertTrue(scopes.contains(RestoreScope.PRESENTATION));
        assertFalse(scopes.contains(RestoreScope.BUILD));
        assertFalse(scopes.contains(RestoreScope.ECONOMY));
    }

    @Test
    void presentationDoesNotExpandIntoFullSettings() {
        EnumSet<RestoreScope> scopes = RestoreScope.normalize(Set.of(RestoreScope.PRESENTATION));
        assertTrue(scopes.contains(RestoreScope.PRESENTATION));
        assertFalse(scopes.contains(RestoreScope.PLOT_SETTINGS));
        assertFalse(RestoreScope.normalize(Set.of(RestoreScope.PRESENTATION, RestoreScope.PLOT_SETTINGS))
                .contains(RestoreScope.SELF_SERVICE));
    }

    @Test
    void markerHelpersReadNormalizedSets() {
        assertTrue(RestoreScope.isSelfService(RestoreScope.selfService(false)));
        assertFalse(RestoreScope.isSelfService(Set.of(RestoreScope.FLAGS)));
        assertFalse(RestoreScope.isSelfService(null));
        assertFalse(RestoreScope.includesData(Set.of(RestoreScope.BUILD, RestoreScope.SELF_SERVICE)));
        assertTrue(RestoreScope.includesData(Set.of(RestoreScope.BUILD, RestoreScope.FLAGS)));
        assertFalse(RestoreScope.includesData(null));
    }
}
