package com.aegisguard.listeners;

import com.aegisguard.AegisGuard;
import com.aegisguard.api.events.PlotLevelUpEvent;
import com.aegisguard.claimblocks.ClaimBlockManager;
import com.aegisguard.claimblocks.LevelBonusLedger;
import com.aegisguard.data.Plot;
import com.aegisguard.gui.GUIManager;
import com.aegisguard.testkit.FakeEconomy;
import com.aegisguard.testkit.TestPlugin;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * #239 — the per_level ascension bonus is paid once per player per level, not
 * once per plot. Levels live on a disposable plot, so the ledger keys the
 * reward to the player.
 */
class Issue239LevelBonusTest {

    @TempDir
    Path dataFolder;

    private AegisGuard plugin;
    private ClaimBlockManager blocks;
    private LevelBonusLedger ledger;
    private LevelingListener listener;
    private Player player;
    private MockedStatic<Bukkit> bukkit;

    @BeforeEach
    void setUp() {
        // GUIManager's static filler touches Bukkit.getItemFactory during <clinit>.
        // The static mock has to be in place before that class is loaded.
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getItemFactory).thenReturn(mock(org.bukkit.inventory.ItemFactory.class));
        plugin = TestPlugin.create(dataFolder, new FakeEconomy());
        blocks = new ClaimBlockManager(plugin);
        when(plugin.getClaimBlockManager()).thenReturn(blocks);
        ledger = new LevelBonusLedger(plugin);
        when(plugin.levelBonusLedger()).thenReturn(ledger);
        listener = new LevelingListener(plugin);
        GUIManager gui = mock(GUIManager.class);
        when(gui.tr(any(Player.class), anyString(), anyString()))
                .thenAnswer(inv -> inv.getArgument(2));
        when(plugin.gui()).thenReturn(gui);

        player = TestPlugin.onlinePlayer(UUID.randomUUID(), "owner");
        // A different world keeps contains() false — no buff path in these tests.
        org.bukkit.World otherWorld = mock(org.bukkit.World.class);
        when(otherWorld.getName()).thenReturn("other");
        when(player.getLocation())
                .thenReturn(new org.bukkit.Location(otherWorld, 0, 0, 0));
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    private Plot plotAt(int level) {
        Plot plot = new Plot(UUID.randomUUID(), player.getUniqueId(), "Owner",
                "world", 0, 0, 10, 10);
        plot.setLevel(level);
        return plot;
    }

    private void levelUp(Plot plot, int newLevel) {
        listener.onLevelUp(new PlotLevelUpEvent(plot, player, newLevel));
    }

    @Test
    void sameLevelPaysOnceAcrossPlots() {
        levelUp(plotAt(2), 2);
        assertEquals(600L, blocks.getOrCreate(player.getUniqueId()).getGiftedBlocks());

        // A second plot reaching level 2 pays nothing.
        levelUp(plotAt(2), 2);
        assertEquals(600L, blocks.getOrCreate(player.getUniqueId()).getGiftedBlocks());

        // A genuinely higher level pays again.
        levelUp(plotAt(3), 3);
        assertEquals(1200L, blocks.getOrCreate(player.getUniqueId()).getGiftedBlocks());
    }

    @Test
    void toggleOffRestoresPerPlotPayouts() {
        plugin.getConfig().set("claim_blocks.earn.level_up.once_per_player_level", false);
        levelUp(plotAt(2), 2);
        levelUp(plotAt(2), 2);
        assertEquals(1200L, blocks.getOrCreate(player.getUniqueId()).getGiftedBlocks());
    }

    @Test
    void seededLedgerSkipsLevelsAlreadyReachedOnLivePlots() {
        // A player whose live plot is already level 3 must not re-earn level 2/3
        // when a fresh ledger first sees them (migration path).
        TestPlugin.store(plugin).addPlot(plotAt(3));
        LevelBonusLedger fresh = new LevelBonusLedger(plugin);
        when(plugin.levelBonusLedger()).thenReturn(fresh);

        levelUp(plotAt(3), 3);
        assertEquals(0L, blocks.getOrCreate(player.getUniqueId()).getGiftedBlocks());

        levelUp(plotAt(4), 4);
        assertEquals(600L, blocks.getOrCreate(player.getUniqueId()).getGiftedBlocks());
    }

    @Test
    void sellableOptInCreditsEarnedBlocks() {
        plugin.getConfig().set("claim_blocks.earn.level_up.sellable", true);
        levelUp(plotAt(2), 2);
        assertEquals(600L, blocks.getOrCreate(player.getUniqueId()).getEarnedBlocks());
        assertEquals(600L, blocks.getOrCreate(player.getUniqueId()).getSellableNonStarter());
    }

    @Test
    void ledgerSurvivesReload() {
        levelUp(plotAt(2), 2);
        ledger.save();

        LevelBonusLedger reloaded = new LevelBonusLedger(plugin);
        assertEquals(2, reloaded.maxRewardedLevel(player.getUniqueId()));
    }

    @Test
    void rewardEntriesCombineWithBasePayout() {
        // Base per_level (600) + a configured CLAIM_BLOCKS reward must pay
        // together under the same once-per-level check — recording the level
        // for the base payout first used to suppress the reward entry.
        plugin.getConfig().set("leveling.rewards.2",
                java.util.List.of("CLAIM_BLOCKS:150", "MEMBERS:2"));
        Plot plot = plotAt(2);
        int membersBefore = plot.getMaxMembers();

        levelUp(plot, 2);
        assertEquals(750L, blocks.getOrCreate(player.getUniqueId()).getGiftedBlocks());
        assertEquals(membersBefore + 2, plot.getMaxMembers());

        levelUp(plotAt(2), 2);
        assertEquals(750L, blocks.getOrCreate(player.getUniqueId()).getGiftedBlocks());
    }

    @Test
    void recordPaidPushesSharedRow() {
        com.aegisguard.network.NetworkPlayerDataService netData =
                mock(com.aegisguard.network.NetworkPlayerDataService.class);
        when(plugin.networkPlayerData()).thenReturn(netData);

        ledger.recordPaid(player.getUniqueId(), 2);
        org.mockito.Mockito.verify(netData).push(player.getUniqueId());
    }

    @Test
    void absorbMergesSharedMarkWithoutRegressing() {
        ledger.recordPaid(player.getUniqueId(), 5);
        ledger.absorb(player.getUniqueId(), 3);
        assertEquals(5, ledger.peekMaxRewarded(player.getUniqueId()));
        ledger.absorb(player.getUniqueId(), 7);
        assertEquals(7, ledger.peekMaxRewarded(player.getUniqueId()));
    }

    @Test
    void peekNeverSeeds() {
        TestPlugin.store(plugin).addPlot(plotAt(4));
        assertEquals(-1, ledger.peekMaxRewarded(player.getUniqueId()));
        // The first real check still seeds from live plots.
        assertEquals(4, ledger.maxRewardedLevel(player.getUniqueId()));
    }

    @Test
    void expansionHighWaterUsesAlreadyAppliedArea() {
        // Callers record an expansion AFTER the bounds changed — getArea() is
        // already post-expansion, so the high-water mark must not add the delta
        // again or a later smaller expansion underpays renown.
        plugin.getConfig().set("expansions.horizons.unlock_level", 2);
        when(plugin.getName()).thenReturn("AegisGuard");
        com.aegisguard.horizons.HorizonService horizons =
                new com.aegisguard.horizons.HorizonService(plugin);
        Plot plot = plotAt(3);
        TestPlugin.store(plugin).addPlot(plot);

        // Expansion applied: 11x11 (121) -> 20x20 (400).
        plot.setBounds(0, 0, 19, 19);
        horizons.recordExpansion(plot, 279L);
        long afterFirst = plot.getHorizonRenown();
        assertEquals(400L, plot.getHorizonExpansionHighWater());

        // A smaller follow-up: 400 -> 625. unpaid = 625 - 400 = 225.
        plot.setBounds(0, 0, 24, 24);
        horizons.recordExpansion(plot, 225L);
        assertEquals(afterFirst + 11L, plot.getHorizonRenown());
        assertEquals(625L, plot.getHorizonExpansionHighWater());
    }
}
