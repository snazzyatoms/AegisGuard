package com.aegisguard.groups;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.OptionalInt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PartyMapLedgerTest {

    @Test
    void repeatedUseReusesALoadedIdIncludingZero() {
        assertEquals(OptionalInt.of(4), PartyMapLedger.reuse(4, true));
        assertEquals(OptionalInt.of(4), PartyMapLedger.reuse(4, true));
        assertEquals(OptionalInt.of(0), PartyMapLedger.reuse(0, true));
    }

    @Test
    void missingOrUnloadedIdsAllocateInsteadOfReusing() {
        assertEquals(OptionalInt.empty(), PartyMapLedger.reuse(PartyMapLedger.UNASSIGNED, false));
        assertEquals(OptionalInt.empty(), PartyMapLedger.reuse(PartyMapLedger.UNASSIGNED, true));
        assertEquals(OptionalInt.empty(), PartyMapLedger.reuse(9, false));
    }

    @Test
    void cooldownBlocksOnlyTheOpenWindow() {
        assertFalse(PartyMapLedger.coolingDown(null, 50_000L));
        assertTrue(PartyMapLedger.coolingDown(40_000L, 49_999L));
        assertFalse(PartyMapLedger.coolingDown(40_000L, 50_000L));
        assertFalse(PartyMapLedger.coolingDown(60_000L, 50_000L));
    }

    @Test
    void handoutClearsEveryTaggedMapAndJoinKeepsOneMatch() {
        List<Integer> slots = Arrays.asList(null, 7, 7, 3, null, PartyMapLedger.UNASSIGNED);
        assertEquals(List.of(1, 2, 3, 5), PartyMapLedger.staleIndexes(slots, 7, false));
        assertEquals(List.of(2, 3, 5), PartyMapLedger.staleIndexes(slots, 7, true));
        assertEquals(List.of(1, 2, 3, 5), PartyMapLedger.staleIndexes(slots, PartyMapLedger.UNASSIGNED, true));
    }
}
