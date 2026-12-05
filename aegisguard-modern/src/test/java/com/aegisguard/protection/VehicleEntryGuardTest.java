package com.aegisguard.protection;

import com.aegisguard.data.Plot;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Riders crossing a border on a boat, horse, or minecart. The guard decides
 * who is ejected; the listener teleports that vehicle back because a vehicle
 * move cannot be cancelled.
 */
class VehicleEntryGuardTest {

    @Test
    void crossingIntoAPrivatePlotEjectsOnlyTheUntrustedRider() {
        Plot outside = plot(0, 0, 16, 16);
        Plot claim = plot(32, 32, 64, 64);
        claim.setFlag("entry", false);

        UUID trusted = UUID.randomUUID();
        UUID untrusted = UUID.randomUUID();
        List<UUID> eject = VehicleEntryGuard.passengersToEject(
                outside,
                claim,
                List.of(trusted, untrusted),
                id -> untrusted.equals(id) ? EntryRules.Verdict.DENY_PRIVATE : EntryRules.Verdict.ALLOW);

        assertEquals(List.of(untrusted), eject);
        assertEquals(Boolean.FALSE, claim.getFlag("entry", true));
    }

    @Test
    void stayingInsideTheSamePlotEjectsNobody() {
        Plot claim = plot(0, 0, 16, 16);
        claim.setFlag("entry", false);
        UUID rider = UUID.randomUUID();

        assertEquals(List.of(), VehicleEntryGuard.passengersToEject(
                claim,
                claim,
                List.of(rider),
                id -> EntryRules.Verdict.DENY_PRIVATE));
    }

    @Test
    void leavingAPlotIntoWildernessEjectsNobody() {
        Plot claim = plot(0, 0, 16, 16);
        UUID rider = UUID.randomUUID();

        assertEquals(List.of(), VehicleEntryGuard.passengersToEject(
                claim,
                null,
                List.of(rider),
                id -> EntryRules.Verdict.DENY_BANNED));
    }

    @Test
    void emptyVehicleIsIgnored() {
        Plot claim = plot(32, 32, 48, 48);
        claim.setFlag("entry", false);

        assertEquals(List.of(), VehicleEntryGuard.passengersToEject(
                null,
                claim,
                List.of(),
                id -> EntryRules.Verdict.DENY_PRIVATE));
    }

    private static Plot plot(int x1, int z1, int x2, int z2) {
        return new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", x1, z1, x2, z2);
    }
}
