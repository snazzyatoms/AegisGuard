package com.aegisguard.world;

import com.aegisguard.AegisGuard;
import com.aegisguard.config.AGConfig;
import com.aegisguard.data.Plot;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class WorldRulesManager {

    private final AegisGuard plugin;
    private volatile Map<String, WorldRuleSet> rules = Map.of();
    private volatile WorldRuleSet defaultRuleSet;

    public WorldRulesManager(AegisGuard plugin) {
        this.plugin = plugin;
        load();
    }

    public void reload() {
        load();
    }

    public void load() {
        Map<String, WorldRuleSet> loadedRules = new HashMap<>();
        AGConfig cfg = plugin.cfg();

        // 1. Global Defaults
        this.defaultRuleSet = new WorldRuleSet(
            true, // allowClaims
            cfg.pvpProtectionDefault(),
            cfg.noMobsInClaims(),
            cfg.containerProtectionDefault(),
            cfg.petProtectionDefault(),
            cfg.farmProtectionDefault(),
            true,  // animals (NEW)
            true,  // redstone (NEW)
            true,  // vehicles (NEW)
            cfg.flyDefault(),
            cfg.entryDefault()
        );

        // 2. Per-world Overrides
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("claims.per_world");
        if (section == null) {
            rules = Map.of();
            plugin.console().info("log_world_rules_defaults", "No per-world configuration found. Using defaults.");
            return;
        }

        for (String worldName : section.getKeys(false)) {
            ConfigurationSection worldSec = section.getConfigurationSection(worldName);
            if (worldSec == null) continue;

            ConfigurationSection prot = worldSec.getConfigurationSection("protections");
            if (prot == null) prot = worldSec;

            WorldRuleSet set = new WorldRuleSet(
                worldSec.getBoolean("allow_claims", defaultRuleSet.allowClaims),
                prot.getBoolean("pvp", defaultRuleSet.pvp),
                prot.getBoolean("mobs", defaultRuleSet.mobs),
                prot.getBoolean("containers", defaultRuleSet.containers),
                prot.getBoolean("pets", defaultRuleSet.pets),
                prot.getBoolean("farms", defaultRuleSet.farms),
                prot.getBoolean("animals", defaultRuleSet.animals),
                prot.getBoolean("redstone", defaultRuleSet.redstone),
                prot.getBoolean("vehicles", defaultRuleSet.vehicles),
                prot.getBoolean("fly", defaultRuleSet.fly),
                prot.getBoolean("entry", defaultRuleSet.entry)
            );

            loadedRules.put(worldName, set);
        }

        rules = Map.copyOf(loadedRules);
        plugin.console().info("log_world_rules_loaded", "Loaded rules for {COUNT} worlds.", "COUNT", String.valueOf(rules.size()));
    }

    /**
     * Applies world-default flags to a newly created plot.
     */
    public void applyDefaults(Plot plot) {
        if (plot == null) return;

        // Initial seeding is not a "change" — don't fire PlotFlagChangeEvent.
        boolean wasSuppressed = plot.isApiEventsSuppressed();
        plot.setApiEventsSuppressed(true);
        try {
            applyDefaultsUnsafe(plot);
        } finally {
            plot.setApiEventsSuppressed(wasSuppressed);
        }
    }

    private void applyDefaultsUnsafe(Plot plot) {
        World world = Bukkit.getWorld(plot.getWorld());
        WorldRuleSet set = getRules(world);

        plot.setFlag("pvp", set.pvp);
        plot.setFlag("mobs", set.mobs);
        plot.setFlag("containers", set.containers);
        plot.setFlag("pets", set.pets);
        plot.setFlag("farm", set.farms);

        // NEW FLAGS ✅
        plot.setFlag("animals", set.animals);
        plot.setFlag("redstone", set.redstone);
        plot.setFlag("vehicles", set.vehicles);

        plot.setFlag("entry", set.entry);
        plot.setFlag("safe_zone", plugin.getConfig().getBoolean("protections.safe_zone", true));
        plot.setFlag("shop-interact", plugin.getConfig().getBoolean("protections.shop-interact", false));

        // Hard safety defaults
        plot.setFlag("tnt-damage", plugin.getConfig().getBoolean("protections.tnt-damage", true));
        plot.setFlag("fire-spread", plugin.getConfig().getBoolean("protections.fire-spread", true));
        plot.setFlag("piston-use", plugin.getConfig().getBoolean("protections.piston-use", true));
        plot.setFlag("interact", true);
        plot.setFlag("build", true);

        // 1.3.0 hero pack wards (GREEN=protected). Safe defaults for new plots.
        plot.setFlag("doors", plugin.getConfig().getBoolean("protections.doors", true));
        plot.setFlag("hopper-pipe", plugin.getConfig().getBoolean("protections.hopper_pipe", true));
        plot.setFlag("liquid-flow", plugin.getConfig().getBoolean("protections.liquid_flow", true));
        plot.setFlag("teleport-ward", plugin.getConfig().getBoolean("protections.teleport_ward", true));
        plot.setFlag("storm-ward", plugin.getConfig().getBoolean("protections.storm_ward", true));
        plot.setFlag("decor", plugin.getConfig().getBoolean("protections.decor", true));
        plot.setFlag("mob-griefing", plugin.getConfig().getBoolean("protections.mob_griefing", true));
        plot.setFlag("interactables", plugin.getConfig().getBoolean("protections.interactables", true));
        plot.setFlag("hearth", plugin.getConfig().getBoolean("protections.hearth", false));
    }

    private WorldRuleSet getRules(World world) {
        if (world == null) return defaultRuleSet;
        return rules.getOrDefault(world.getName(), defaultRuleSet);
    }

    // --- Public API ---

    public boolean allowClaims(World world) { return getRules(world).allowClaims; }
    public boolean isPvPAllowed(World world) { return getRules(world).pvp; }
    public boolean allowMobs(World world) { return getRules(world).mobs; }
    public boolean allowContainers(World world) { return getRules(world).containers; }
    public boolean allowPets(World world) { return getRules(world).pets; }
    public boolean allowFarms(World world) { return getRules(world).farms; }
    public boolean allowAnimals(World world) { return getRules(world).animals; }
    public boolean allowRedstone(World world) { return getRules(world).redstone; }
    public boolean allowVehicles(World world) { return getRules(world).vehicles; }

    public boolean isProtectionEnabled(World world, String key) {
        WorldRuleSet set = getRules(world);
        return switch (key.toLowerCase()) {
            case "pvp" -> set.pvp;
            case "mobs" -> set.mobs;
            case "containers" -> set.containers;
            case "pets" -> set.pets;
            case "farm", "farms" -> set.farms;
            case "animals" -> set.animals;
            case "redstone" -> set.redstone;
            case "vehicles" -> set.vehicles;
            case "fly" -> set.fly;
            case "entry" -> set.entry;
            default -> true;
        };
    }

    /**
     * Compact per-world rules digest published in the network registry
     * heartbeat (#80.9) — e.g. {@code "world:claims,pvp;spawn:claims"} — so
     * other backends can surface each server's rules in network listings.
     * Worlds without explicit overrides are omitted; capped at 240 chars.
     */
    public String summaryString() {
        StringBuilder sb = new StringBuilder();
        rules.forEach((world, set) -> {
            if (sb.length() >= 240) return;
            if (sb.length() > 0) sb.append(';');
            sb.append(world).append(':').append(flagList(set));
        });
        String s = sb.toString();
        return s.length() > 240 ? s.substring(0, 240) : s;
    }

    private static String flagList(WorldRuleSet s) {
        List<String> on = new ArrayList<>(11);
        if (s.allowClaims) on.add("claims");
        if (s.pvp) on.add("pvp");
        if (s.mobs) on.add("mobs");
        if (s.containers) on.add("containers");
        if (s.pets) on.add("pets");
        if (s.farms) on.add("farms");
        if (s.animals) on.add("animals");
        if (s.redstone) on.add("redstone");
        if (s.vehicles) on.add("vehicles");
        if (s.fly) on.add("fly");
        if (s.entry) on.add("entry");
        return String.join(",", on);
    }

    // --- Data Container ---
    public static class WorldRuleSet {
        public boolean allowClaims;
        public boolean pvp;
        public boolean mobs;
        public boolean containers;
        public boolean pets;
        public boolean farms;
        public boolean animals;
        public boolean redstone;
        public boolean vehicles;
        public boolean fly;
        public boolean entry;

        public WorldRuleSet(boolean allowClaims, boolean pvp, boolean mobs,
                            boolean containers, boolean pets, boolean farms,
                            boolean animals, boolean redstone, boolean vehicles,
                            boolean fly, boolean entry) {
            this.allowClaims = allowClaims;
            this.pvp = pvp;
            this.mobs = mobs;
            this.containers = containers;
            this.pets = pets;
            this.farms = farms;
            this.animals = animals;
            this.redstone = redstone;
            this.vehicles = vehicles;
            this.fly = fly;
            this.entry = entry;
        }
    }
}
