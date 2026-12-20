package com.aegisguard.groups;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.territory.PlotDeletionService;
import com.aegisguard.territory.TerritoryLifeService;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #246 — deposits are named in a per-group ledger. Under
 * {@code REFUND_CONTRIBUTORS} disband and plot deletion pay those shares
 * back; expenses shrink every share pro-rata; the ledger survives save,
 * load, and {@code reloadPreservingChanges}. {@code REFUND_LEADER} is unchanged.
 */
class Issue246GroupTreasuryLedgerTest {

    private AegisGuard plugin;
    private GroupManager groups;
    private YamlConfiguration config;
    private TerritoryLifeService life;
    private GroupTreasury treasury;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        groups = mock(GroupManager.class);
        life = mock(TerritoryLifeService.class);
        config = new YamlConfiguration();
        when(plugin.groups()).thenReturn(groups);
        when(plugin.territoryLife()).thenReturn(life);
        when(plugin.getConfig()).thenReturn(config);
        treasury = new GroupTreasury(plugin);
    }

    @Test
    void disbandPaysEachContributorTheirDeposit() {
        config.set("group_plots.treasury.on_dissolve", "REFUND_CONTRIBUTORS");
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        PlotGroup group = funded(leader, member, 300.0D, 100.0D);

        double settled = treasury.settleOnDisband(group);

        assertEquals(400.0D, settled, 0.0001D);
        assertPaid(Map.of(leader, 300.0D, member, 100.0D));
        assertLedgerCleared(group);
    }

    @Test
    void expenseShrinksSharesProRataBeforeDisband() {
        config.set("group_plots.treasury.on_dissolve", "REFUND_CONTRIBUTORS");
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        PlotGroup group = funded(leader, member, 300.0D, 100.0D);

        assertTrue(group.spendTreasury(200.0D));
        assertTrue(group.contributionsMatch(group.getTreasuryBalance()));
        assertEquals(200.0D, group.getTreasuryBalance(), 0.0001D);
        assertEquals(150.0D, group.getContribution(leader), 0.001D);
        assertEquals(50.0D, group.getContribution(member), 0.001D);

        treasury.settleOnDisband(group);

        assertPaid(Map.of(leader, 150.0D, member, 50.0D));
        assertLedgerCleared(group);
    }

    @Test
    void roundingRemainderGoesToTheLeaderAndNothingIsCreated() {
        config.set("group_plots.treasury.on_dissolve", "REFUND_CONTRIBUTORS");
        UUID leader = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        PlotGroup group = new PlotGroup(UUID.randomUUID(), "Split", leader, 1L);
        group.deposit(first, 1.0D);
        group.deposit(second, 1.0D);
        group.deposit(leader, 1.0D);
        assertTrue(group.contributionsMatch(3.0D));

        assertTrue(group.spendTreasury(1.0D));
        assertTrue(group.contributionsMatch(group.getTreasuryBalance()));
        assertEquals(2.0D, group.getTreasuryBalance(), 0.0001D);

        double settled = treasury.settleOnDisband(group);

        assertEquals(2.0D, settled, 0.0001D);
        Map<UUID, Double> paid = captured();
        assertEquals(3, paid.size());
        assertEquals(2.0D, paid.values().stream().mapToDouble(Double::doubleValue).sum(), 0.0001D);
        double leaderPaid = paid.get(leader);
        double other = paid.get(first);
        assertEquals(other, paid.get(second), 0.0001D);
        assertTrue(leaderPaid > other, "rounding dust must land on the leader");
        assertEquals(0.66D, other, 0.001D);
        assertEquals(0.68D, leaderPaid, 0.001D);
        assertLedgerCleared(group);
    }

    @Test
    void plotDeletionRefundsContributorsTheSameWay() {
        config.set("group_plots.treasury.on_dissolve", "REFUND_CONTRIBUTORS");
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        PlotGroup group = funded(leader, member, 300.0D, 100.0D);
        Plot deleted = groupPlot(group);
        deleted.setTreasuryBalance(group.releaseBalanceToLinkedPlot());
        assertEquals(0.0D, group.getTreasuryBalance(), 0.0001D);
        assertTrue(group.contributionsMatch(deleted.getTreasuryBalance()));
        when(groups.getGroup(group.getId())).thenReturn(group);

        double settled = treasury.settleOnPlotDeletion(deleted, PlotDeletionService.DeletionReason.UNCLAIM);

        assertEquals(400.0D, settled, 0.0001D);
        assertEquals(0.0D, deleted.getTreasuryBalance(), 0.0001D);
        assertPaid(Map.of(leader, 300.0D, member, 100.0D));
        assertEquals(0.0D, group.contributionTotal(), 0.0001D);
    }

    @Test
    void legacyRefundLeaderPaysTheWholeBalanceToTheLeader() {
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        PlotGroup group = funded(leader, member, 300.0D, 100.0D);

        treasury.settleOnDisband(group);

        verify(life).addSettlement(org.mockito.ArgumentMatchers.eq(leader),
                org.mockito.ArgumentMatchers.eq(400.0D), any());
        verify(life, never()).addSettlement(org.mockito.ArgumentMatchers.eq(member), anyDouble(), any());
        assertLedgerCleared(group);
    }

    @Test
    void plotDeletionLegacyPolicyStillPaysOnlyTheLeader() {
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        PlotGroup group = funded(leader, member, 300.0D, 100.0D);
        Plot deleted = groupPlot(group);
        deleted.setTreasuryBalance(400.0D);
        when(groups.getGroup(group.getId())).thenReturn(group);

        treasury.settleOnPlotDeletion(deleted, PlotDeletionService.DeletionReason.UNCLAIM);

        verify(life).addSettlement(org.mockito.ArgumentMatchers.eq(leader),
                org.mockito.ArgumentMatchers.eq(400.0D), any());
        verify(life, never()).addSettlement(org.mockito.ArgumentMatchers.eq(member), anyDouble(), any());
    }

    @Test
    void destroyPolicyPaysNobodyAndClearsTheLedger() {
        config.set("group_plots.treasury.on_dissolve", "DESTROY");
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        PlotGroup group = funded(leader, member, 300.0D, 100.0D);

        treasury.settleOnDisband(group);

        verify(life, never()).addSettlement(any(), anyDouble(), any());
        assertLedgerCleared(group);
    }

    @Test
    void ledgerStaysAlignedAcrossDepositSpendRefundAndClear() {
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        PlotGroup group = new PlotGroup(UUID.randomUUID(), "Aligned", leader, 1L);

        group.deposit(member, 100.0D);
        assertTrue(group.contributionsMatch(group.getTreasuryBalance()));
        group.deposit(leader, 300.0D);
        assertTrue(group.contributionsMatch(group.getTreasuryBalance()));

        assertFalse(group.spendTreasury(1_000.0D));
        assertTrue(group.contributionsMatch(group.getTreasuryBalance()));
        assertEquals(100.0D, group.getContribution(member), 0.001D);

        Map<UUID, Double> snapshot = group.copyContributions();
        assertTrue(group.spendTreasury(200.0D));
        assertTrue(group.contributionsMatch(group.getTreasuryBalance()));
        group.addTreasuryFunds(200.0D);
        group.replaceContributions(snapshot);
        group.reconcileTo(group.getTreasuryBalance());
        assertEquals(400.0D, group.getTreasuryBalance(), 0.0001D);
        assertEquals(100.0D, group.getContribution(member), 0.001D);
        assertEquals(300.0D, group.getContribution(leader), 0.001D);
        assertTrue(group.contributionsMatch(group.getTreasuryBalance()));

        double moved = group.releaseBalanceToLinkedPlot();
        assertEquals(400.0D, moved, 0.0001D);
        group.recordPoolSpend(200.0D, 200.0D);
        assertTrue(group.contributionsMatch(200.0D));
        assertEquals(50.0D, group.getContribution(member), 0.001D);
        assertEquals(150.0D, group.getContribution(leader), 0.001D);
        group.recordPoolRefund(400.0D);
        assertTrue(group.contributionsMatch(400.0D));
        assertEquals(100.0D, group.getContribution(member), 0.001D);
        assertEquals(300.0D, group.getContribution(leader), 0.001D);

        group.recordPoolCredit(600.0D);
        assertTrue(group.contributionsMatch(600.0D));
        assertEquals(100.0D, group.getContribution(member), 0.001D);
        assertEquals(500.0D, group.getContribution(leader), 0.001D);

        group.clearTreasuryLedger();
        assertTrue(group.contributionsMatch(group.getTreasuryBalance()));
        assertEquals(0.0D, group.contributionTotal(), 0.0001D);
    }

    @Test
    void unattributedLegacyBalanceSettlesToTheLeaderWithoutLoss() {
        config.set("group_plots.treasury.on_dissolve", "REFUND_CONTRIBUTORS");
        UUID leader = UUID.randomUUID();
        PlotGroup group = new PlotGroup(UUID.randomUUID(), "Old", leader, 1L);
        group.setTreasuryBalance(250.0D);
        assertEquals(0.0D, group.contributionTotal(), 0.0001D);

        double settled = treasury.settleOnDisband(group);

        assertEquals(250.0D, settled, 0.0001D);
        assertPaid(Map.of(leader, 250.0D));
        assertLedgerCleared(group);
    }

    @Test
    void ledgerSurvivesSaveLoadAndReloadPreservingChanges(@TempDir Path temp) throws Exception {
        Fixture fixture = new Fixture(temp.resolve("reload"));
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        PlotGroup created = fixture.manager.createGroup(leader, "Kept");
        assertNotNull(created);
        created.deposit(leader, 300.0D);
        created.deposit(member, 100.0D);
        assertTrue(created.spendTreasury(200.0D));
        fixture.manager.setDirty(true);

        fixture.manager.reloadPreservingChanges();

        PlotGroup reloaded = fixture.manager.getGroup(created.getId());
        assertNotNull(reloaded);
        assertEquals(200.0D, reloaded.getTreasuryBalance(), 0.0001D);
        assertEquals(150.0D, reloaded.getContribution(leader), 0.001D);
        assertEquals(50.0D, reloaded.getContribution(member), 0.001D);
        assertTrue(reloaded.contributionsMatch(reloaded.getTreasuryBalance()));
        String yaml = Files.readString(temp.resolve("reload").resolve("groups.yml"));
        assertTrue(yaml.contains(member.toString()));
        assertTrue(yaml.contains("contributions"));

        fixture.manager.reloadPreservingChanges();
        PlotGroup again = fixture.manager.getGroup(created.getId());
        assertEquals(150.0D, again.getContribution(leader), 0.001D);
        assertEquals(50.0D, again.getContribution(member), 0.001D);
    }

    @Test
    void legacyFileWithBalanceAndNoLedgerAttributesTheLeaderOnce(@TempDir Path temp) throws Exception {
        Fixture fixture = new Fixture(temp.resolve("legacy"));
        UUID leader = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        Path file = temp.resolve("legacy").resolve("groups.yml");
        Files.writeString(file, """
                groups:
                  %s:
                    name: Legacy
                    leader: %s
                    created-at: 1
                    treasury-balance: 250.0
                    members:
                      %s: 1
                """.formatted(groupId, leader, leader));

        fixture.manager.load();
        PlotGroup loaded = fixture.manager.getGroup(groupId);
        assertNotNull(loaded);
        assertEquals(250.0D, loaded.getTreasuryBalance(), 0.0001D);
        assertEquals(250.0D, loaded.getContribution(leader), 0.001D);
        assertTrue(loaded.contributionsMatch(loaded.getTreasuryBalance()));

        fixture.manager.load();
        PlotGroup second = fixture.manager.getGroup(groupId);
        assertEquals(250.0D, second.getContribution(leader), 0.001D);

        config.set("group_plots.treasury.on_dissolve", "REFUND_CONTRIBUTORS");
        when(plugin.groups()).thenReturn(fixture.manager);
        GroupTreasury real = new GroupTreasury(plugin);
        double settled = real.settleOnDisband(second);

        assertEquals(250.0D, settled, 0.0001D);
        assertPaid(Map.of(leader, 250.0D));
        assertEquals(0.0D, second.getTreasuryBalance(), 0.0001D);
        assertEquals(0.0D, second.contributionTotal(), 0.0001D);
    }

    private PlotGroup funded(UUID leader, UUID member, double leaderAmount, double memberAmount) {
        PlotGroup group = new PlotGroup(UUID.randomUUID(), "Vaulted", leader, 1L);
        group.deposit(member, memberAmount);
        group.deposit(leader, leaderAmount);
        assertTrue(group.contributionsMatch(group.getTreasuryBalance()));
        return group;
    }

    private void assertPaid(Map<UUID, Double> expected) {
        Map<UUID, Double> paid = captured();
        assertEquals(expected.size(), paid.size());
        double total = 0.0D;
        for (Map.Entry<UUID, Double> entry : expected.entrySet()) {
            assertEquals(entry.getValue(), paid.get(entry.getKey()), 0.001D);
            total += entry.getValue();
        }
        assertEquals(total, paid.values().stream().mapToDouble(Double::doubleValue).sum(), 0.0001D);
    }

    private Map<UUID, Double> captured() {
        ArgumentCaptor<UUID> ids = ArgumentCaptor.forClass(UUID.class);
        ArgumentCaptor<Double> amounts = ArgumentCaptor.forClass(Double.class);
        verify(life, atLeastOnce()).addSettlement(ids.capture(), amounts.capture(), any());
        Map<UUID, Double> paid = new java.util.LinkedHashMap<>();
        List<UUID> idList = ids.getAllValues();
        List<Double> amountList = amounts.getAllValues();
        for (int i = 0; i < idList.size(); i++) {
            paid.merge(idList.get(i), amountList.get(i), Double::sum);
        }
        return paid;
    }

    private void assertLedgerCleared(PlotGroup group) {
        assertEquals(0.0D, group.getTreasuryBalance(), 0.0001D);
        assertEquals(0.0D, group.contributionTotal(), 0.0001D);
        assertTrue(group.contributionsMatch(0.0D));
    }

    private Plot groupPlot(PlotGroup group) {
        Plot plot = new Plot(UUID.randomUUID(), group.getLeader(), "Leader", "world", 0, 0, 10, 10);
        plot.setGroupPlot(true);
        plot.setGroupId(group.getId());
        return plot;
    }

    private static final class Fixture {
        final GroupManager manager;

        Fixture(Path dir) {
            AegisGuard plugin = mock(AegisGuard.class);
            when(plugin.getDataFolder()).thenReturn(dir.toFile());
            when(plugin.getConfig()).thenReturn(new YamlConfiguration());
            org.mockito.Mockito.doAnswer(invocation -> {
                invocation.<Runnable>getArgument(0).run();
                return null;
            }).when(plugin).runGlobalAsync(any(Runnable.class));
            IDataStore store = mock(IDataStore.class);
            when(store.getAllPlots()).thenReturn(List.of());
            when(store.isPlotIndexComplete()).thenReturn(true);
            when(plugin.store()).thenReturn(store);
            manager = new GroupManager(plugin);
            manager.load();
        }
    }
}
