package com.aegisguard.arena;

import com.aegisguard.AegisGuard;
import com.aegisguard.util.Log;
import com.aegisguard.data.Plot;
import com.aegisguard.util.Safe;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.generator.ChunkGenerator;

import java.util.Locale;
import java.util.UUID;

/**
 * Owns the optional dedicated arena world ({@code arena.world.*}).
 *
 * <p>When enabled, the plugin creates/loads a dedicated world at startup —
 * VOID by default so staff can lay out arena floors without terrain. Arena
 * floors are server-zone plots, which inherit the full protection flag set, so
 * mobs and players cannot grief the floor mid-run; between runs we only need
 * to sweep stray entities/items, not restore blocks.</p>
 *
 * <p>World creation happens during onEnable (single startup region). Folia
 * cannot create worlds at runtime — there we only adopt a world the server
 * already loaded; otherwise the feature reports unavailable once.</p>
 */
public final class ArenaWorldService {

    private final AegisGuard plugin;
    private final Log log;
    /** Folia cannot create worlds — warn once, then stay quiet. */
    private volatile boolean foliaWarned;
    /** A failed createWorld is not retried (avoids a warning every call). */
    private volatile boolean createFailed;

    public ArenaWorldService(AegisGuard plugin) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "Arena");
    }

    public boolean isEnabled() {
        return plugin.getConfig().getBoolean("arena.world.enabled", false);
    }

    public String worldName() {
        String name = plugin.getConfig().getString("arena.world.name", "aegis_arena");
        return name == null || name.isBlank() ? "aegis_arena" : name;
    }

    public boolean isArenaWorld(World world) {
        return world != null && world.getName().equalsIgnoreCase(worldName());
    }

    /**
     * Create or load the configured arena world. Called once from onEnable.
     * Missing worlds are created; a world already on disk is just loaded.
     */
    public World ensureWorld() {
        if (!isEnabled() || createFailed) return null;
        String name = worldName();
        World existing = Bukkit.getWorld(name);
        if (existing != null) {
            tune(existing);
            return existing;
        }
        if (plugin.isFolia()) {
            if (!foliaWarned) {
                foliaWarned = true;
                log.warn("log_arena_folia_world_blocked", "Folia cannot create worlds at runtime — "
                        + "arena world '{NAME}' was not found. Pre-create it on the "
                        + "server or set arena.world.enabled: false.", "NAME", name);
            }
            return null;
        }
        String gen = plugin.getConfig().getString("arena.world.generator", "VOID")
                .toUpperCase(Locale.ROOT);
        try {
            WorldCreator creator = new WorldCreator(name);
            switch (gen) {
                case "FLAT" -> creator.type(WorldType.FLAT).generateStructures(false);
                case "NORMAL" -> { /* vanilla terrain */ }
                default -> creator.generator(new VoidGenerator());
            }
            creator.environment(World.Environment.NORMAL);
            World world = creator.createWorld();
            if (world != null) {
                tune(world);
                log.info("log_arena_world_ready", "Dedicated arena world ready: {NAME} ({GEN})",
                        "NAME", name, "GEN", String.valueOf(gen));
            }
            return world;
        } catch (Exception t) {
            createFailed = true;
            log.warn("log_arena_world_create_failed", "Could not create arena world '{NAME}': {ERROR}", t, "NAME", name);
            return null;
        }
    }

    private void tune(World world) {
        Safe.run(() -> world.setKeepSpawnInMemory(
                plugin.getConfig().getBoolean("arena.world.keep_spawn_loaded", false)),
                "ArenaWorldService.tune");
    }

    /**
     * True when the admin holds a complete Aegis-wand selection whose corners
     * are both in their current world — meaning {@code arena create} /
     * {@code arena staging set} should claim exactly that area instead of the
     * configured default.
     */
    public boolean hasWorldSelection(Player player) {
        if (player == null || plugin.selection() == null) return false;
        var sel = plugin.selection().get(player.getUniqueId());
        World world = player.getWorld();
        return sel != null && sel.isComplete() && sel.isSameWorld()
                && world != null && world.equals(sel.getL1().getWorld());
    }

    /**
     * Auto-provision a server-zone plot around the player when they run
     * {@code arena create}. A complete Aegis-wand selection in the player's
     * world claims exactly their corners — any size, in any world. Otherwise,
     * standing in the dedicated arena world claims a {@code auto_zone_radius}
     * square. Returns the zone plot, or null when provisioning doesn't apply
     * (already a plot underfoot, or the claim flow declined).
     */
    public Plot autoZone(Player player) {
        if (player == null) return null;
        Location loc = player.getLocation();
        if (loc == null || loc.getWorld() == null) return null;
        if (plugin.store().getPlotAt(loc) != null) return null;

        if (hasWorldSelection(player)) {
            var sel = plugin.selection().get(player.getUniqueId());
            String wname = loc.getWorld().getName();
            int minX = Math.min(sel.getL1().getBlockX(), sel.getL2().getBlockX());
            int maxX = Math.max(sel.getL1().getBlockX(), sel.getL2().getBlockX());
            int minZ = Math.min(sel.getL1().getBlockZ(), sel.getL2().getBlockZ());
            int maxZ = Math.max(sel.getL1().getBlockZ(), sel.getL2().getBlockZ());
            try {
                plugin.selection().confirmClaim(player, true);
                return findZonePlot(wname, minX, minZ, maxX, maxZ);
            } catch (Exception t) {
                log.warn("log_arena_selection_zone_failed", "Selection zone failed: {ERROR}", t);
                return null;
            }
        }

        if (!isEnabled() || !isArenaWorld(loc.getWorld())) return null;
        int radius = Math.max(4, plugin.getConfig().getInt("arena.world.auto_zone_radius", 24));
        try {
            plugin.selection().setSelectionAround(player, radius);
            plugin.selection().confirmClaim(player, true); // server claim — no charge, zone flags
            return plugin.store().getPlotAt(player.getLocation());
        } catch (Exception t) {
            log.warn("log_arena_auto_zone_failed", "Auto-zone failed: {ERROR}", t);
            return null;
        }
    }

    /** Find a plot by its exact X/Z bounds — recovers a just-claimed zone. */
    public Plot findZonePlot(String worldName, int minX, int minZ, int maxX, int maxZ) {
        if (worldName == null) return null;
        for (Plot p : plugin.store().getPlotsInWorld(worldName)) {
            if (p == null) continue;
            if (Math.min(p.getX1(), p.getX2()) == minX && Math.max(p.getX1(), p.getX2()) == maxX
                    && Math.min(p.getZ1(), p.getZ2()) == minZ && Math.max(p.getZ1(), p.getZ2()) == maxZ) {
                return p;
            }
        }
        return null;
    }

    /**
     * End-of-run sweep: remove stray non-arena entities inside the run's arena
     * plot — dropped items, XP orbs, projectiles, and anything not tagged to a
     * run (tagged mobs despawn via the normal path). Bounded by
     * {@code arena.world.cleanup_max_entities}; runs on the plot's region on
     * Folia via {@link ArenaScheduler#runAtLocation}.
     */
    public void cleanupFloor(ArenaRun run, ArenaDefinition def) {
        if (!isEnabled() || run == null || def == null) return;
        if (!plugin.getConfig().getBoolean("arena.world.cleanup_on_run_end", true)) return;

        // Instanced run: the combat space is the pasted cuboid, not a plot.
        Location io = run.getInstanceOrigin();
        ArenaFloor instancedFloor = run.getFloor();
        if (io != null && io.getWorld() != null
                && instancedFloor != null && instancedFloor.getCaptureSizeX() > 0) {
            World iw = io.getWorld();
            sweepRegion(run, iw, io.getBlockX(), io.getBlockZ(),
                    io.getBlockX() + instancedFloor.getCaptureSizeX() - 1,
                    io.getBlockZ() + instancedFloor.getCaptureSizeZ() - 1);
            return;
        }

        UUID floorPlotId = run.getFloor() != null && run.getFloor().getFloorPlotId() != null
                ? run.getFloor().getFloorPlotId() : def.getArenaPlotId();
        Plot floor = floorPlotId == null ? null : plugin.store().getPlotById(floorPlotId);
        if (floor == null) return;
        World world = Bukkit.getWorld(floor.getWorld());
        if (world == null || !isArenaWorld(world)) return;

        sweepRegion(run, world,
                Math.min(floor.getX1(), floor.getX2()), Math.min(floor.getZ1(), floor.getZ2()),
                Math.max(floor.getX1(), floor.getX2()), Math.max(floor.getZ1(), floor.getZ2()));
    }

    /**
     * Chunk-iterated entity sweep over a world-space XZ rectangle — items, XP
     * orbs, projectiles, and untagged strays (tagged mobs despawn via the run
     * path). Region-dispatched; never loads chunks on Folia.
     */
    private void sweepRegion(ArenaRun run, World world, int minX, int minZ, int maxX, int maxZ) {
        int max = Math.max(16, plugin.getConfig().getInt("arena.world.cleanup_max_entities", 500));
        Location anchor = new Location(world,
                (minX + maxX) / 2.0, world.getMinHeight() + 1, (minZ + maxZ) / 2.0);
        plugin.arena().scheduler().runAtLocation(anchor, () -> {
            int removed = 0;
            // Per-chunk iteration: on Folia a region thread may only touch its
            // own chunks, and isChunkLoaded keeps us from loading anything.
            for (int cx = minX >> 4; cx <= maxX >> 4 && removed < max; cx++) {
                for (int cz = minZ >> 4; cz <= maxZ >> 4 && removed < max; cz++) {
                    org.bukkit.Chunk chunk;
                    try {
                        if (!world.isChunkLoaded(cx, cz)) continue;
                        chunk = world.getChunkAt(cx, cz);
                    } catch (Exception t) {
                        continue; // not owned by this region — skip
                    }
                    for (Entity e : chunk.getEntities()) {
                        if (removed >= max) break;
                        if (e == null || e instanceof Player) continue;
                        Location el = e.getLocation();
                        if (el.getBlockX() < minX || el.getBlockX() > maxX
                                || el.getBlockZ() < minZ || el.getBlockZ() > maxZ) continue;
                        // Arena-tagged mobs are despawned by the run path; leave them.
                        if (e instanceof LivingEntity
                                && plugin.arena().keys().readRunId(e.getPersistentDataContainer()) != null) {
                            continue;
                        }
                        if (e instanceof Item || e instanceof ExperienceOrb || e instanceof Projectile
                                || e instanceof LivingEntity) {
                            e.remove();
                            removed++;
                        }
                    }
                }
            }
            if (removed > 0) {
                run.journal("floor_cleanup removed=" + removed);
            }
        });
    }

    /** Empty world generator — every chunk is pure air. */
    private static final class VoidGenerator extends ChunkGenerator {
        @Override
        public ChunkData generateChunkData(World world, java.util.Random random,
                                           int x, int z, BiomeGrid biome) {
            return createChunkData(world);
        }
    }
}
