package com.aegisguard.listeners;

import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The sweeper reads plots immediately and only removes them inside the
 * global-region task. A second pass after that task runs finds nothing.
 */
class BannedPlotSweeperTest {

    private final Map<UUID, List<Plot>> plots = new HashMap<>();
    private IDataStore store;
    private final List<Runnable> globalRegion = new ArrayList<>();

    private UUID banned;
    private UUID innocent;
    private Plot bannedPlot;
    private Plot innocentPlot;

    @BeforeEach
    void setUp() {
        banned = UUID.randomUUID();
        innocent = UUID.randomUUID();
        bannedPlot = new Plot(UUID.randomUUID(), banned, "Banned", "world", 0, 0, 15, 15);
        innocentPlot = new Plot(UUID.randomUUID(), innocent, "Innocent", "world", 64, 0, 79, 15);
        plots.put(banned, new ArrayList<>(List.of(bannedPlot)));
        plots.put(innocent, new ArrayList<>(List.of(innocentPlot)));

        store = mock(IDataStore.class);
        when(store.getPlots(any())).thenAnswer(invocation -> {
            UUID owner = invocation.getArgument(0);
            List<Plot> owned = plots.get(owner);
            return owned == null ? List.of() : List.copyOf(owned);
        });
        doAnswer(invocation -> {
            UUID owner = invocation.getArgument(0);
            UUID plotId = invocation.getArgument(1);
            List<Plot> owned = plots.get(owner);
            if (owned != null) owned.removeIf(plot -> plotId.equals(plot.getPlotId()));
            return null;
        }).when(store).removePlot(any(), any());
    }

    @Test
    void bannedOwnersAreRemovedOnlyInsideTheGlobalRegionTask() {
        int scheduled = BannedPlotSweeper.sweep(List.of(banned), store, p -> store.removePlot(p.getOwner(), p.getPlotId()), globalRegion::add);

        assertEquals(1, scheduled);
        assertEquals(1, globalRegion.size());
        verify(store, never()).removePlot(any(), any());
        assertEquals(1, plots.get(banned).size());

        globalRegion.get(0).run();

        assertTrue(plots.get(banned).isEmpty());
        assertEquals(List.of(innocentPlot), plots.get(innocent));
        verify(store).removePlot(banned, bannedPlot.getPlotId());
        verify(store, never()).removePlot(org.mockito.ArgumentMatchers.eq(innocent), any());
    }

    @Test
    void secondSweepAfterTheTaskRunsRemovesNothing() {
        BannedPlotSweeper.sweep(List.of(banned), store, p -> store.removePlot(p.getOwner(), p.getPlotId()), globalRegion::add);
        assertEquals(1, globalRegion.size());
        globalRegion.get(0).run();

        globalRegion.clear();
        int again = BannedPlotSweeper.sweep(List.of(banned), store, p -> store.removePlot(p.getOwner(), p.getPlotId()), globalRegion::add);

        assertEquals(0, again);
        assertTrue(globalRegion.isEmpty());
        assertTrue(plots.get(banned).isEmpty());
        assertEquals(List.of(innocentPlot), plots.get(innocent));
    }

    @Test
    void emptyBanListDoesNothing() {
        int scheduled = BannedPlotSweeper.sweep(List.of(), store, p -> store.removePlot(p.getOwner(), p.getPlotId()), globalRegion::add);

        assertEquals(0, scheduled);
        assertTrue(globalRegion.isEmpty());
        verify(store, never()).getPlots(any());
        verify(store, never()).removePlot(any(), any());
    }
}
