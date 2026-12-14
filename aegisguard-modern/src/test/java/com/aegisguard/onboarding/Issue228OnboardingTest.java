package com.aegisguard.onboarding;

import com.aegisguard.AegisGuard;
import com.aegisguard.claimblocks.ClaimBlockData;
import com.aegisguard.claimblocks.ClaimBlockManager;
import com.aegisguard.data.Plot;
import com.aegisguard.economy.CurrencyType;
import com.aegisguard.gui.GUIManager;
import com.aegisguard.onboarding.WelcomeService;
import com.aegisguard.selection.SelectionService;
import com.aegisguard.testkit.FakeDataStore;
import com.aegisguard.testkit.FakeEconomy;
import com.aegisguard.testkit.TestPlugin;
import com.aegisguard.util.EffectUtil;
import net.md_5.bungee.api.chat.BaseComponent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #228 — the first-join welcome fires once, on the player's own scheduler
 * after the configured delay; the card line is computed through the real
 * claim validators (preview radius/cost), names the deny reason when the
 * preview is blocked, honours every toggle, and {@code /ag guide} can resend
 * the card because it carries no once-guard.
 */
class Issue228OnboardingTest {

    private Path temp;
    private MockedStatic<Bukkit> bukkit;
    private AegisGuard plugin;
    private FakeEconomy economy;
    private FakeDataStore store;
    private GUIManager guis;
    private SelectionService selection;
    private ClaimBlockManager blocks;
    private ClaimBlockData data;
    private Player player;
    private Player.Spigot spigot;
    private WelcomeService service;

    @BeforeEach
    void setUp() throws Exception {
        // GUIManager's static filler touches Bukkit.getItemFactory during
        // <clinit> — the static mock has to exist before that class loads.
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getItemFactory).thenReturn(mock(org.bukkit.inventory.ItemFactory.class));

        temp = Files.createTempDirectory("onboarding-228");
        economy = new FakeEconomy();
        plugin = TestPlugin.create(temp, economy);
        store = TestPlugin.store(plugin);
        when(plugin.effects()).thenReturn(mock(EffectUtil.class));

        guis = mock(GUIManager.class);
        when(plugin.gui()).thenReturn(guis);
        when(guis.tr(any(), anyString(), anyString())).thenAnswer(inv -> inv.getArgument(2));
        when(guis.trList(any(), anyString(), any())).thenAnswer(inv -> inv.getArgument(2));

        selection = mock(SelectionService.class);
        when(plugin.selection()).thenReturn(selection);

        data = mock(ClaimBlockData.class);
        blocks = mock(ClaimBlockManager.class);
        when(blocks.getOrCreate(any(UUID.class))).thenReturn(data);
        when(blocks.canAfford(any(UUID.class), anyLong())).thenReturn(true);
        when(plugin.getClaimBlockManager()).thenReturn(blocks);
        when(plugin.claimBlocks()).thenReturn(blocks);

        when(economy.eco().format(anyDouble(), any())).thenAnswer(inv -> "¤" + inv.getArgument(0));

        player = TestPlugin.onlinePlayer(UUID.randomUUID(), "Newbie");
        spigot = mock(Player.Spigot.class);
        when(player.spigot()).thenReturn(spigot);

        // The plugin-level delay wrapper is a mock by default — dispatch inline
        // like ImmediateScheduler so the welcome body runs inside the test.
        doAnswer(inv -> {
            inv.<Runnable>getArgument(1).run();
            return null;
        }).when(plugin).runEntityLater(any(Entity.class), any(Runnable.class), anyLong());

        service = new WelcomeService(plugin);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (bukkit != null) bukkit.close();
        if (temp != null) {
            try (var walk = Files.walk(temp)) {
                walk.sorted(java.util.Comparator.reverseOrder())
                        .forEach(p -> p.toFile().delete());
            }
        }
    }

    private List<String> sentText() {
        ArgumentCaptor<BaseComponent> captor = ArgumentCaptor.forClass(BaseComponent.class);
        verify(spigot, org.mockito.Mockito.atLeastOnce()).sendMessage(captor.capture());
        return captor.getAllValues().stream()
                .map(c -> c.toLegacyText())
                .collect(Collectors.toList());
    }

    @Test
    void firstJoinSchedulesWelcomeOnTheEntityScheduler() {
        when(player.hasPlayedBefore()).thenReturn(false);
        service.onFirstJoin(player);
        verify(plugin).runEntityLater(eq(player), any(Runnable.class), eq(40L));
        verify(player).sendTitle(anyString(), anyString(), eq(10), eq(60), eq(20));
    }

    @Test
    void welcomeFiresOnceAndPersistsTheFlag() {
        when(player.hasPlayedBefore()).thenReturn(false);
        service.onFirstJoin(player);
        service.onFirstJoin(player);
        service.sendWelcome(player);
        verify(player, times(1)).sendTitle(anyString(), anyString(), eq(10), eq(60), eq(20));
        verify(data).setOnboardingShown(true);
        verify(blocks).saveAsync();
    }

    @Test
    void persistedFlagSuppressesEvenTheFirstSend() {
        when(data.hasSeenOnboarding()).thenReturn(true);
        when(player.hasPlayedBefore()).thenReturn(false);
        service.onFirstJoin(player);
        verify(player, never()).sendTitle(anyString(), anyString(), eq(10), eq(60), eq(20));
    }

    @Test
    void veteransAreSkippedUnlessBackfillIsEnabled() {
        when(player.hasPlayedBefore()).thenReturn(true);
        service.onFirstJoin(player);
        verify(player, never()).sendTitle(anyString(), anyString(), eq(10), eq(60), eq(20));

        plugin.getConfig().set("starter_kit.first_join.welcome.backfill_existing", true);
        service.onFirstJoin(player);
        verify(player).sendTitle(anyString(), anyString(), eq(10), eq(60), eq(20));
    }

    @Test
    void backfillStillSkipsVeteransWhoOwnClaims() {
        when(player.hasPlayedBefore()).thenReturn(true);
        plugin.getConfig().set("starter_kit.first_join.welcome.backfill_existing", true);
        store.addPlot(new Plot(UUID.randomUUID(), player.getUniqueId(), "Newbie", "world", 0, 0, 5, 5));
        service.onFirstJoin(player);
        verify(player, never()).sendTitle(anyString(), anyString(), eq(10), eq(60), eq(20));
    }

    @Test
    void disabledToggleSuppressesTheWholeSequence() {
        plugin.getConfig().set("starter_kit.first_join.welcome.enabled", false);
        when(player.hasPlayedBefore()).thenReturn(false);
        service.onFirstJoin(player);
        verify(plugin, never()).runEntityLater(any(Entity.class), any(Runnable.class), anyLong());
        verify(player, never()).sendTitle(anyString(), anyString(), eq(10), eq(60), eq(20));
    }

    @Test
    void titleToggleAloneSuppressesOnlyTheTitle() {
        plugin.getConfig().set("starter_kit.first_join.welcome.title", false);
        when(player.hasPlayedBefore()).thenReturn(false);
        service.onFirstJoin(player);
        verify(player, never()).sendTitle(anyString(), anyString(), eq(10), eq(60), eq(20));
        // The card still lands.
        assertTrue(sentText().stream().anyMatch(l -> l.contains("[Quick Claim]")));
    }

    @Test
    void cardToggleAloneSuppressesOnlyTheCard() {
        plugin.getConfig().set("starter_kit.first_join.welcome.chat_card", false);
        when(player.hasPlayedBefore()).thenReturn(false);
        service.onFirstJoin(player);
        verify(player).sendTitle(anyString(), anyString(), eq(10), eq(60), eq(20));
        verify(spigot, never()).sendMessage(any(BaseComponent.class));
    }

    @Test
    void cardLineShowsThePreviewedRadiusAndCost() {
        when(player.hasPlayedBefore()).thenReturn(false);
        when(selection.previewQuickClaim(eq(player), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(new SelectionService.QuickClaimPreview(
                        true, null, 121L, 5, 150.0, CurrencyType.VAULT));
        service.onFirstJoin(player);
        assertTrue(sentText().stream().anyMatch(l -> l.contains("121") && l.contains("5")));
        assertTrue(sentText().stream().anyMatch(l -> l.contains("¤150.0")));
    }

    @Test
    void freePreviewUsesTheFreeLine() {
        when(player.hasPlayedBefore()).thenReturn(false);
        when(selection.previewQuickClaim(eq(player), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(new SelectionService.QuickClaimPreview(
                        true, null, 121L, 5, 0.0, CurrencyType.VAULT));
        service.onFirstJoin(player);
        assertTrue(sentText().stream().anyMatch(l -> l.contains("free")));
    }

    @Test
    void blockedPreviewNamesTheDenyReason() {
        when(player.hasPlayedBefore()).thenReturn(false);
        when(selection.previewQuickClaim(eq(player), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(new SelectionService.QuickClaimPreview(
                        false, "claims_disabled_in_world", 0L, 0, 0.0, CurrencyType.VAULT));
        service.onFirstJoin(player);
        assertTrue(sentText().stream()
                .anyMatch(l -> l.contains("won't work here") && l.contains("claims_disabled_in_world")));
    }

    @Test
    void cardClampsTheDefaultRadiusToTheQuickClaimCap() {
        plugin.getConfig().set("claims.quick_claim.default_radius", 30);
        plugin.getConfig().set("claims.quick_claim.max_radius", 25);
        // Starter cap off the table so the max_radius clamp is the only limit.
        when(data.hasClaimedStarter()).thenReturn(true);
        when(player.hasPlayedBefore()).thenReturn(false);
        when(selection.previewQuickClaim(eq(player), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(new SelectionService.QuickClaimPreview(
                        true, null, 0L, 0, 0.0, CurrencyType.VAULT));
        service.onFirstJoin(player);
        // Never previews past the cap the button itself will honour.
        verify(selection).previewQuickClaim(eq(player), eq(25));
    }

    @Test
    void previewReportsZeroCostWhenNeitherEconomyIsActive() {
        plugin.getConfig().set("claim_blocks.enabled", false);
        when(economy.eco().isVaultEnabled()).thenReturn(false);
        SelectionService real = new SelectionService(plugin);
        var preview = real.previewQuickClaim(player, 5);
        org.junit.jupiter.api.Assertions.assertEquals(0.0, preview.cost());
    }

    @Test
    void guideResendRepeatsTheCardWithoutTheOnceGuard() {
        when(selection.previewQuickClaim(eq(player), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(new SelectionService.QuickClaimPreview(
                        true, null, 121L, 5, 0.0, CurrencyType.VAULT));
        service.sendCard(player);
        service.sendCard(player);
        // Two full cards — resending is the whole point of /ag guide.
        List<String> lines = sentText();
        assertTrue(lines.stream().filter(l -> l.contains("[Quick Claim]")).count() == 2);
    }
}
