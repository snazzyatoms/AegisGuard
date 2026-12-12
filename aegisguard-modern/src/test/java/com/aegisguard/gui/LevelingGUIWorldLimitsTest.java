package com.aegisguard.gui;

import com.aegisguard.AegisGuard;
import com.aegisguard.config.AGConfig;
import com.aegisguard.data.Plot;
import com.aegisguard.testkit.FakeDataStore;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * #186 — {@code validateExpansion} must evaluate world radius limits against
 * the PLOT's world, not the player's: the Leveling GUI can be opened for a
 * plot in a different world.
 */
class LevelingGUIWorldLimitsTest {

    private AegisGuard plugin;
    private LevelingGUI gui;
    private MockedStatic<Bukkit> bukkit;

    private World plotWorld;
    private World playerWorld;
    private Player player;
    private Plot plot;

    @BeforeEach
    void setUp() {
        plotWorld = mock(World.class);
        when(plotWorld.getName()).thenReturn("plotworld");
        playerWorld = mock(World.class);
        when(playerWorld.getName()).thenReturn("otherworld");

        FileConfiguration raw = mock(FileConfiguration.class);
        when(raw.getInt(eq("expansions.buffer_zone"), anyInt())).thenReturn(0);
        AGConfig cfg = mock(AGConfig.class);
        when(cfg.raw()).thenReturn(raw);
        when(cfg.isLevelingExpansionEnabled()).thenReturn(true);
        when(cfg.getLevelingExpansionAmount()).thenReturn(5);
        // The plot's world only allows radius 20; the player's world allows 1000.
        when(cfg.getWorldMaxRadius(plotWorld)).thenReturn(20);
        when(cfg.getWorldMaxRadius(playerWorld)).thenReturn(1000);
        when(cfg.getWorldMinRadius(any())).thenReturn(1);

        plugin = mock(AegisGuard.class);
        when(plugin.cfg()).thenReturn(cfg);
        when(plugin.store()).thenReturn(new FakeDataStore());
        when(plugin.effects()).thenReturn(mock(com.aegisguard.util.EffectUtil.class));

        // GUIManager's static init touches Bukkit — hold the static mock first.
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getItemFactory).thenReturn(mock(org.bukkit.inventory.ItemFactory.class));
        bukkit.when(() -> Bukkit.getWorld("plotworld")).thenReturn(plotWorld);
        GUIManager guiManager = mock(GUIManager.class);
        when(guiManager.tr(any(Player.class), anyString(), anyString())).thenReturn("x");
        when(guiManager.tr(any(Player.class), anyString(), anyString(), any())).thenReturn("x");
        when(plugin.gui()).thenReturn(guiManager);

        gui = new LevelingGUI(plugin);

        player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getWorld()).thenReturn(playerWorld);
        when(player.hasPermission(anyString())).thenReturn(false);

        plot = new Plot(UUID.randomUUID(), player.getUniqueId(), "Owner", "plotworld", 0, 0, 40, 40);
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    @Test
    void plotWorldLimitsApplyNotPlayerWorld() {
        // Growing 0..40 by 5 → -5..45, radius 25: within the PLAYER world's
        // 1000 limit but beyond the PLOT world's 20 — must refuse.
        assertEquals(LevelingGUI.Bounds.INVALID, gui.validateExpansion(player, plot),
                "expansion must honor the plot world's radius limit");
    }

    @Test
    void withinPlotWorldLimitStillValid() {
        // Small plot: -5..15 → radius 10 < 20 in either world.
        Plot small = new Plot(UUID.randomUUID(), player.getUniqueId(), "Owner", "plotworld", 0, 0, 10, 10);
        assertNotEquals(LevelingGUI.Bounds.INVALID, gui.validateExpansion(player, small));
    }
}
