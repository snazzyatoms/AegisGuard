package com.aegisguard.commands;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #218 — the /ag activity filter argument: "members" returns only
 * member/moderation types, "wards" only ward types, "all"/missing arg
 * means no filter, anything else is rejected.
 */
class MarketActivityFilterTest {

    @Test
    void membersFilterReturnsOnlyMemberTypes() {
        Set<String> members = MarketCommands.activityTypeFilter("members");
        assertTrue(members.containsAll(Set.of(
                "MEMBER_ROLE", "MEMBER_REMOVED", "ROLE_FLAG",
                "PLAYER_BANNED", "PLAYER_UNBANNED", "PLAYER_KICKED")));
        assertFalse(members.contains("WARD_CHANGED"));
        assertFalse(members.contains("PRESET_APPLIED"));
    }

    @Test
    void wardsFilterReturnsOnlyWardTypes() {
        Set<String> wards = MarketCommands.activityTypeFilter("wards");
        assertTrue(wards.containsAll(Set.of("WARD_CHANGED", "PRESET_APPLIED")));
        assertFalse(wards.contains("MEMBER_ROLE"));
    }

    @Test
    void allAndMissingArgMeanNoFilterAndUnknownIsRejected() {
        assertNull(MarketCommands.activityTypeFilter("all"));
        assertNull(MarketCommands.activityTypeFilter(null));
        assertNull(MarketCommands.activityTypeFilter(" "));
        assertTrue(MarketCommands.activityTypeFilter("bogus").isEmpty());
    }
}
