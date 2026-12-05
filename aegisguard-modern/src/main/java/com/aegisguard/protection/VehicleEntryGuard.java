package com.aegisguard.protection;

import com.aegisguard.data.Plot;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/**
 * Which riders must leave a vehicle that just crossed into a claim.
 * {@code VehicleMoveEvent} cannot be cancelled, so the listener ejects this
 * list and teleports them back. Staying inside one plot, riding out into
 * wilderness, and an empty vehicle eject nobody.
 */
final class VehicleEntryGuard {

    private VehicleEntryGuard() {}

    static List<UUID> passengersToEject(@Nullable Plot from,
                                        @Nullable Plot to,
                                        List<UUID> passengerIds,
                                        Function<UUID, EntryRules.Verdict> verdicts) {
        if (passengerIds == null || passengerIds.isEmpty() || to == null || to.equals(from)) {
            return List.of();
        }
        List<UUID> eject = new ArrayList<>();
        for (UUID passengerId : passengerIds) {
            if (passengerId == null) {
                continue;
            }
            EntryRules.Verdict verdict = verdicts == null
                    ? EntryRules.Verdict.ALLOW
                    : verdicts.apply(passengerId);
            if (verdict != null && verdict != EntryRules.Verdict.ALLOW) {
                eject.add(passengerId);
            }
        }
        return List.copyOf(eject);
    }
}
