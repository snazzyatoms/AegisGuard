package com.aegisguard.snapshots;

import com.aegisguard.data.Plot;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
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
    void spawnInsideBoundsHandlesNegativeCornerOrdering() {
        // Bounds may be stored with either corner first — min/max must normalize.
        Plot plot = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 20, 20, 0, 0);
        assertTrue(PlotSnapshotState.spawnInsideBounds(plot, "world,5,70,5"));
        assertFalse(PlotSnapshotState.spawnInsideBounds(plot, "world,30,70,30"));
    }
}
