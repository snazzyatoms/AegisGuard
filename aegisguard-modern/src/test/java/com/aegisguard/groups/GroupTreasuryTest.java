package com.aegisguard.groups;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.territory.PlotDeletionService;
import com.aegisguard.territory.TerritoryLifeService;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #183 — pooled group-treasury money is real Vault money: it must be paid
 * back or moved on every path that removes its container (disband, group-plot
 * deletion, merge absorption), never silently destroyed — unless the owner
 * explicitly configures {@code on_dissolve: DESTROY}.
 */
class GroupTreasuryTest {

    private AegisGuard plugin;
    private GroupManager groups;
    private IDataStore store;
    private TerritoryLifeService life;
    private YamlConfiguration config;
    private GroupTreasury treasury;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        groups = mock(GroupManager.class);
        store = mock(IDataStore.class);
        life = mock(TerritoryLifeService.class);
        config = new YamlConfiguration();
        when(plugin.groups()).thenReturn(groups);
        when(plugin.store()).thenReturn(store);
        when(plugin.territoryLife()).thenReturn(life);
        when(plugin.getConfig()).thenReturn(config);
        treasury = new GroupTreasury(plugin);
    }

    @Test
    void disbandRefundsLeaderAndZeroesBalance() {
        UUID leader = UUID.randomUUID();
        PlotGroup group = new PlotGroup(UUID.randomUUID(), "Vaulted", leader, 1L);
        group.setTreasuryBalance(400.0D);

        double settled = treasury.settleOnDisband(group);

        assertEquals(400.0D, settled, 0.0001D);
        assertEquals(0.0D, group.getTreasuryBalance(), 0.0001D);
        verify(life).addSettlement(eq(leader), eq(400.0D), any());
    }

    @Test
    void disbandDestroyPolicyDropsWithoutPaying() {
        config.set("group_plots.treasury.on_dissolve", "DESTROY");
        PlotGroup group = new PlotGroup(UUID.randomUUID(), "Vaulted", UUID.randomUUID(), 1L);
        group.setTreasuryBalance(400.0D);

        double settled = treasury.settleOnDisband(group);

        assertEquals(400.0D, settled, 0.0001D);
        assertEquals(0.0D, group.getTreasuryBalance(), 0.0001D);
        verify(life, never()).addSettlement(any(), anyDouble(), any());
    }

    @Test
    void disbandReturnToGroupStillPaysLeaderBecauseGroupIsGone() {
        config.set("group_plots.treasury.on_dissolve", "RETURN_TO_GROUP");
        UUID leader = UUID.randomUUID();
        PlotGroup group = new PlotGroup(UUID.randomUUID(), "Vaulted", leader, 1L);
        group.setTreasuryBalance(250.0D);

        treasury.settleOnDisband(group);

        verify(life).addSettlement(eq(leader), eq(250.0D), any());
    }

    @Test
    void mergeMovesTreasuryToSurvivingGroupPlot() {
        PlotGroup group = new PlotGroup(UUID.randomUUID(), "Merged", UUID.randomUUID(), 1L);
        Plot deleted = groupPlot(group);
        Plot survivor = groupPlot(group);
        group.setLinkedPlotId(survivor.getPlotId());
        when(groups.getGroup(group.getId())).thenReturn(group);
        when(store.getPlotById(survivor.getPlotId())).thenReturn(survivor);
        deleted.setTreasuryBalance(300.0D);

        double settled = treasury.settleOnPlotDeletion(deleted, PlotDeletionService.DeletionReason.MERGE);

        assertEquals(300.0D, settled, 0.0001D);
        assertEquals(0.0D, deleted.getTreasuryBalance(), 0.0001D);
        assertEquals(300.0D, survivor.getTreasuryBalance(), 0.0001D);
        verify(store).savePlot(survivor);
    }

    @Test
    void plotDeletionReturnsBalanceToGroupTreasury() {
        config.set("group_plots.treasury.on_dissolve", "RETURN_TO_GROUP");
        PlotGroup group = new PlotGroup(UUID.randomUUID(), "Homeless", UUID.randomUUID(), 1L);
        // A nonzero balance on a linked group is a mirrored copy, not extra
        // money — the settle clears it before moving the real pool over.
        group.setTreasuryBalance(100.0D);
        Plot deleted = groupPlot(group);
        deleted.setTreasuryBalance(300.0D);
        when(groups.getGroup(group.getId())).thenReturn(group);

        double settled = treasury.settleOnPlotDeletion(deleted, PlotDeletionService.DeletionReason.UNCLAIM);

        assertEquals(300.0D, settled, 0.0001D);
        assertEquals(0.0D, deleted.getTreasuryBalance(), 0.0001D);
        assertEquals(300.0D, group.getTreasuryBalance(), 0.0001D);
        verify(groups).saveAsync();
        verify(life, never()).addSettlement(any(), anyDouble(), any());
    }

    @Test
    void plotDeletionDefaultsToRefundingLeader() {
        PlotGroup group = new PlotGroup(UUID.randomUUID(), "Vaulted", UUID.randomUUID(), 1L);
        Plot deleted = groupPlot(group);
        deleted.setTreasuryBalance(300.0D);
        when(groups.getGroup(group.getId())).thenReturn(group);

        treasury.settleOnPlotDeletion(deleted, PlotDeletionService.DeletionReason.UNCLAIM);

        verify(life).addSettlement(eq(group.getLeader()), eq(300.0D), any());
    }

    @Test
    void settleClearsMirroredGroupBalance() {
        // Zone rent was historically credited to the plot AND the group —
        // the same payment counted twice. The plot copy is the real pool;
        // the group's copy is a phantom that must not pay out again later.
        PlotGroup group = new PlotGroup(UUID.randomUUID(), "Mirrored", UUID.randomUUID(), 1L);
        group.setTreasuryBalance(300.0D);
        Plot deleted = groupPlot(group);
        deleted.setTreasuryBalance(300.0D);
        when(groups.getGroup(group.getId())).thenReturn(group);

        treasury.settleOnPlotDeletion(deleted, PlotDeletionService.DeletionReason.UNCLAIM);

        assertEquals(0.0D, group.getTreasuryBalance(), 0.0001D,
                "Mirrored group balance must be cleared, not settled a second time");
        verify(life).addSettlement(eq(group.getLeader()), eq(300.0D), any());
    }

    @Test
    void zeroBalanceSettlesNothing() {
        PlotGroup group = new PlotGroup(UUID.randomUUID(), "Empty", UUID.randomUUID(), 1L);

        assertEquals(0.0D, treasury.settleOnDisband(group), 0.0001D);
        verify(life, never()).addSettlement(any(), anyDouble(), any());
    }

    @Test
    void nonGroupPlotIsIgnored() {
        Plot plot = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 10, 10);
        plot.setTreasuryBalance(999.0D);

        assertEquals(0.0D, treasury.settleOnPlotDeletion(plot, PlotDeletionService.DeletionReason.UNCLAIM), 0.0001D);
        assertEquals(999.0D, plot.getTreasuryBalance(), 0.0001D);
    }

    private Plot groupPlot(PlotGroup group) {
        Plot plot = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 10, 10);
        plot.setGroupPlot(true);
        plot.setGroupId(group.getId());
        return plot;
    }
}
