package com.aegisguard.snapshots;

import com.aegisguard.data.Plot;
import com.aegisguard.data.Zone;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A self-restore may only keep a saved spawn that still lies inside the plot's
 * current bounds — otherwise an owner could shrink their claim, then restore a
 * spawn point that now sits in a neighbor's land or in the wild.
 */
class PlotSnapshotStateTest {

    private static Plot plot() {
        return new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 20, 20);
    }

    @Test
    void spawnInsideBoundsAcceptsInteriorAndEdgeBlocks() {
        Plot plot = plot();
        assertTrue(PlotSnapshotState.spawnInsideBounds(plot, "world,10,70,10"));
        assertTrue(PlotSnapshotState.spawnInsideBounds(plot, "world,0,70,0"));
        assertTrue(PlotSnapshotState.spawnInsideBounds(plot, "world,20.9,70,20.9"),
                "the far edge is inclusive");
    }

    @Test
    void spawnInsideBoundsRejectsNeighboringLand() {
        Plot plot = plot();
        assertFalse(PlotSnapshotState.spawnInsideBounds(plot, "world,21,70,10"),
                "one block past the boundary is outside");
        assertFalse(PlotSnapshotState.spawnInsideBounds(plot, "world,-1,70,10"));
        assertFalse(PlotSnapshotState.spawnInsideBounds(plot, "world,10,70,500"));
    }

    @Test
    void spawnInsideBoundsRejectsOtherWorldsAndGarbage() {
        Plot plot = plot();
        assertFalse(PlotSnapshotState.spawnInsideBounds(plot, "world_nether,10,70,10"));
        assertFalse(PlotSnapshotState.spawnInsideBounds(plot, "not-a-spawn"));
        assertFalse(PlotSnapshotState.spawnInsideBounds(plot, "world,abc,70,10"));
        assertFalse(PlotSnapshotState.spawnInsideBounds(plot, ""));
        assertFalse(PlotSnapshotState.spawnInsideBounds(plot, null));
        assertFalse(PlotSnapshotState.spawnInsideBounds(null, "world,10,70,10"));
    }

    @Test
    void economyRestoreKeepsListingsAfterTheAuctionAndRentalEnded() {
        UUID renter = UUID.randomUUID();
        UUID bidder = UUID.randomUUID();
        Plot source = plot();
        source.setForSale(true, 80D);
        source.setForRent(true, 12D);
        source.setRenter(renter, 999L);
        source.setForAuction(true);
        source.setAuctionStartPrice(40D);
        source.setCurrentBid(90D, bidder);
        source.setAuctionEndTime(12_345L);
        source.setAuctionExtensions(4);
        String encoded = PlotSnapshotState.capture(source);

        Plot live = plot();
        live.setForSale(false);
        live.setForRent(false);
        live.setForAuction(false);
        live.setAuctionExtensions(7);
        PlotSnapshotState.restore(live, encoded, EnumSet.of(RestoreScope.ECONOMY));

        assertTrue(live.isForSale());
        assertEquals(80D, live.getSalePrice());
        assertTrue(live.isForRent());
        assertEquals(12D, live.getRentPrice());
        assertNull(live.getCurrentRenter());
        assertEquals(0L, live.getRentExpires());
        assertTrue(live.isForAuction());
        assertEquals(40D, live.getAuctionStartPrice());
        assertEquals(12_345L, live.getAuctionEndTime());
        assertEquals(0D, live.getCurrentBid());
        assertNull(live.getCurrentBidder());
        assertEquals(0, live.getAuctionExtensions());
    }

    @Test
    void zoneRestoreKeepsTheRoomButNotTheHeldDepositOrRenter() {
        UUID renter = UUID.randomUUID();
        UUID guest = UUID.randomUUID();
        Plot source = plot();
        Zone zone = new Zone(source, "Loft", 1, 2, 3, 4, 5, 6);
        zone.setRentPrice(9D);
        zone.setDeposit(14D);
        zone.setHeldDeposit(14D);
        zone.setRentState(renter, 55_000L);
        zone.addGuest(guest);
        source.addZone(zone);
        String encoded = PlotSnapshotState.capture(source);

        Plot live = plot();
        PlotSnapshotState.restore(live, encoded, EnumSet.of(RestoreScope.ZONES_AND_STALLS));

        assertEquals(1, live.getZones().size());
        Zone restored = live.getZones().get(0);
        assertEquals("Loft", restored.getName());
        assertEquals(9D, restored.getRentPrice());
        assertEquals(14D, restored.getDeposit());
        assertEquals(0D, restored.getHeldDeposit());
        assertNull(restored.getStoredRenter());
        assertEquals(0L, restored.getRentExpiration());
        assertTrue(restored.hasGuest(guest));
    }

    @Test
    void spawnInsideBoundsHandlesNegativeCornerOrdering() {
        // Bounds may be stored with either corner first — min/max must normalize.
        Plot plot = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 20, 20, 0, 0);
        assertTrue(PlotSnapshotState.spawnInsideBounds(plot, "world,5,70,5"));
        assertFalse(PlotSnapshotState.spawnInsideBounds(plot, "world,30,70,30"));
    }
}
