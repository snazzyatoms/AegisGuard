package com.aegisguard.visualization;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.testkit.TestPlayers;
import com.aegisguard.testkit.TestPlugin;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * #234 — the particle-fallback border visualiser must stay inside
 * visualization.max_distance of the holder and under
 * visualization.max_particles_per_tick, even for max-size plots.
 */
class Issue234VisualizerCapTest {

    private AegisGuard plugin;
    private MockedStatic<Bukkit> bukkit;
    private World world;
    private Player player;

    @BeforeEach
    void setUp() {
        plugin = TestPlugin.create(Path.of("target", "issue234"));
        bukkit = mockStatic(Bukkit.class);
        PluginManager pm = mock(PluginManager.class);
        bukkit.when(Bukkit::getPluginManager).thenReturn(pm);

        world = mock(World.class);
        when(world.getName()).thenReturn("world");
        player = TestPlayers.player("holder");
        when(player.getWorld()).thenReturn(world);
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    private Plot hugePlot() {
        Plot plot = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner",
                "world", -200, -200, 200, 200);
        TestPlugin.store(plugin).addPlot(plot);
        return plot;
    }

    private PlotVisualizerTask taskAt(double px, double pz) {
        when(player.getLocation()).thenReturn(new Location(world, px, 64, pz));
        return new PlotVisualizerTask(plugin, player);
    }

    @Test
    void aPlayerInTheMiddleOfAHugePlotSeesNoParticles() {
        hugePlot();
        taskAt(0, 0).run();
        // Every edge is ~200 blocks out — the old code drew ~800 packets anyway.
        verify(player, never()).spawnParticle(any(Particle.class), any(Location.class),
                anyInt(), anyDouble(), anyDouble(), anyDouble(), anyDouble());
    }

    @Test
    void nearACornerOnlyTheNearbyBorderIsDrawn() {
        hugePlot();
        taskAt(-195, -195).run();

        // Some border IS drawn (south + west edges are in range)...
        verify(player, atLeastOnce()).spawnParticle(any(Particle.class), any(Location.class),
                anyInt(), anyDouble(), anyDouble(), anyDouble(), anyDouble());
        // ...but nothing farther than max_distance (32) from the holder.
        verify(player, never()).spawnParticle(any(Particle.class),
                argThat(loc -> Math.abs(loc.getX() + 195) > 32 && Math.abs(loc.getZ() + 195) > 32),
                anyInt(), anyDouble(), anyDouble(), anyDouble(), anyDouble());
        // The far north/east edges specifically are skipped.
        verify(player, never()).spawnParticle(any(Particle.class),
                argThat(loc -> loc.getZ() > 150 || loc.getX() > 150),
                anyInt(), anyDouble(), anyDouble(), anyDouble(), anyDouble());
    }

    @Test
    void theWholePerimeterStillStaysUnderThePacketCap() {
        hugePlot();
        // With the distance limit effectively off, adaptive spacing must keep
        // the 401x401 perimeter under max_particles_per_tick (200).
        plugin.getConfig().set("visualization.max_distance", 500);
        taskAt(0, 0).run();

        verify(player, atLeastOnce()).spawnParticle(any(Particle.class), any(Location.class),
                anyInt(), anyDouble(), anyDouble(), anyDouble(), anyDouble());
        verify(player, atMost(200)).spawnParticle(any(Particle.class), any(Location.class),
                anyInt(), anyDouble(), anyDouble(), anyDouble(), anyDouble());
    }

    @Test
    void aSmallPlotKeepsTheFullPerimeter() {
        // 20x20 plot centred on the player: old behaviour was step-2 points
        // along all four edges ≈ 44 particles.
        Plot plot = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner",
                "world", -10, -10, 10, 10);
        TestPlugin.store(plugin).addPlot(plot);

        taskAt(0, 0).run();

        verify(player, atLeast(40)).spawnParticle(any(Particle.class), any(Location.class),
                anyInt(), anyDouble(), anyDouble(), anyDouble(), anyDouble());
    }
}
