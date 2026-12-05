package com.aegisguard.data;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An expired zone rental ends access immediately, but the deposit is still
 * that renter's money. Forgetting the payer when the term lapses makes a
 * later restore drop the deposit.
 */
class ZoneRentEscrowTest {

    @Test
    void expiryKeepsThePayerWhileTheDepositIsHeld() {
        UUID renter = UUID.randomUUID();
        Plot plot = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 8, 8);
        Zone zone = new Zone(plot, "Loft", 1, 2, 3, 4, 5, 6);
        zone.setDeposit(14D);
        zone.setHeldDeposit(14D);
        zone.setRentState(renter, System.currentTimeMillis() - 1_000L);
        zone.addGuest(UUID.randomUUID());

        assertFalse(zone.isRented(), "the term has ended");
        assertNull(zone.getRenter());
        assertEquals(14D, zone.getHeldDeposit(), "expiry must not spend the deposit");
        assertEquals(renter, zone.getStoredRenter(), "the payer has to stay attached to the deposit");
        assertTrue(zone.getGuestAccess().isEmpty(), "access still ends");

        assertFalse(zone.isRented());
        assertEquals(renter, zone.getStoredRenter(), "a second expiry check must not forget the payer");
    }

    @Test
    void refundThenEvictClearsThePayer() {
        UUID renter = UUID.randomUUID();
        Plot plot = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 8, 8);
        Zone zone = new Zone(plot, "Loft", 1, 2, 3, 4, 5, 6);
        zone.rentTo(renter, 60_000L, 14D);

        assertEquals(14D, zone.takeHeldDeposit());
        zone.evict();

        assertNull(zone.getStoredRenter());
        assertEquals(0D, zone.getHeldDeposit());
        assertFalse(zone.isRented());
    }
}
