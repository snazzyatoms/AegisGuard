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
    void defaultRadiusShrinksToTheFirstClaimCap() {
        QuickClaimSizing.Result sized = new QuickClaimSizing(plugin).effectiveRadius(player, 5);
        // floor((floor(sqrt(100)) - 1) / 2) = 4 → a 9×9 = 81-block claim.
        assertEquals(4, sized.radius());
        assertEquals(81L, sized.area());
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
        availableBlocks = 30L; // 5×5=25 fits at radius 2, 7×7=49 does not at radius 3.
        QuickClaimSizing.Result sized = new QuickClaimSizing(plugin).effectiveRadius(player, 5);
        assertEquals(2, sized.radius());
        assertEquals(25L, sized.area());
        assertEquals("quickclaim_reason_balance", sized.reasonKey());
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
        economy.setBalance(player, 30.0D);

        QuickClaimSizing.Result sized = new QuickClaimSizing(plugin).effectiveRadius(player, 5);
        assertEquals(2, sized.radius());
        assertEquals("quickclaim_reason_balance", sized.reasonKey());
    }

    @Test
    void worldMaxRadiusCapsTheDefault() {
        plugin.getConfig().set("claims.per_world.world.max_radius", 3);
        reconfig();
        QuickClaimSizing.Result sized = new QuickClaimSizing(plugin).effectiveRadius(player, 5);
        assertEquals(3, sized.radius());
        assertEquals("quickclaim_reason_world", sized.reasonKey());
    }

    @Test
    void noArgumentQuickClaimClaimsTheReducedRadius() {
        Plot claimed = new Plot(UUID.randomUUID(), player.getUniqueId(), "Newbie",
                "world", 0, 0, 8, 8);
        when(selection.confirmClaimPlot(any(Player.class))).thenReturn(claimed);

        new ClaimsCommands(plugin).handleQuickClaim(player, new String[]{"quickclaim"});

        verify(selection).setSelectionAround(player, 4);
        verify(selection).confirmClaimPlot(player);
    }

    @Test
    void explicitRadiusKeepsTheNormalDenial() {
        new ClaimsCommands(plugin).handleQuickClaim(player, new String[]{"quickclaim", "5"});

        verify(selection).setSelectionAround(player, 5);
        verify(selection, never()).confirmClaimPlot(any(Player.class));
    }

    @Test
    void claimHonoursTheFirstClaimToggle() {
        selectionRadius.set(5); // 11×11 = 121 > the 100-block starter cap.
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
}
