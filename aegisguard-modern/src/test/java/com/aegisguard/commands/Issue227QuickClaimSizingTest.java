package com.aegisguard.commands;

import com.aegisguard.AegisGuard;
import com.aegisguard.claimblocks.ClaimBlockData;
import com.aegisguard.claimblocks.ClaimBlockManager;
import com.aegisguard.config.AGConfig;
import com.aegisguard.data.Plot;
import com.aegisguard.economy.ClaimPricingCalculator;
import com.aegisguard.selection.QuickClaimSizing;
import com.aegisguard.selection.SelectionService;
import com.aegisguard.testkit.FakeEconomy;
import com.aegisguard.testkit.TestPlugin;
import com.aegisguard.util.EffectUtil;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #227 — a no-argument quick-claim resolves to a radius the player can
 * actually claim (world cap, first-claim cap, balance), while an explicit
 * radius keeps the ordinary denials; and the claim-blocks path honours
 * {@code first_claim_limit.enabled}.
 */
class Issue227QuickClaimSizingTest {

    private Path temp;
    private AegisGuard plugin;
    private FakeEconomy economy;
    private ClaimBlockManager blocks;
    private ClaimBlockData data;
    private SelectionService selection;
    private Player player;
    private final AtomicInteger selectionRadius = new AtomicInteger(-1);
    private long availableBlocks = 500L;

    @BeforeEach
    void setUp() throws Exception {
        temp = Files.createTempDirectory("quickclaim-sizing");
        economy = new FakeEconomy();
        plugin = TestPlugin.create(temp, economy);
        when(plugin.effects()).thenReturn(mock(EffectUtil.class));

        data = mock(ClaimBlockData.class);
        blocks = mock(ClaimBlockManager.class);
        when(blocks.getOrCreate(any(UUID.class))).thenReturn(data);
        when(blocks.canAfford(any(UUID.class), anyLong()))
                .thenAnswer(inv -> availableBlocks >= (long) inv.getArgument(1));
        when(plugin.getClaimBlockManager()).thenReturn(blocks);
        when(plugin.claimBlocks()).thenReturn(blocks);

        selection = mock(SelectionService.class);
        when(selection.hasSelection(any(Player.class))).thenReturn(true);
        when(selection.getSelectionArea(any(Player.class)))
                .thenAnswer(inv -> {
                    int r = Math.max(0, selectionRadius.get());
                    long side = 2L * r + 1L;
                    return side * side;
                });
        doAnswer(inv -> {
            selectionRadius.set(inv.getArgument(1));
            return null;
        }).when(selection).setSelectionAround(any(Player.class), org.mockito.ArgumentMatchers.anyInt());
        when(plugin.selection()).thenReturn(selection);

        World world = mock(World.class);
        when(world.getName()).thenReturn("world");
        player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn("Newbie");
        when(player.getWorld()).thenReturn(world);
    }

    private void reconfig() {
        // AGConfig caches at construction; rebuild it after a config mutation.
        AGConfig fresh = new AGConfig(plugin);
        when(plugin.cfg()).thenReturn(fresh);
    }

    @Test
    void firstClaimCapFloorsAtTheClaimMinimum() {
        // Cap alone would give radius 4 (81 blocks), but min_radius 5 is the
        // hard floor — a below-minimum attempt can never produce a claim.
        QuickClaimSizing.Result sized = new QuickClaimSizing(plugin).effectiveRadius(player, 5);
        assertEquals(5, sized.radius());
        assertNull(sized.reasonKey());
    }

    @Test
    void firstClaimCapStillExplainsAReducedDefault() {
        // Default 10 → cap 4 → floored to 5, still below the default: the
        // first-claim reason stays attached to the announced reduction.
        QuickClaimSizing.Result sized = new QuickClaimSizing(plugin).effectiveRadius(player, 10);
        assertEquals(5, sized.radius());
        assertEquals(121L, sized.area());
        assertEquals("quickclaim_reason_first_claim", sized.reasonKey());
    }

    @Test
    void claimedStarterKeepsTheConfiguredDefault() {
        when(data.hasClaimedStarter()).thenReturn(true);
        QuickClaimSizing.Result sized = new QuickClaimSizing(plugin).effectiveRadius(player, 5);
        assertEquals(5, sized.radius());
        assertNull(sized.reasonKey());
    }

    @Test
    void disabledFirstClaimCapKeepsTheConfiguredDefault() {
        plugin.getConfig().set("claim_blocks.first_claim_limit.enabled", false);
        reconfig();
        QuickClaimSizing.Result sized = new QuickClaimSizing(plugin).effectiveRadius(player, 5);
        assertEquals(5, sized.radius());
        assertNull(sized.reasonKey());
    }

    @Test
    void lowBlockBalanceReducesTheDefault() {
        // First-claim cap is off for this player so the balance drives it:
        // 13×13=169 fits at radius 6, 15×15=225 does not at radius 7.
        when(data.hasClaimedStarter()).thenReturn(true);
        availableBlocks = 200L;
        QuickClaimSizing.Result sized = new QuickClaimSizing(plugin).effectiveRadius(player, 10);
        assertEquals(6, sized.radius());
        assertEquals(169L, sized.area());
        assertEquals("quickclaim_reason_balance", sized.reasonKey());
    }

    @Test
    void balanceBelowTheMinimumStillAttemptsTheMinimum() {
        // 30 blocks cannot cover even the 121-block minimum — the floored
        // attempt fails with the honest "not enough blocks" denial.
        availableBlocks = 30L;
        QuickClaimSizing.Result sized = new QuickClaimSizing(plugin).effectiveRadius(player, 5);
        assertEquals(5, sized.radius());
        assertNull(sized.reasonKey());
    }

    @Test
    void lowVaultBalanceReducesTheDefault() {
        when(plugin.getClaimBlockManager()).thenReturn(null);
        when(plugin.eco().isVaultEnabled()).thenReturn(true);
        ClaimPricingCalculator pricing = mock(ClaimPricingCalculator.class);
        when(pricing.isEnabled()).thenReturn(true);
        when(pricing.calculateClaimCost(anyLong()))
                .thenAnswer(inv -> (double) (long) inv.getArgument(0));
        when(plugin.getPricingCalculator()).thenReturn(pricing);
        economy.setBalance(player, 200.0D);

        QuickClaimSizing.Result sized = new QuickClaimSizing(plugin).effectiveRadius(player, 10);
        assertEquals(6, sized.radius());
        assertEquals("quickclaim_reason_balance", sized.reasonKey());
    }

    @Test
    void worldMaxRadiusCapsTheDefault() {
        plugin.getConfig().set("claims.per_world.world.max_radius", 3);
        reconfig();
        QuickClaimSizing.Result sized = new QuickClaimSizing(plugin).effectiveRadius(player, 5);
        // worldMax 3 < min 5: the attempt floors at 5 and the world-limit
        // denial answers honestly (a sub-minimum claim can never exist).
        assertEquals(5, sized.radius());
        assertNull(sized.reasonKey());
    }

    @Test
    void noArgumentQuickClaimClaimsTheReducedRadius() {
        Plot claimed = new Plot(UUID.randomUUID(), player.getUniqueId(), "Newbie",
                "world", 0, 0, 8, 8);
        when(selection.confirmClaimPlot(any(Player.class))).thenReturn(claimed);

        new ClaimsCommands(plugin).handleQuickClaim(player, new String[]{"quickclaim"});

        // First-claim cap wants 4; the minimum-radius floor lands at 5.
        verify(selection).setSelectionAround(player, 5);
        verify(selection).confirmClaimPlot(player);
    }

    @Test
    void explicitRadiusKeepsTheNormalDenial() {
        // 13×13 = 169 > max(100, the 121-block minimum) → ordinary denial.
        new ClaimsCommands(plugin).handleQuickClaim(player, new String[]{"quickclaim", "6"});

        verify(selection).setSelectionAround(player, 6);
        verify(selection, never()).confirmClaimPlot(any(Player.class));
    }

    @Test
    void claimHonoursTheFirstClaimToggle() {
        // 13×13 = 169 > max(100, the 121-block minimum) → still denied.
        selectionRadius.set(6);
        Plot claimed = new Plot(UUID.randomUUID(), player.getUniqueId(), "Newbie",
                "world", 0, 0, 10, 10);
        when(selection.confirmClaimPlot(any(Player.class))).thenReturn(claimed);

        ClaimsCommands commands = new ClaimsCommands(plugin);
        commands.handleClaim(player);
        verify(selection, never()).confirmClaimPlot(any(Player.class));

        plugin.getConfig().set("claim_blocks.first_claim_limit.enabled", false);
        reconfig();
        commands.handleClaim(player);
        verify(selection).confirmClaimPlot(player);
    }

    @Test
    void firstClaimAtTheMinimumLegalSizePassesTheCap() {
        // 11×11 = 121 exceeds the 100-block cap but is the smallest claim
        // min_radius 5 allows — the cap floors at the minimum legal size.
        selectionRadius.set(5);
        Plot claimed = new Plot(UUID.randomUUID(), player.getUniqueId(), "Newbie",
                "world", 0, 0, 10, 10);
        when(selection.confirmClaimPlot(any(Player.class))).thenReturn(claimed);

        new ClaimsCommands(plugin).handleClaim(player);
        verify(selection).confirmClaimPlot(player);
    }
}
