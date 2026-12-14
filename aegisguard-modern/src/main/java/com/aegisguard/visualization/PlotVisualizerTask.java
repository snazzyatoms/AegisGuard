package com.aegisguard.visualization;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.util.Safe;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.Player;
/**
 * This task runs for a single player, showing them the borders
 * of the plot they are currently standing in while they hold
 * an Aegis wand / scepter.
 *
 * <p>Implements {@link Runnable} directly so it can be scheduled through
 * the Folia-aware {@code AegisScheduler} instead of the legacy Bukkit
 * scheduler API.</p>
 */
public class PlotVisualizerTask implements Runnable {

    private final AegisGuard plugin;
    private final Player player;
    private Plot lastPlot = null;
    private Particle particle;
    private Particle.DustOptions dustOptions;
    private final BorderRenderer packetRenderer;
    private final boolean usePacketRenderer;

    // --- Cross-version support for REDSTONE (old) vs DUST (new) ---
    private static final Particle DUST_PARTICLE_TYPE;
    static {
        Particle p;
        try {
            // 1.20.5+ (new naming)
            p = Particle.valueOf("DUST");
        } catch (IllegalArgumentException e) {
            try {
                // 1.20.4 and older
                p = Particle.valueOf("REDSTONE");
            } catch (IllegalArgumentException ex) {
                // Very old / weird server: fallback
                p = Particle.FLAME;
            }
        }
        DUST_PARTICLE_TYPE = p;
    }

    public PlotVisualizerTask(AegisGuard plugin, Player player) {
        this.plugin = plugin;
        this.player = player;
        this.packetRenderer = createPacketRenderer();
        this.usePacketRenderer = plugin.getConfig().getBoolean("visualization.protocol_lib.enabled", true)
                && packetRenderer.isAvailable();
        updateParticle(null); // Initialize default
    }

    private BorderRenderer createPacketRenderer() {
        if (org.bukkit.Bukkit.getPluginManager().getPlugin("ProtocolLib") == null) {
            return new NoOpBorderRenderer();
        }
        try {
            return new ProtocolLibBorderRenderer(plugin);
        } catch (NoClassDefFoundError | Exception e) {
            Safe.note("PlotVisualizerTask.packetRenderer", e);
            return new NoOpBorderRenderer();
        }
    }

    /**
     * Called when the visualizer is stopped (wand unequipped or player quit)
     * so packet-rendered borders are removed and per-player state is freed.
     */
    public void cleanup() {
        if (usePacketRenderer) {
            packetRenderer.clear(player);
        }
    }

    @Override
    public void run() {
        // Player gone? Stop this task.
        if (!player.isOnline()) {
            cleanup();
            return;
        }

        Plot currentPlot = plugin.store().getPlotAt(player.getLocation());

        if (currentPlot != null) {
            boolean plotChanged = lastPlot == null || !currentPlot.equals(lastPlot);
            if (plotChanged) {
                lastPlot = currentPlot;
                if (usePacketRenderer) packetRenderer.clear(player);
            }

            if (usePacketRenderer) {
                packetRenderer.render(player, currentPlot);
            } else {
                // Refresh cosmetic each tick in case player changes border style
                updateParticle(currentPlot.getBorderParticle());
                drawPlotBorders(currentPlot);
            }
            VisualPresence.showBorderLabel(plugin, player, currentPlot);
        } else {
            lastPlot = null;
            if (usePacketRenderer) packetRenderer.clear(player);
        }
    }

    /**
     * Decide which particle to use:
     *  - plot border cosmetic (if set)
     *  - fallback to visualization.particle from config
     *  - fallback to FLAME if invalid
     */
    private void updateParticle(String cosmeticParticleName) {
        String particleName = cosmeticParticleName != null
                ? cosmeticParticleName
                : plugin.cfg().raw().getString("visualization.particle", "FLAME");

        try {
            this.particle = Particle.valueOf(particleName.toUpperCase());
        } catch (IllegalArgumentException e) {
            this.particle = Particle.FLAME;
        }

        // If using DUST/REDSTONE, prepare DustOptions
        if (this.particle == DUST_PARTICLE_TYPE) {
            // You can later make this color configurable per cosmetic
            this.dustOptions = new Particle.DustOptions(Color.AQUA, 1.0F);
        } else {
            this.dustOptions = null;
        }
    }

    private void drawPlotBorders(Plot plot) {
        if (plot == null) return;

        // Ensure we’re in the same world as the plot
        World playerWorld = player.getWorld();
        if (!playerWorld.getName().equals(plot.getWorld())) {
            return;
        }

        // Draw at roughly the player’s feet/eye level so it feels "present"
        Location playerLoc = player.getLocation();
        int y = playerLoc.getBlockY();

        // #234: only draw the stretch of border near the player — a point
        // hundreds of blocks away can never be seen but still costs a packet.
        int maxDistance = Math.max(1, plugin.getConfig().getInt("visualization.max_distance", 32));
        int maxParticles = Math.max(1, plugin.getConfig().getInt("visualization.max_particles_per_tick", 200));

        double px = playerLoc.getX();
        double pz = playerLoc.getZ();
        int x1 = Math.max(plot.getX1(), (int) Math.floor(px - maxDistance));
        int x2 = Math.min(plot.getX2(), (int) Math.ceil(px + maxDistance));
        int z1 = Math.max(plot.getZ1(), (int) Math.floor(pz - maxDistance));
        int z2 = Math.min(plot.getZ2(), (int) Math.ceil(pz + maxDistance));
        if (x1 > x2 && z1 > z2) return;

        // An edge only shows when its own coordinate is in range too, so a
        // far border is not drawn just because the plot is wide.
        boolean drawZ1 = Math.abs(plot.getZ1() - pz) <= maxDistance;
        boolean drawZ2 = Math.abs(plot.getZ2() - pz) <= maxDistance;
        boolean drawX1 = Math.abs(plot.getX1() - px) <= maxDistance;
        boolean drawX2 = Math.abs(plot.getX2() - px) <= maxDistance;

        // Widen the spacing for large plots so one tick stays under the cap:
        // each edge step emits up to two packets.
        int span = Math.max(0, x2 - x1) + Math.max(0, z2 - z1) + 2;
        int step = Math.max(2, (int) Math.ceil(span * 2.0 / maxParticles));

        int emitted = 0;
        for (int x = x1; x <= x2; x += step) {
            if (drawZ1 && emitted < maxParticles) {
                spawnParticle(new Location(playerWorld, x + 0.5, y, plot.getZ1() + 0.5));
                emitted++;
            }
            if (drawZ2 && emitted < maxParticles) {
                spawnParticle(new Location(playerWorld, x + 0.5, y, plot.getZ2() + 0.5));
                emitted++;
            }
            if (emitted >= maxParticles) return;
        }
        for (int z = z1; z <= z2; z += step) {
            if (drawX1 && emitted < maxParticles) {
                spawnParticle(new Location(playerWorld, plot.getX1() + 0.5, y, z + 0.5));
                emitted++;
            }
            if (drawX2 && emitted < maxParticles) {
                spawnParticle(new Location(playerWorld, plot.getX2() + 0.5, y, z + 0.5));
                emitted++;
            }
            if (emitted >= maxParticles) return;
        }
    }

    private void spawnParticle(Location loc) {
        if (dustOptions != null && particle == DUST_PARTICLE_TYPE) {
            // Cross-version dust style border
            player.spawnParticle(DUST_PARTICLE_TYPE, loc, 1, dustOptions);
        } else {
            player.spawnParticle(particle, loc, 1, 0, 0, 0, 0);
        }
    }
}
