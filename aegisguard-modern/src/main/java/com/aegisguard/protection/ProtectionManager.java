package com.aegisguard.protection;

import com.aegisguard.AegisGuard;
import com.aegisguard.api.events.PlotEnterEvent;
import com.aegisguard.api.events.PlotLeaveEvent;
import com.aegisguard.data.Plot;
import com.aegisguard.guidance.DenialGuidance;
import com.aegisguard.hooks.protection.HookAction;
import com.aegisguard.scheduler.AegisScheduler;
import com.aegisguard.util.Compat;
import com.aegisguard.util.CompatParticle;
import com.aegisguard.util.TeleportUtil;
import com.aegisguard.util.Safe;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Phantom;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Slime;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.entity.Vehicle;
import org.bukkit.projectiles.ProjectileSource;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.entity.LingeringPotionSplashEvent;
import org.bukkit.event.entity.PlayerLeashEntityEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.PlayerBucketEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerRespawnEvent;

import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerHarvestBlockEvent;
import org.bukkit.event.player.PlayerShearEntityEvent;
import org.bukkit.event.player.PlayerTakeLecternBookEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.raid.RaidTriggerEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.event.weather.LightningStrikeEvent;
import org.bukkit.inventory.Inventory;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class ProtectionManager implements Listener {
    private static final Set<String> EXPLICIT_HOSTILE_TYPES = Set.of(
            "BLAZE",
            "BOGGED",
            "BREEZE",
            "CAVE_SPIDER",
            "CREAKING",
            "CREEPER",
            "DROWNED",
            "ELDER_GUARDIAN",
            "ENDERMAN",
            "ENDERMITE",
            "ENDER_DRAGON",
            "EVOKER",
            "GHAST",
            "GIANT",
            "GUARDIAN",
            "HOGLIN",
            "HUSK",
            "ILLUSIONER",
            "MAGMA_CUBE",
            "PHANTOM",
            "PIGLIN",
            "PIGLIN_BRUTE",
            "PILLAGER",
            "RAVAGER",
            "SHULKER",
            "SILVERFISH",
            "SKELETON",
            "SLIME",
            "SPIDER",
            "STRAY",
            "VEX",
            "VINDICATOR",
            "WARDEN",
            "WITCH",
            "WITHER",
            "WITHER_SKELETON",
            "ZOGLIN",
            "ZOMBIE",
            "ZOMBIE_VILLAGER",
            "ZOMBIFIED_PIGLIN"
    );

    private final AegisGuard plugin;

    private final com.aegisguard.util.CooldownMap<UUID> messageCooldowns = new com.aegisguard.util.CooldownMap<>();
    private final com.aegisguard.util.CooldownMap<UUID> mobCleanupCooldowns = new com.aegisguard.util.CooldownMap<>();
    private final Map<UUID, Long> pendingMobRemovals = new ConcurrentHashMap<>();
    /**
     * Entities mid corrective teleport. A vehicle move cannot be cancelled, so a
     * denied crossing is undone by teleporting back — and that teleport must not
     * be judged as a fresh entry into the claim the rider is already allowed to occupy.
     */
    private final Set<UUID> entryRewind = ConcurrentHashMap.newKeySet();

    /**
     * Enter/leave delivery. Production calls Bukkit; tests install a recording
     * fake so the order can be asserted without a server.
     */
    private TransitionEvents transitionEvents = new BukkitTransitionEvents();

    /** Flags forced ON inside server zones / safe zones. Superset of DEFAULT_PROTECTED_FLAGS + "explosions". */
    private static final Set<String> SAFE_ZONE_FORCED_FLAGS = Set.of(
            "pvp", "mobs", "animals", "containers", "piston-use", "farm", "redstone",
            "doors", "vehicles", "tnt-damage", "fire-spread", "explosions",
            "hopper-pipe", "liquid-flow", "teleport-ward", "storm-ward", "decor",
            "mob-griefing", "interactables");

    /**
     * Players standing in a claim with PvP protection cannot hurt players outside it.
     * Missing key keeps that behavior; servers set this false to restore the old one-sided check.
     */
    private static final String PVP_BLOCK_FROM_PROTECTED =
            "protection.pvp.block_attacks_from_protected_claims";

    /**
     * Passengers do not fire {@link org.bukkit.event.player.PlayerMoveEvent}.
     * Missing key keeps vehicle entry enforcement on.
     */
    private static final String ENFORCE_VEHICLE_ENTRY = "protection.entry.enforce_vehicles";

    /** Flags that default to ON (protected) on regular plots when no explicit value exists. */
    private static final Set<String> DEFAULT_PROTECTED_FLAGS = Set.of(
            "pvp", "animals", "containers", "doors", "redstone", "vehicles", "farm",
            "mobs", "tnt-damage", "fire-spread", "piston-use", "hopper-pipe",
            "liquid-flow", "teleport-ward", "storm-ward", "decor",
            "mob-griefing", "interactables");

    public ProtectionManager(AegisGuard plugin) {
        this.plugin = plugin;
    }

    // --------------------------------------------------
    // COMPATIBILITY (external protection plugins)
    // --------------------------------------------------

    /**
     * If another protection plugin claims/controls this location, AegisGuard yields.
     * This prevents “double-cancels”, conflicting behavior, and message spam.
     */
    private boolean shouldYieldToExternalProtection(Location loc, Player actor, HookAction action) {
        if (plugin.protectionHooks() != null) {
            return Safe.get(() -> plugin.protectionHooks().shouldBypass(loc, actor, action),
                    false, "ProtectionManager.shouldYield");
        }
        return false;
    }

    // --------------------------------------------------
    // LANGUAGE (Codex helper)
    // --------------------------------------------------

    private String tr(Player player, String key, String fallback) {
        String value = Safe.get(() -> plugin.codex() != null ? plugin.codex().tr(player, key) : null,
                null, "ProtectionManager.tr");
        if (value != null && !value.trim().isEmpty()) {
            return value;
        }
        return fallback;
    }

    // --------------------------------------------------
    // FLAG HELPERS (sync with Codex semantics)
    // --------------------------------------------------

    private boolean isProtectionActive(Plot plot, String flagKey, boolean defaultValue) {
        if (plot == null || flagKey == null) {
            return false;
        }

        String key = flagKey.toLowerCase(Locale.ROOT);

        boolean effectiveDefault = defaultValue;

        // mob-griefing-farm's missing-key default is the install-wide config
        // value, not DEFAULT_PROTECTED_FLAGS, so servers can flip farm behavior.
        if ("mob-griefing-farm".equals(key)) {
            org.bukkit.configuration.file.FileConfiguration cfg = plugin.getConfig();
            effectiveDefault = cfg == null
                    || cfg.getBoolean("protections.mob_griefing_allow_farm_mobs", true);
        }

        if ((plot.isServerZone() || plot.getFlag("safe_zone", false)) && SAFE_ZONE_FORCED_FLAGS.contains(key)) {
            effectiveDefault = true;
        }

        return plot.getFlag(key, effectiveDefault);
    }

    public boolean isFlagEnabled(Plot plot, String flagKey) {
        if (plot == null || flagKey == null) {
            return false;
        }

        String key = flagKey.toLowerCase(Locale.ROOT);
        // Safe / protected ON for missing keys on existing installs (GREEN=protected).
        // entry (true=open) and shop-interact (opt-in) intentionally default to false.
        return isProtectionActive(plot, key, DEFAULT_PROTECTED_FLAGS.contains(key));
    }

    /**
     * Whether {@code player} may enter {@code plot} under the same rules as walk-in entry.
     * Plot flag {@code entry=true} means open/public; {@code false} means closed/private.
     * Closed plots still admit INTERACT trust / Guest Pass INTERACT / Alliance Enter.
     */
    public boolean canEnterPlot(Player player, Plot plot) {
        if (player == null || plot == null) return true;
        if (plugin.isAdmin(player) || plugin.isBypassing(player)) return true;

        // Sealed run regions admit only their participants — beacons, network
        // travel, and plugin teleports all route through here.
        if (plugin.arena() != null && plugin.arena().isArenaEntryDenied(
                player, null, plot.getCenter(plugin))) return false;

        return entryVerdict(plot, player) == EntryRules.Verdict.ALLOW;
    }

    public boolean isMobProtectionEnabled(Plot plot) {
        if (plot == null) return false;
        if (!isMobBarrierEnabledForWorld(plot.getWorld())) return false;
        return plot.isServerZone() || isProtectionActive(plot, "mobs", false);
    }

    public boolean isMobBarrierEnabledForWorld(String worldName) {
        if (!plugin.cfg().isMobBarrierEnabled()) return false;
        if (worldName == null || worldName.isBlank()) return true;
        String path = "mob_barrier.per_world." + worldName + ".enabled";
        if (plugin.cfg().raw().isSet(path)) {
            return plugin.cfg().raw().getBoolean(path);
        }
        return true;
    }

    /**
     * Whether this entity should be affected by mob-barrier protection based on
     * hostile/passive/boss category toggles (defaults preserve hostile-only).
     */
    public boolean isProtectedMobCategory(Entity entity) {
        if (entity == null) return false;
        boolean protectHostile = plugin.cfg().raw().getBoolean("mob_barrier.protect_hostile", true);
        boolean protectPassive = plugin.cfg().raw().getBoolean("mob_barrier.protect_passive", false);
        boolean protectBoss = plugin.cfg().raw().getBoolean("mob_barrier.protect_boss", false);

        if (entity instanceof org.bukkit.entity.Boss || entity instanceof org.bukkit.entity.EnderDragon
                || entity instanceof org.bukkit.entity.Wither) {
            return protectBoss;
        }
        if (isHostileMob(entity)) {
            return protectHostile;
        }
        if (entity instanceof org.bukkit.entity.Animals || entity instanceof org.bukkit.entity.Ambient
                || entity instanceof org.bukkit.entity.WaterMob) {
            return protectPassive;
        }
        return false;
    }

    /**
     * Entities the "animals" ward protects. {@link ProtectedEntities} puts
     * villagers, golems, allays, and water mobs in that ward even though they
     * do not all implement {@code Animals}.
     */
    private static boolean isProtectedAnimalTarget(Entity entity) {
        if (entity == null) {
            return false;
        }
        return "ANIMALS".equals(ProtectedEntities.classify(entity.getType()).permission());
    }

    public String diagnoseMobProtection(Plot plot, Entity entity) {
        if (plot == null) return "no_plot";
        if (!plugin.cfg().isMobBarrierEnabled()) return "barrier_disabled";
        if (!isMobBarrierEnabledForWorld(plot.getWorld())) return "world_disabled:" + plot.getWorld();
        if (!isMobProtectionEnabled(plot)) return "plot_flag_off";
        if (entity != null && !isProtectedMobCategory(entity)) return "category_excluded:" + entity.getType();
        if (plot.isServerZone()) return "server_zone";
        return "plot_mobs_flag";
    }

    public boolean isSafeZoneEnabled(Plot plot) {
        return plot != null && plot.getFlag("safe_zone", false);
    }

    /**
     * {@code mob-griefing-farm} sub-option (true = sheep grazing, villager
     * farming, and same-plot falling blocks run inside the claim). Missing
     * keys fall back to {@code protections.mob_griefing_allow_farm_mobs};
     * server zones and safe zones always keep everything cancelled.
     */
    public boolean allowsFarmMobs(Plot plot) {
        if (plot == null || plot.isServerZone() || isSafeZoneEnabled(plot)) {
            return false;
        }
        return isFlagEnabled(plot, "mob-griefing-farm");
    }

    public void toggleSafeZone(Plot plot, boolean enabled) {
        if (plot == null) {
            return;
        }
        plot.setFlag("safe_zone", enabled);
        plugin.store().savePlot(plot);
    }

    /**
     * Server-plot only: players inside do not take damage (except void / kill).
     * Opt-in via Claim Settings. Folia-safe: EntityDamageEvent runs on the victim's region.
     */
    public boolean keepsHealth(Plot plot) {
        return plot != null && plot.isServerZone() && plot.getFlag("keep_health", false);
    }

    /**
     * Server-plot only: food and saturation do not drain. Eating can still raise food.
     * Folia-safe: FoodLevelChangeEvent runs on the player's region. Exhaustion
     * (1.20.3+) is handled by {@link SanctuaryExhaustionListener}.
     */
    public boolean keepsHunger(Plot plot) {
        return plot != null && plot.isServerZone() && plot.getFlag("keep_hunger", false);
    }

    /** Server-plot only: death does not drop experience. */
    public boolean keepsXp(Plot plot) {
        return plot != null && plot.isServerZone() && plot.getFlag("keep_xp", false);
    }

    /** Server-plot only: death does not drop the inventory. */
    public boolean keepsInventory(Plot plot) {
        return plot != null && plot.isServerZone() && plot.getFlag("keep_inventory", false);
    }

    static boolean isUnavoidableDamage(EntityDamageEvent.DamageCause cause) {
        if (cause == null) return false;
        return switch (cause) {
            case VOID, SUICIDE -> true;
            default -> {
                String name = cause.name();
                yield "KILL".equals(name) || "WORLD_BORDER".equals(name);
            }
        };
    }

    // --------------------------------------------------
    // SERVER SANCTUARY (keep health / keep hunger)
    // --------------------------------------------------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSanctuaryDamage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player player)) return;
        if (isUnavoidableDamage(e.getCause())) return;
        Plot plot = plugin.store().getPlotAt(player.getLocation());
        if (!keepsHealth(plot)) return;
        e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSanctuaryFood(FoodLevelChangeEvent e) {
        if (!(e.getEntity() instanceof Player player)) return;
        Plot plot = plugin.store().getPlotAt(player.getLocation());
        if (!keepsHunger(plot)) return;
        if (e.getFoodLevel() < player.getFoodLevel()) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSanctuaryDeath(PlayerDeathEvent e) {
        Player player = e.getEntity();
        if (player == null) return;
        Plot plot = plugin.store().getPlotAt(player.getLocation());
        if (keepsInventory(plot)) {
            e.setKeepInventory(true);
            e.getDrops().clear();
        }
        if (keepsXp(plot)) {
            e.setKeepLevel(true);
            e.setDroppedExp(0);
        }
    }

    // --------------------------------------------------
    // MOB SPAWNING & TARGETING
    // --------------------------------------------------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMobSpawn(CreatureSpawnEvent e) {
        if (!isHostileMob(e.getEntity())) {
            return;
        }

        Plot plot = plugin.store().getPlotAt(e.getLocation());
        if (plot == null) return;

        if (shouldYieldToExternalProtection(e.getLocation(), null, HookAction.MOB_SPAWN)) {
            return;
        }

        if (isMobProtectionEnabled(plot)) {
            e.setCancelled(true);
            removeHostileMob(e.getEntity());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMobTarget(EntityTargetLivingEntityEvent e) {
        if (!(e.getTarget() instanceof Player player)) {
            return;
        }

        Plot plot = plugin.store().getPlotAt(player.getLocation());
        if (plot == null) return;

        if (shouldYieldToExternalProtection(player.getLocation(), player, HookAction.MOB_TARGET)) {
            return;
        }

        if (isMobProtectionEnabled(plot)) {
            e.setCancelled(true);
            if (isHostileMob(e.getEntity()) && plot.isInside(e.getEntity().getLocation())) {
                queueProtectedHostileRemoval(e.getEntity());
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMobDamagePlayer(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim)) {
            return;
        }

        Entity damager = e.getDamager();
        Entity source = damager;

        if (damager instanceof Projectile proj && proj.getShooter() instanceof Entity shooter) {
            source = shooter;
        }

        if (!isHostileMob(source)) {
            return;
        }

        Plot plot = plugin.store().getPlotAt(victim.getLocation());
        if (plot == null) {
            return;
        }

        if (shouldYieldToExternalProtection(victim.getLocation(), victim, HookAction.MOB_DAMAGE_PLAYER)) {
            return;
        }

        if (isMobProtectionEnabled(plot)) {
            e.setCancelled(true);
            plugin.effects().playEffect("mobs", "deny", victim, victim.getLocation());
            if (plot.isInside(source.getLocation())) {
                queueProtectedHostileRemoval(source);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMobDamageAnimal(EntityDamageByEntityEvent e) {
        Entity target = e.getEntity();

        if (!isProtectedAnimalTarget(target)) {
            return;
        }

        Entity damager = e.getDamager();
        Entity source = damager;

        if (damager instanceof Projectile proj && proj.getShooter() instanceof Entity shooter) {
            source = shooter;
        }

        if (!isHostileMob(source)) {
            return;
        }

        Plot plot = plugin.store().getPlotAt(target.getLocation());
        if (plot == null) {
            return;
        }

        if (shouldYieldToExternalProtection(target.getLocation(), null, HookAction.MOB_DAMAGE_ANIMAL)) {
            return;
        }

        if (isProtectionActive(plot, "animals", true)) {
            e.setCancelled(true);
            plugin.effects().playEffect("animals", "deny", null, target.getLocation());
            if (plot.isInside(source.getLocation())) {
                queueProtectedHostileRemoval(source);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHostileTeleport(EntityTeleportEvent e) {
        if (e.getTo() == null) return;

        // Neutral teleporters blink across claim borders regardless of the mob-barrier
        // module — endermen and shulkers are gated under the mob-griefing ward instead.
        EntityType teleportType = e.getEntityType();
        if (teleportType == EntityType.ENDERMAN || teleportType == EntityType.SHULKER) {
            Plot destination = plugin.store().getPlotAt(e.getTo());
            if (destination == null) return;
            Plot origin = plugin.store().getPlotAt(e.getFrom());
            if (!isSamePlot(origin, destination)
                    && isProtectionActive(destination, "mob-griefing", true)) {
                e.setCancelled(true);
            }
            return;
        }

        if (!plugin.cfg().isMobBarrierEnabled()
                || !plugin.cfg().raw().getBoolean("mob_barrier.block_boundary_entry", true)
                || !isHostileMob(e.getEntity())) {
            return;
        }

        Plot destination = plugin.store().getPlotAt(e.getTo());
        if (!isMobProtectionEnabled(destination)) {
            return;
        }

        Plot origin = plugin.store().getPlotAt(e.getFrom());
        if (!isSamePlot(origin, destination)) {
            e.setCancelled(true);
        }
    }

    // --------------------------------------------------
    // PLAYER MOVEMENT (ENTER / LEAVE)
    // --------------------------------------------------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerMove(PlayerMoveEvent e) {
        if (e.getTo() == null) return;

        if (e.getFrom().getBlockX() == e.getTo().getBlockX()
                && e.getFrom().getBlockZ() == e.getTo().getBlockZ()) {
            return;
        }

        Player p = e.getPlayer();
        if (plugin.arena() != null
                && plugin.arena().isArenaEntryDenied(p, e.getFrom(), e.getTo())) {
            e.setCancelled(true);
            sendPlotMessage(p, tr(p, "arena_run_sealed",
                    "&cThat arena run is sealed — only its party may enter."));
            return;
        }
        Plot from = plugin.store().getPlotAt(e.getFrom());
        Plot to = plugin.store().getPlotAt(e.getTo());
        boolean crossing = to != null && !to.equals(from);

        Transition transition = guardTransition(p, from, to);
        if (transition != Transition.ALLOW) {
            e.setCancelled(true);
            denyTransition(p, transition);
            return;
        }

        if (crossing && to.getEntryEffect() != null) {
            plugin.effects().playCustomEffect(p, to.getEntryEffect(), to.getCenter(plugin));
        }

        if (to != null && isMobProtectionEnabled(to)) {
            purgePlotHostilesForPlayer(p, to);
        }
    }

    /**
     * Private plots deny entry unless the player has INTERACT trust OR this plot's
     * Alliance Entry toggle is ON and the player is a member of the joined alliance.
     * Alliance Entry defaults OFF — membership alone never opens a private plot.
     * Role-flag ENTRY overrides (Allow/Deny) beat the plot entry flag for that role.
     * A ban denies entry as well. Shared by walking, teleport, respawn, join, and
     * vehicle enforcement so every path applies identical rules.
     */
    private boolean isEntryDenied(Plot to, Player p) {
        return entryVerdict(to, p) != EntryRules.Verdict.ALLOW;
    }

    private EntryRules.Verdict entryVerdict(Plot to, Player p) {
        return EntryRules.decide(
                to.isBanned(p.getUniqueId()),
                to.resolveRoleFlagOverride(p.getUniqueId(), "entry"),
                to.getFlag("entry", true),
                to.hasPermission(p.getUniqueId(), "INTERACT", plugin),
                to.allowsAllianceEntry(p.getUniqueId(), plugin));
    }

    /**
     * Enter, then leave, and only after the enter is accepted. A cancelled
     * {@link PlotEnterEvent} never produces a {@link PlotLeaveEvent}, so a
     * listener cannot observe a player leaving a plot they are still standing in.
     * Walking out into wilderness has no enter to veto, so the leave is fired
     * on its own. Staff bypass the denial and still cross.
     */
    enum Transition {
        ALLOW, DENY_BANNED, DENY_PRIVATE, DENY_VETOED
    }

    /**
     * How a crossing notifies the API. {@code fireEnter} returns true when a
     * listener cancelled the enter.
     */
    interface TransitionEvents {
        boolean fireEnter(Player player, Plot to);

        void fireLeave(Player player, Plot from);
    }

    void setTransitionEvents(TransitionEvents events) {
        this.transitionEvents = events == null ? new BukkitTransitionEvents() : events;
    }

    Transition guardTransition(Player p, @Nullable Plot from, @Nullable Plot to) {
        return guardTransition(p, from, to, true);
    }

    /**
     * @param announce false when the player is already standing in the claim
     *                 (login). The denial is the same; enter and leave are not
     *                 fired, because {@link PlotEnterEvent} cancels a crossing
     *                 the player is not making.
     */
    private Transition guardTransition(Player p, @Nullable Plot from, @Nullable Plot to, boolean announce) {
        if (to == null || to.equals(from)) {
            if (announce && to == null && from != null) {
                transitionEvents.fireLeave(p, from);
            }
            return Transition.ALLOW;
        }
        if (!(plugin.isAdmin(p) || plugin.isBypassing(p)) && isEntryDenied(to, p)) {
            EntryRules.Verdict verdict = entryVerdict(to, p);
            return verdict == EntryRules.Verdict.DENY_BANNED
                    ? Transition.DENY_BANNED
                    : Transition.DENY_PRIVATE;
        }
        if (!announce) {
            return Transition.ALLOW;
        }
        if (transitionEvents.fireEnter(p, to)) {
            return Transition.DENY_VETOED;
        }
        if (from != null) {
            transitionEvents.fireLeave(p, from);
        }
        return Transition.ALLOW;
    }

    private void denyTransition(Player p, Transition transition) {
        if (transition == Transition.DENY_BANNED) {
            sendPlotMessage(p, tr(p, "plot_banned_entry",
                    "&c⛔ You are banned from entering this claim."));
            return;
        }
        if (transition == Transition.DENY_PRIVATE) {
            sendPlotMessage(p, tr(p, "plot_entry_denied",
                    "&c⛔ Entry denied. This claim is private."));
        }
    }

    private static final class BukkitTransitionEvents implements TransitionEvents {
        @Override
        public boolean fireEnter(Player player, Plot to) {
            PlotEnterEvent enter = new PlotEnterEvent(to, player);
            Bukkit.getPluginManager().callEvent(enter);
            return enter.isCancelled();
        }

        @Override
        public void fireLeave(Player player, Plot from) {
            Bukkit.getPluginManager().callEvent(new PlotLeaveEvent(from, player));
        }
    }

    // --------------------------------------------------
    // COMBAT (PVP)
    // --------------------------------------------------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityDamage(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim)) {
            return;
        }

        DamageSources.Attribution attribution = DamageSources.resolve(e.getDamager());
        if (attribution == null) {
            // End crystals and block blasts (respawn anchors, beds) have no player
            // on this API. A creeper is an entity explosion and is left alone.
            if (isUnattributedPlayerBlast(e) && protectedClaim(victim.getLocation())) {
                e.setCancelled(true);
            }
            return;
        }

        if (!pvpDenied(attribution, victim, victim.getLocation())) {
            return;
        }
        e.setCancelled(true);
        Player attacker = attribution.online();
        if (attacker != null) {
            plugin.effects().playEffect("pvp", "deny", attacker, victim.getLocation());
        }
    }

    /**
     * Beds and respawn anchors damage through a plain {@link EntityDamageEvent}
     * with cause {@code BLOCK_EXPLOSION} and no entity damager. Entity events are
     * handled by {@link #onEntityDamage}.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplosionDamage(EntityDamageEvent e) {
        if (e instanceof EntityDamageByEntityEvent) {
            return;
        }
        if (e.getCause() != EntityDamageEvent.DamageCause.BLOCK_EXPLOSION) {
            return;
        }
        if (!(e.getEntity() instanceof Player victim)) {
            return;
        }
        if (protectedClaim(victim.getLocation())) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCombust(EntityCombustByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim)) {
            return;
        }
        DamageSources.Attribution attribution = DamageSources.resolve(e.getCombuster());
        if (attribution == null) {
            return;
        }
        if (pvpDenied(attribution, victim, victim.getLocation())) {
            e.setCancelled(true);
        }
    }

    /**
     * True when this hit must be cancelled. Admin, external-plugin yield, and arena
     * PvP runs are exemptions and match the previous {@code onEntityDamage} order.
     * Alliance friendly-fire is folded into the victim side only when the plot flag
     * itself would allow the hit, which is where that check used to run.
     */
    private boolean pvpDenied(DamageSources.Attribution attribution, Player victim, @Nullable Location victimLoc) {
        if (attribution == null || victim == null) {
            return false;
        }
        Player attacker = attribution.online();
        if (attacker != null && plugin.isAdmin(attacker)) {
            return false;
        }
        if (attacker != null && victimLoc != null
                && shouldYieldToExternalProtection(victimLoc, attacker, HookAction.PVP)) {
            return false;
        }
        // Arena PVP runs: fighters in the same active PVP-mode run may hit
        // each other regardless of the floor plot's pvp flag.
        if (attacker != null && plugin.arena() != null
                && Safe.get(() -> plugin.arena().isArenaPvpAllowed(attacker, victim),
                        false, "ProtectionManager.arenaPvp")) {
            return false;
        }

        Plot victimPlot = plotAt(victimLoc);
        Plot attackerPlot = plotAt(attribution.origin());
        boolean samePlot = victimPlot != null && attackerPlot != null
                && victimPlot.getPlotId() != null
                && victimPlot.getPlotId().equals(attackerPlot.getPlotId());
        PvpRules.Verdict verdict = PvpRules.decide(
                attribution.playerId(),
                victim.getUniqueId(),
                pvpSide(attacker, attribution.origin(), attribution.playerId(), null, samePlot),
                pvpSide(attacker, victimLoc, attribution.playerId(), victim.getUniqueId(), true),
                blockAttacksFromProtectedClaims());
        return verdict != PvpRules.Verdict.ALLOW;
    }

    /**
     * Whether {@code actorId} is warded at {@code loc}. Null plot means not protected.
     * An admin actor is not warded. A role-flag override is final when it denies, and
     * when it allows only if {@code allowOverrideApplies}: an ALLOW override lets that
     * player fight people standing in the claim, and does not let them attack out of
     * it. Owners resolve as ALLOW, so treating ALLOW as "this claim is safe to shoot
     * from" would leave the safe-zone camp open for the claim owner and would also
     * stop owners fighting inside their own claim if the outward check ignored the
     * override entirely.
     *
     * <p>Alliance friendly-fire is applied only when {@code otherId} is set and the
     * flag itself is off, matching the old victim-plot order (override returns first).
     */
    private PvpRules.Side pvpSide(@Nullable Player actor, @Nullable Location loc,
                                  @Nullable UUID actorId, @Nullable UUID otherId,
                                  boolean allowOverrideApplies) {
        Plot plot = plotAt(loc);
        if (plot == null) {
            return new PvpRules.Side(null, false);
        }
        UUID plotId = plot.getPlotId();
        if (actor != null && plugin.isAdmin(actor)) {
            return new PvpRules.Side(plotId, false);
        }
        UUID actorKey = actorId != null ? actorId : (actor == null ? null : actor.getUniqueId());
        if (actorKey != null) {
            Boolean override = plot.resolveRoleFlagOverride(actorKey, "pvp");
            if (override != null) {
                if (!override) {
                    return new PvpRules.Side(plotId, true);
                }
                if (allowOverrideApplies) {
                    return new PvpRules.Side(plotId, false);
                }
            }
        }
        if (isProtectionActive(plot, "pvp", true)) {
            return new PvpRules.Side(plotId, true);
        }
        if (actorKey != null && otherId != null && plot.areAllianceAllies(actorKey, otherId, plugin)) {
            return new PvpRules.Side(plotId, true);
        }
        return new PvpRules.Side(plotId, false);
    }

    private boolean isUnattributedPlayerBlast(EntityDamageByEntityEvent e) {
        EntityDamageEvent.DamageCause cause = e.getCause();
        if (cause == EntityDamageEvent.DamageCause.BLOCK_EXPLOSION) {
            return true;
        }
        return cause == EntityDamageEvent.DamageCause.ENTITY_EXPLOSION
                && e.getDamager() instanceof EnderCrystal;
    }

    private boolean protectedClaim(@Nullable Location loc) {
        return isProtectionActive(plotAt(loc), "pvp", true);
    }

    private @Nullable Plot plotAt(@Nullable Location loc) {
        if (loc == null || plugin.store() == null) {
            return null;
        }
        return plugin.store().getPlotAt(loc);
    }

    private boolean blockAttacksFromProtectedClaims() {
        if (plugin.cfg() == null || plugin.cfg().raw() == null) {
            return true;
        }
        return plugin.cfg().raw().getBoolean(PVP_BLOCK_FROM_PROTECTED, true);
    }

    private boolean enforceVehicleEntry() {
        if (plugin.cfg() == null || plugin.cfg().raw() == null) {
            return true;
        }
        return plugin.cfg().raw().getBoolean(ENFORCE_VEHICLE_ENTRY, true);
    }

    // --------------------------------------------------
    // ANIMALS (INCLUDING TAMEABLE PETS)
    // --------------------------------------------------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onAnimalDamage(EntityDamageByEntityEvent e) {
        Entity target = e.getEntity();

        if (!isProtectedAnimalTarget(target)) {
            return;
        }

        Player p = resolveAttacker(e.getDamager());
        if (p == null || plugin.isAdmin(p)) {
            return;
        }

        Plot plot = plugin.store().getPlotAt(target.getLocation());
        if (plot == null) return;

        if (shouldYieldToExternalProtection(target.getLocation(), p, HookAction.ANIMAL_DAMAGE)) {
            return;
        }

        Boolean animalsOverride = plot.resolveRoleFlagOverride(p.getUniqueId(), "animals");
        if (animalsOverride != null) {
            if (!animalsOverride) {
                e.setCancelled(true);
                plugin.effects().playEffect("animals", "deny", p, target.getLocation());
                DenialGuidance.track(plugin, p, plot);
            }
            return;
        }
        if (isProtectionActive(plot, "animals", true)
                && !plot.hasPermission(p.getUniqueId(), "ANIMALS", plugin)) {
            e.setCancelled(true);
            plugin.effects().playEffect("animals", "deny", p, target.getLocation());
            DenialGuidance.track(plugin, p, plot);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onAnimalInteract(PlayerInteractEntityEvent e) {
        Entity clicked = e.getRightClicked();

        if (!isProtectedAnimalTarget(clicked)) {
            return;
        }

        Player p = e.getPlayer();
        if (plugin.isAdmin(p)) {
            return;
        }

        Plot plot = plugin.store().getPlotAt(clicked.getLocation());
        if (plot == null) return;

        if (shouldYieldToExternalProtection(clicked.getLocation(), p, HookAction.ANIMAL_INTERACT)) {
            return;
        }

        Boolean animalsOverride = plot.resolveRoleFlagOverride(p.getUniqueId(), "animals");
        if (animalsOverride != null) {
            if (!animalsOverride) {
                e.setCancelled(true);
                plugin.effects().playEffect("animals", "deny", p, clicked.getLocation());
                DenialGuidance.track(plugin, p, plot);
            }
            return;
        }
        if (isProtectionActive(plot, "animals", true)
                && !plot.hasPermission(p.getUniqueId(), "ANIMALS", plugin)) {
            e.setCancelled(true);
            plugin.effects().playEffect("animals", "deny", p, clicked.getLocation());
            DenialGuidance.track(plugin, p, plot);
        }
    }

    /**
     * A hooked entity is pulled toward the fisher — the only forced-movement
     * vector that crosses a border without firing a move or teleport event.
     * Release the hook when the caught entity sits inside a claim the fisher
     * cannot use, or when the pull would drag a player into a claim that
     * denies them (or out of one the fisher cannot enter).
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerFish(PlayerFishEvent e) {
        if (e.getState() != PlayerFishEvent.State.CAUGHT_ENTITY) return;
        Entity caught = e.getCaught();
        if (caught == null) return;

        Player p = e.getPlayer();
        if (p == null || plugin.isAdmin(p) || plugin.isBypassing(p)) return;

        if (caught instanceof Player target) {
            Plot fisherPlot = plugin.store().getPlotAt(p.getLocation());
            Plot victimPlot = plugin.store().getPlotAt(target.getLocation());
            boolean pullIntoDenied = fisherPlot != null && !canEnterPlot(target, fisherPlot);
            boolean pullOutOfDenied = victimPlot != null && !victimPlot.equals(fisherPlot)
                    && !canEnterPlot(p, victimPlot);
            if (pullIntoDenied || pullOutOfDenied) {
                e.setCancelled(true);
                plugin.effects().playEffect("entry", "deny", p, target.getLocation());
            }
            return;
        }

        Plot plot = plugin.store().getPlotAt(caught.getLocation());
        if (plot == null) return;

        if (ProtectedEntities.classify(caught.getType()) == ProtectedEntities.Category.ARMOR_STAND) {
            if (shouldYieldToExternalProtection(caught.getLocation(), p, HookAction.BLOCK_BREAK)) {
                return;
            }
            boolean denied = isFlagEnabled(plot, "decor")
                    ? !plot.canUseWard(p, caught.getLocation(), plugin, "DECOR")
                            && !plot.canBuildAt(p, caught.getLocation(), plugin, "BLOCK_BREAK")
                    : !plot.canBuildAt(p, caught.getLocation(), plugin, "BLOCK_BREAK");
            if (denied) {
                e.setCancelled(true);
                plugin.effects().playEffect("decor", "deny", p, caught.getLocation());
            }
            return;
        }

        if (!isProtectedAnimalTarget(caught)) return;

        if (shouldYieldToExternalProtection(caught.getLocation(), p, HookAction.ANIMAL_INTERACT)) {
            return;
        }

        Boolean animalsOverride = plot.resolveRoleFlagOverride(p.getUniqueId(), "animals");
        if (animalsOverride != null) {
            if (!animalsOverride) {
                e.setCancelled(true);
                plugin.effects().playEffect("animals", "deny", p, caught.getLocation());
                DenialGuidance.track(plugin, p, plot);
            }
            return;
        }
        if (isProtectionActive(plot, "animals", true)
                && !plot.hasPermission(p.getUniqueId(), "ANIMALS", plugin)) {
            e.setCancelled(true);
            plugin.effects().playEffect("animals", "deny", p, caught.getLocation());
            DenialGuidance.track(plugin, p, plot);
        }
    }

    // --------------------------------------------------
    // DOORS vs REDSTONE INTERACTION
    // --------------------------------------------------

    private static boolean isDoorLike(Material type) {
        if (type == null) return false;
        String name = type.name();
        return name.contains("DOOR") || name.contains("TRAPDOOR") || name.contains("FENCE_GATE")
                || name.contains("GATE");
    }

    private static boolean isRedstoneControl(Material type) {
        if (type == null) return false;
        String name = type.name();
        // Doors/gates use the doors flag — keep redstone to buttons, levers, plates, etc.
        if (isDoorLike(type)) return false;
        return name.contains("BUTTON")
                || name.contains("LEVER")
                || name.contains("PRESSURE_PLATE")
                || name.contains("DAYLIGHT_DETECTOR")
                || name.equals("REPEATER")
                || name.equals("COMPARATOR")
                || name.equals("REDSTONE_WIRE");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDoorInteract(PlayerInteractEvent e) {
        if (e.getClickedBlock() == null) return;
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK && e.getAction() != Action.PHYSICAL) return;
        if (!isDoorLike(e.getClickedBlock().getType())) return;

        Player p = e.getPlayer();
        if (plugin.isAdmin(p)) return;

        Plot plot = plugin.store().getPlotAt(e.getClickedBlock().getLocation());
        if (plot == null) return;

        if (shouldYieldToExternalProtection(e.getClickedBlock().getLocation(), p, HookAction.REDSTONE_INTERACT)) {
            return;
        }

        if (isProtectionActive(plot, "doors", true)
                && !plot.canUseWard(p, e.getClickedBlock().getLocation(), plugin, "DOORS")) {
            e.setCancelled(true);
            plugin.effects().playEffect("redstone", "deny", p, e.getClickedBlock().getLocation());
            DenialGuidance.track(plugin, p, plot);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onRedstoneInteract(PlayerInteractEvent e) {
        if (e.getClickedBlock() == null) {
            return;
        }
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK && e.getAction() != Action.PHYSICAL) {
            return;
        }

        Material type = e.getClickedBlock().getType();
        if (!isRedstoneControl(type)) {
            return;
        }

        Player p = e.getPlayer();
        if (plugin.isAdmin(p)) {
            return;
        }

        Plot plot = plugin.store().getPlotAt(e.getClickedBlock().getLocation());
        if (plot == null) return;

        if (shouldYieldToExternalProtection(e.getClickedBlock().getLocation(), p, HookAction.REDSTONE_INTERACT)) {
            return;
        }

        if (isProtectionActive(plot, "redstone", true)
                && !plot.canUseWard(p, e.getClickedBlock().getLocation(), plugin, "REDSTONE")) {
            e.setCancelled(true);
            plugin.effects().playEffect("redstone", "deny", p, e.getClickedBlock().getLocation());
            DenialGuidance.track(plugin, p, plot);
        }
    }

    // --------------------------------------------------
    // TELEPORT WARD (pearl / chorus / portals)
    // --------------------------------------------------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTeleportWard(PlayerTeleportEvent e) {
        if (e.getTo() == null) return;
        PlayerTeleportEvent.TeleportCause cause = e.getCause();
        if (cause != PlayerTeleportEvent.TeleportCause.ENDER_PEARL
                && cause != PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT
                && cause != PlayerTeleportEvent.TeleportCause.NETHER_PORTAL
                && cause != PlayerTeleportEvent.TeleportCause.END_PORTAL
                && cause != PlayerTeleportEvent.TeleportCause.END_GATEWAY) {
            return;
        }

        Player p = e.getPlayer();
        Plot from = plugin.store().getPlotAt(e.getFrom());
        Plot to = plugin.store().getPlotAt(e.getTo());
        if (to == null || to.equals(from)) return;
        if (!isProtectionActive(to, "teleport-ward", true)) return;

        if (!canEnterPlot(p, to)) {
            e.setCancelled(true);
            String deniedMsg = tr(p, "plot_teleport_ward_denied",
                    "&c⛔ Teleport Ward blocks entry into this claim.");
            sendPlotMessage(p, deniedMsg);
            plugin.effects().playEffect("entry", "deny", p, e.getTo());
        }
    }

    // --------------------------------------------------
    // ENTRY GATE (teleports / respawns / joins)
    // --------------------------------------------------

    /**
     * Border enforcement for teleportation of every cause — the walk-in move check alone let
     * players bypass entry flags and bans through /tpa accepts, /back, plugin /tp commands,
     * and similar. Also fires PlotEnterEvent / PlotLeaveEvent on teleport transitions so API
     * consumers, Hearth rooms, and territory tracking stay in sync.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTeleportEntry(PlayerTeleportEvent e) {
        if (e.getTo() == null) return;
        Player p = e.getPlayer();
        if (entryRewind.contains(p.getUniqueId())) return;
        if (plugin.isAdmin(p) || plugin.isBypassing(p)) return;
        if (plugin.arena() != null
                && plugin.arena().isArenaEntryDenied(p, e.getFrom(), e.getTo())) {
            e.setCancelled(true);
            sendPlotMessage(p, tr(p, "arena_run_sealed",
                    "&cThat arena run is sealed — only its party may enter."));
            return;
        }

        Plot from = plugin.store().getPlotAt(e.getFrom());
        Plot to = plugin.store().getPlotAt(e.getTo());
        Transition transition = guardTransition(p, from, to);
        if (transition == Transition.ALLOW) return;
        e.setCancelled(true);
        denyTransition(p, transition);
    }

    /**
     * Respawn points (beds, anchors) inside a claim the player may not enter are rerouted to
     * the world spawn — respawn cannot be cancelled, only relocated.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerRespawnEntry(PlayerRespawnEvent e) {
        Player p = e.getPlayer();
        if (plugin.isAdmin(p) || plugin.isBypassing(p)) return;
        if (e.getRespawnLocation() == null) return;
        if (plugin.arena() != null
                && plugin.arena().isArenaEntryDenied(p, null, e.getRespawnLocation())) {
            e.setRespawnLocation(e.getRespawnLocation().getWorld().getSpawnLocation());
            sendPlotMessage(p, tr(p, "arena_run_sealed",
                    "&cThat arena run is sealed — only its party may enter."));
            return;
        }

        Plot plot = plugin.store().getPlotAt(e.getRespawnLocation());
        Transition transition = guardTransition(p, null, plot);
        if (transition == Transition.ALLOW) {
            // Opt-in: a respawn point inside a claim where the player holds no
            // role (e.g. a bed slept in before losing access) reroutes to the
            // world spawn instead of materializing them on foreign land. The
            // owner has no role-map entry — getRole defaults them to visitor —
            // so they are excluded explicitly.
            if (plot != null
                    && plugin.cfg().raw().getBoolean("protection.entry.deny_foreign_spawn_points", false)
                    && !plot.isOwner(p.getUniqueId())
                    && "visitor".equalsIgnoreCase(plot.getRole(p.getUniqueId()))) {
                e.setRespawnLocation(e.getRespawnLocation().getWorld().getSpawnLocation());
            }
            return;
        }
        e.setRespawnLocation(e.getRespawnLocation().getWorld().getSpawnLocation());
        denyTransition(p, transition);
    }

    /**
     * A player who logs back in while banned from the claim they are standing in is ejected to
     * the world spawn. One tick later so the login settles; runs on the player's region.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoinBannedEntry(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (plugin.isAdmin(p) || plugin.isBypassing(p)) return;

        Plot plot = plugin.store().getPlotAt(p.getLocation());
        // Already standing here, so this is not a crossing: same denial as a
        // walk-in, and no enter/leave. A private claim still does not eject
        // on login — only a ban does.
        if (guardTransition(p, null, plot, false) != Transition.DENY_BANNED) return;

        plugin.scheduler().runEntityLater(p, () -> {
            if (!p.isOnline()) return;
            Plot inside = plugin.store().getPlotAt(p.getLocation());
            if (inside == null) return;
            if (guardTransition(p, null, inside, false) != Transition.DENY_BANNED) return;
            // Cross-region on Folia — must be the async-capable path, not sync teleport.
            com.aegisguard.util.TeleportUtil.safeTeleportToCurrentWorldSpawn(plugin, p);
            denyTransition(p, Transition.DENY_BANNED);
        }, null, 1L);
    }

    // --------------------------------------------------
    // STORM WARD (lightning)
    // --------------------------------------------------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onLightningStrike(LightningStrikeEvent e) {
        Plot plot = plugin.store().getPlotAt(e.getLightning().getLocation());
        if (plot != null && isProtectionActive(plot, "storm-ward", true)) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onLightningDamage(EntityDamageEvent e) {
        String causeName = e.getCause() == null ? "" : e.getCause().name();
        if (!causeName.contains("LIGHTNING")) return;

        Plot plot = plugin.store().getPlotAt(e.getEntity().getLocation());
        if (plot != null && isProtectionActive(plot, "storm-ward", true)) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onLightningIgnite(BlockIgniteEvent e) {
        if (e.getCause() != BlockIgniteEvent.IgniteCause.LIGHTNING) return;
        Plot plot = plugin.store().getPlotAt(e.getBlock().getLocation());
        if (plot != null && isProtectionActive(plot, "storm-ward", true)) {
            e.setCancelled(true);
        }
    }

    // --------------------------------------------------
    // HOPPER PIPE WARD (cross-border InventoryMoveItem)
    // --------------------------------------------------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHopperPipe(InventoryMoveItemEvent e) {
        Location fromLoc = inventoryLocation(e.getSource());
        Location toLoc = inventoryLocation(e.getDestination());
        if (fromLoc == null || toLoc == null) return;

        Plot fromPlot = plugin.store().getPlotAt(fromLoc);
        Plot toPlot = plugin.store().getPlotAt(toLoc);
        if (fromPlot == null && toPlot == null) return;
        if (fromPlot != null && toPlot != null && fromPlot.getPlotId().equals(toPlot.getPlotId())) return;

        boolean protectFrom = fromPlot != null && isProtectionActive(fromPlot, "hopper-pipe", true);
        boolean protectTo = toPlot != null && isProtectionActive(toPlot, "hopper-pipe", true);
        if (protectFrom || protectTo) {
            e.setCancelled(true);
        }
    }

    private static Location inventoryLocation(Inventory inventory) {
        if (inventory == null) return null;
        Location loc = Safe.get(() -> inventory.getLocation(), null, "ProtectionManager.invLocation");
        if (loc != null) return loc;
        org.bukkit.inventory.InventoryHolder holder = inventory.getHolder();
        if (holder instanceof org.bukkit.block.Container container) {
            return container.getLocation();
        }
        if (holder instanceof org.bukkit.block.DoubleChest chest) {
            return chest.getLocation();
        }
        if (holder instanceof org.bukkit.entity.Entity entity) {
            return entity.getLocation();
        }
        if (holder instanceof BlockState state) {
            return state.getLocation();
        }
        return null;
    }

    // --------------------------------------------------
    // VEHICLES
    // --------------------------------------------------

    /**
     * Passengers do not fire {@link PlayerMoveEvent}. A riding player who is
     * banned, or who lacks entry on a private claim, is ejected and the vehicle
     * is teleported back to where the crossing started. The event itself is not
     * cancellable.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onVehicleMoveEntry(VehicleMoveEvent e) {
        if (!enforceVehicleEntry()) return;
        Vehicle vehicle = e.getVehicle();
        if (vehicle == null || entryRewind.contains(vehicle.getUniqueId())) return;
        if (vehicle.getPassengers().isEmpty()) return;

        Location fromLoc = e.getFrom();
        Location toLoc = e.getTo();
        if (fromLoc == null || toLoc == null) return;
        if (fromLoc.getBlockX() == toLoc.getBlockX()
                && fromLoc.getBlockZ() == toLoc.getBlockZ()) {
            return;
        }

        Plot from = plugin.store().getPlotAt(fromLoc);
        Plot to = plugin.store().getPlotAt(toLoc);

        List<Player> riders = new ArrayList<>();
        for (Entity passenger : vehicle.getPassengers()) {
            if (passenger instanceof Player player) {
                riders.add(player);
            }
        }
        if (riders.isEmpty()) return;

        // Not entering a claim. Riding out into wilderness still leaves the plot.
        if (to == null || to.equals(from)) {
            for (Player rider : riders) {
                guardTransition(rider, from, to);
            }
            return;
        }

        List<Player> arenaBlocked = new ArrayList<>();
        List<Player> claimRiders = new ArrayList<>();
        Map<UUID, EntryRules.Verdict> verdicts = new HashMap<>();
        for (Player rider : riders) {
            if (plugin.arena() != null
                    && plugin.arena().isArenaEntryDenied(rider, fromLoc, toLoc)) {
                arenaBlocked.add(rider);
                continue;
            }
            claimRiders.add(rider);
            if (plugin.isAdmin(rider) || plugin.isBypassing(rider)) {
                verdicts.put(rider.getUniqueId(), EntryRules.Verdict.ALLOW);
            } else {
                verdicts.put(rider.getUniqueId(), entryVerdict(to, rider));
            }
        }

        List<UUID> ejectIds = VehicleEntryGuard.passengersToEject(
                from,
                to,
                claimRiders.stream().map(Player::getUniqueId).toList(),
                id -> verdicts.getOrDefault(id, EntryRules.Verdict.ALLOW));

        if (arenaBlocked.isEmpty() && ejectIds.isEmpty()) {
            for (Player rider : claimRiders) {
                Transition transition = guardTransition(rider, from, to);
                if (transition != Transition.ALLOW) {
                    denyTransition(rider, transition);
                    rewindCrossing(vehicle, List.of(rider), fromLoc);
                    return;
                }
                if (to.getEntryEffect() != null) {
                    plugin.effects().playCustomEffect(rider, to.getEntryEffect(), to.getCenter(plugin));
                }
            }
            return;
        }

        List<Player> ejected = new ArrayList<>(arenaBlocked.size() + ejectIds.size());
        for (Player rider : arenaBlocked) {
            sendPlotMessage(rider, tr(rider, "arena_run_sealed",
                    "&cThat arena run is sealed — only its party may enter."));
            ejected.add(rider);
        }
        for (Player rider : claimRiders) {
            if (!ejectIds.contains(rider.getUniqueId())) continue;
            denyTransition(rider, transitionFor(verdicts.get(rider.getUniqueId())));
            ejected.add(rider);
        }
        rewindCrossing(vehicle, ejected, fromLoc);
    }

    /**
     * Eject denied riders and teleport the vehicle and those riders back on each
     * entity's region thread. Marks every occupant so {@link #onTeleportEntry}
     * does not cancel the return into a claim they are already allowed to occupy.
     */
    private void rewindCrossing(Vehicle vehicle, List<Player> ejected, Location back) {
        Set<UUID> marks = new HashSet<>();
        marks.add(vehicle.getUniqueId());
        for (Entity passenger : vehicle.getPassengers()) {
            if (passenger != null) {
                marks.add(passenger.getUniqueId());
            }
        }
        for (Player rider : ejected) {
            if (rider != null) {
                marks.add(rider.getUniqueId());
            }
        }
        entryRewind.addAll(marks);

        Location target = back.clone();
        AtomicInteger pending = new AtomicInteger(ejected.size() + 1);
        Runnable finished = () -> {
            if (pending.decrementAndGet() != 0) return;
            if (!plugin.scheduler().runEntityLater(
                    vehicle,
                    () -> entryRewind.removeAll(marks),
                    () -> entryRewind.removeAll(marks),
                    1L).accepted()) {
                entryRewind.removeAll(marks);
            }
        };
        for (Player rider : ejected) {
            vehicle.removePassenger(rider);
            scheduleRewind(rider, target, finished);
        }
        scheduleRewind(vehicle, target, finished);
    }

    private void scheduleRewind(Entity entity, Location target, Runnable finished) {
        Runnable teleport = () -> {
            try {
                TeleportUtil.safeTeleport(plugin, entity, target).whenComplete((ok, err) -> finished.run());
            } catch (Exception error) {
                Safe.note("ProtectionManager.rewind", error);
                finished.run();
            }
        };
        // A retired entity runs {@code finished} inside runEntity. Calling it again
        // would drop the rewind mark before the vehicle teleport is scheduled.
        AegisScheduler.DispatchResult result = plugin.scheduler().runEntity(entity, teleport, finished);
        if (result != AegisScheduler.DispatchResult.REJECTED_RETIRED_ENTITY && !result.accepted()) {
            finished.run();
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onVehicleEnter(VehicleEnterEvent e) {
        if (!(e.getEntered() instanceof Player p)) {
            return;
        }
        if (plugin.isAdmin(p)) {
            return;
        }

        Plot plot = plugin.store().getPlotAt(e.getVehicle().getLocation());
        if (plot == null) return;

        if (shouldYieldToExternalProtection(e.getVehicle().getLocation(), p, HookAction.VEHICLE_ENTER)) {
            return;
        }

        if (isProtectionActive(plot, "vehicles", false)
                && !plot.canInteractAt(p, e.getVehicle().getLocation(), plugin, "VEHICLES")) {
            e.setCancelled(true);
            plugin.effects().playEffect("vehicles", "deny", p, e.getVehicle().getLocation());
        }
    }

    // --------------------------------------------------
    // UTIL
    // --------------------------------------------------

    private static Transition transitionFor(@Nullable EntryRules.Verdict verdict) {
        if (verdict == EntryRules.Verdict.DENY_BANNED) {
            return Transition.DENY_BANNED;
        }
        return Transition.DENY_PRIVATE;
    }

    private void sendPlotMessage(Player p, String msg) {
        if (msg == null || msg.isEmpty()) return;
        if (messageCooldowns.isCooling(p.getUniqueId())) return;

        plugin.runMain(p, () -> p.sendMessage(plugin.msg().color(msg)));
        messageCooldowns.stamp(p.getUniqueId(), TimeUnit.SECONDS.toMillis(5));
    }

    private Player resolveAttacker(Entity damager) {
        DamageSources.Attribution attribution = DamageSources.resolve(damager);
        return attribution == null ? null : attribution.online();
    }

    public boolean isHostileMob(Entity entity) {
        if (entity == null) {
            return false;
        }

        return entity instanceof Monster
                || entity instanceof Slime
                || entity instanceof Phantom
                || EXPLICIT_HOSTILE_TYPES.contains(entity.getType().name());
    }

    private void removeHostileMob(Entity entity) {
        if (entity == null || !entity.isValid()) {
            return;
        }

        Safe.run(() -> {
            if (plugin.cfg().raw().getBoolean("mob_barrier.remove_particles", true)) {
                Particle particle = CompatParticle.match("SMOKE_NORMAL");
                if (particle != null) {
                    int count = plugin.cfg().raw().getBoolean("mob_barrier.low_particle_mode", true) ? 2 : 5;
                    entity.getWorld().spawnParticle(
                            particle,
                            entity.getLocation().add(0, 1, 0),
                            count,
                            0.1, 0.1, 0.1,
                            0.05
                    );
                }
            }
            entity.remove();
        }, "ProtectionManager.removeHostileMob");
    }

    public void queueProtectedHostileRemoval(Entity entity) {
        if (entity == null || !entity.isValid() || !isHostileMob(entity)) {
            return;
        }

        UUID entityId = entity.getUniqueId();
        long now = System.currentTimeMillis();
        long graceSeconds = Math.max(0L,
                plugin.cfg().raw().getLong("mob_barrier.despawn_grace_seconds", 5L));
        long removalAt = now + TimeUnit.SECONDS.toMillis(graceSeconds);
        AtomicBoolean scheduled = new AtomicBoolean(false);
        pendingMobRemovals.compute(entityId, (ignored, existingRemoval) -> {
            if (existingRemoval != null && existingRemoval > now) {
                return existingRemoval;
            }
            scheduled.set(true);
            return removalAt;
        });
        if (!scheduled.get()) {
            return;
        }

        if (graceSeconds == 0L) {
            pendingMobRemovals.remove(entityId, removalAt);
            removeHostileMob(entity);
            return;
        }

        plugin.runEntityLater(entity, () -> {
            if (!pendingMobRemovals.remove(entityId, removalAt)) {
                return;
            }
            if (!entity.isValid() || !isHostileMob(entity)) {
                return;
            }

            Plot current = plugin.store().getPlotAt(entity.getLocation());
            if (isMobProtectionEnabled(current)) {
                removeHostileMob(entity);
            }
        }, graceSeconds * 20L);
    }

    public void pruneExpiredMobRemovalTickets() {
        long cutoff = System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(1L);
        pendingMobRemovals.entrySet().removeIf(entry -> entry.getValue() < cutoff);
    }

    public boolean isSamePlot(Plot first, Plot second) {
        return first != null
                && second != null
                && first.getPlotId() != null
                && first.getPlotId().equals(second.getPlotId());
    }

    private void purgePlotHostilesForPlayer(Player player, Plot plot) {
        if (player == null || plot == null) {
            return;
        }

        long intervalSeconds = Math.max(1L, plugin.cfg().raw().getLong("mob_barrier.player_cleanup_interval_seconds", 2L));
        if (mobCleanupCooldowns.isCooling(player.getUniqueId())) {
            return;
        }

        mobCleanupCooldowns.stamp(player.getUniqueId(), TimeUnit.SECONDS.toMillis(intervalSeconds));
        purgePlotHostiles(plot);
    }

    private void purgePlotHostiles(Plot plot) {
        if (plot == null) {
            return;
        }

        org.bukkit.World world = Bukkit.getWorld(plot.getWorld());
        if (world == null) {
            return;
        }

        int minChunkX = Math.min(plot.getX1(), plot.getX2()) >> 4;
        int minChunkZ = Math.min(plot.getZ1(), plot.getZ2()) >> 4;
        int maxChunkX = Math.max(plot.getX1(), plot.getX2()) >> 4;
        int maxChunkZ = Math.max(plot.getZ1(), plot.getZ2()) >> 4;

        for (int cx = minChunkX; cx <= maxChunkX; cx++) {
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                if (!world.isChunkLoaded(cx, cz)) {
                    continue;
                }
                final int fcx = cx;
                final int fcz = cz;
                Location chunkAnchor = new Location(world, (cx << 4) + 8, 64, (cz << 4) + 8);
                // A plot may straddle Folia regions: scan each chunk on the thread that owns it.
                if (TeleportUtil.regionOwns(chunkAnchor)) {
                    purgeChunkHostiles(world, plot, fcx, fcz);
                } else {
                    plugin.runAt(chunkAnchor, () -> purgeChunkHostiles(world, plot, fcx, fcz));
                }
            }
        }
    }

    private void purgeChunkHostiles(org.bukkit.World world, Plot plot, int cx, int cz) {
        if (!world.isChunkLoaded(cx, cz)) {
            return;
        }
        for (Entity entity : world.getChunkAt(cx, cz).getEntities()) {
            if (!isHostileMob(entity)) {
                continue;
            }
            if (!plot.isInside(entity.getLocation())) {
                continue;
            }
            queueProtectedHostileRemoval(entity);
        }
    }

    // --------------------------------------------------
    // SPLASH & LINGERING POTIONS (pvp / animals wards)
    // --------------------------------------------------

    /**
     * Potion effect categories that can be weaponized against victims inside a claim.
     * Lazily initialized: PotionEffectType's class-init touches Bukkit.getRegistry(),
     * which is unavailable during unit tests and plugin bootstrap.
     */
    private static volatile Set<PotionEffectType> HARMFUL_POTION_TYPES;

    private static Set<PotionEffectType> harmfulPotionTypes() {
        Set<PotionEffectType> set = HARMFUL_POTION_TYPES;
        if (set == null) {
            set = Set.of(
                    PotionEffectType.HARM, PotionEffectType.POISON, PotionEffectType.WEAKNESS,
                    PotionEffectType.SLOW, PotionEffectType.SLOW_DIGGING, PotionEffectType.CONFUSION,
                    PotionEffectType.BLINDNESS, PotionEffectType.HUNGER, PotionEffectType.WITHER,
                    PotionEffectType.BAD_OMEN, PotionEffectType.UNLUCK, PotionEffectType.DARKNESS);
            HARMFUL_POTION_TYPES = set;
        }
        return set;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPotionSplash(PotionSplashEvent e) {
        if (!isHarmfulPotion(e.getPotion())) return;
        filterSplashVictims(e.getAffectedEntities(), e.getPotion().getShooter());
    }

    /**
     * Paper 1.20.4's lingering splash extends {@code ProjectileHitEvent} and has no
     * affected-entity list. Victims are filtered when the cloud applies
     * ({@link #onLingeringCloudApply}) through {@link PvpRules}. This handler only
     * makes sure the cloud remembers the thrower so that filter can attribute them.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onLingeringSplash(LingeringPotionSplashEvent e) {
        if (!(e.getEntity() instanceof ThrownPotion potion) || !isHarmfulPotion(potion)) return;
        AreaEffectCloud cloud = e.getAreaEffectCloud();
        if (cloud != null && cloud.getSource() == null && potion.getShooter() != null) {
            cloud.setSource(potion.getShooter());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onLingeringCloudApply(AreaEffectCloudApplyEvent e) {
        if (!isHarmfulPotion(e.getEntity())) return;
        filterSplashVictims(e.getAffectedEntities(), e.getEntity().getSource());
    }

    private boolean isHarmfulPotion(ThrownPotion potion) {
        ItemStack item = potion.getItem();
        return item != null && item.getItemMeta() instanceof PotionMeta meta && isHarmfulPotion(meta);
    }

    private boolean isHarmfulPotion(PotionMeta meta) {
        PotionType base = Compat.basePotionType(meta);
        if (base != null) {
            for (PotionEffect fx : base.getPotionEffects()) {
                if (harmfulPotionTypes().contains(fx.getType())) return true;
            }
        }
        if (meta.hasCustomEffects()) {
            for (PotionEffect fx : meta.getCustomEffects()) {
                if (harmfulPotionTypes().contains(fx.getType())) return true;
            }
        }
        return false;
    }

    private boolean isHarmfulPotion(AreaEffectCloud cloud) {
        PotionType base = Compat.basePotionType(cloud);
        if (base != null) {
            for (PotionEffect fx : base.getPotionEffects()) {
                if (harmfulPotionTypes().contains(fx.getType())) return true;
            }
        }
        for (PotionEffect fx : cloud.getCustomEffects()) {
            if (harmfulPotionTypes().contains(fx.getType())) return true;
        }
        return false;
    }

    /**
     * Harmful splash/lingering effects bypass the damage-event path, so victim filtering happens
     * here instead: protected players shed hostile effects under the pvp ward, protected animals
     * under the animals ward, unless the thrower could legitimately fight there.
     */
    private void filterSplashVictims(java.util.Collection<LivingEntity> affected, ProjectileSource shooter) {
        if (affected == null || affected.isEmpty()) return;
        Player shooterPlayer = shooter instanceof Player p ? p : null;
        affected.removeIf(target -> {
            if (shooterPlayer != null && target.getUniqueId().equals(shooterPlayer.getUniqueId())) {
                return false; // a player's own splash may still hit them
            }
            if (target instanceof Player victim) {
                // Staff bypass is a splash exemption. Melee still uses isAdmin only.
                if (shooterPlayer != null && plugin.isBypassing(shooterPlayer)) return false;
                DamageSources.Attribution attribution = shooter instanceof Entity entity
                        ? DamageSources.resolve(entity) : null;
                if (attribution == null) {
                    return protectedClaim(victim.getLocation());
                }
                return pvpDenied(attribution, victim, victim.getLocation());
            }

            Plot plot = plugin.store().getPlotAt(target.getLocation());
            if (plot == null) return false;
            if (isProtectedAnimalTarget(target)) {
                if (!isProtectionActive(plot, "animals", true)) return false;
                if (shooterPlayer == null) return true;
                if (plugin.isAdmin(shooterPlayer) || plugin.isBypassing(shooterPlayer)) return false;
                return !plot.canInteractAt(shooterPlayer, target.getLocation(), plugin, "ANIMALS");
            }
            return false;
        });
    }

    // --------------------------------------------------
    // ENTITY PLACEMENT (boats, minecarts, end crystals)
    // --------------------------------------------------

    /**
     * Vehicles and end crystals placed inside a claim are not block placements, so they bypass
     * the build check entirely without this handler. Players need build permission; source-less
     * placements (dispensers, plugins) are treated as cross-claim griefing.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityPlace(EntityPlaceEvent e) {
        Location loc = e.getEntity().getLocation();
        Plot plot = plugin.store().getPlotAt(loc);
        if (plot == null) return;

        Player player = e.getPlayer();
        if (player == null) {
            if (isProtectionActive(plot, "mob-griefing", true)) {
                e.setCancelled(true);
            }
            return;
        }
        if (plugin.isAdmin(player) || plugin.isBypassing(player)) return;
        if (shouldYieldToExternalProtection(loc, player, HookAction.BLOCK_PLACE)) return;

        if (!plot.canBuildAt(player, loc, plugin, "BLOCK_PLACE")) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, player, plot, "BLOCK_PLACE", "cannot_place");
            plugin.effects().playError(player);
        }
    }

    // --------------------------------------------------
    // ANIMAL HANDLING (leash / breed — animals ward)
    // --------------------------------------------------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerLeash(PlayerLeashEntityEvent e) {
        Player p = e.getPlayer();
        if (plugin.isAdmin(p) || plugin.isBypassing(p)) return;
        Location loc = e.getEntity().getLocation();
        Plot plot = plugin.store().getPlotAt(loc);
        if (plot == null) return;
        if (shouldYieldToExternalProtection(loc, p, HookAction.ANIMAL_INTERACT)) return;

        if (isProtectionActive(plot, "animals", true)
                && !plot.canInteractAt(p, loc, plugin, "ANIMALS")) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, p, plot, "ANIMALS", "cannot_interact");
            plugin.effects().playEffect("animals", "deny", p, loc);
        }
    }

    /** Shearing sheep, mooshrooms, and snow golems inside claims rides the animals ward. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerShear(PlayerShearEntityEvent e) {
        Player p = e.getPlayer();
        if (plugin.isAdmin(p) || plugin.isBypassing(p)) return;
        Location loc = e.getEntity().getLocation();
        Plot plot = plugin.store().getPlotAt(loc);
        if (plot == null) return;
        if (shouldYieldToExternalProtection(loc, p, HookAction.ANIMAL_INTERACT)) return;

        if (isProtectionActive(plot, "animals", true)
                && !plot.canInteractAt(p, loc, plugin, "ANIMALS")) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, p, plot, "ANIMALS", "cannot_interact");
            plugin.effects().playEffect("animals", "deny", p, loc);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityBreed(EntityBreedEvent e) {
        // Only player-triggered breeding is gated; villager/natural breeding keeps working.
        if (!(e.getBreeder() instanceof Player p)) return;
        if (plugin.isAdmin(p) || plugin.isBypassing(p)) return;
        Location loc = e.getEntity().getLocation();
        Plot plot = plugin.store().getPlotAt(loc);
        if (plot == null) return;
        if (shouldYieldToExternalProtection(loc, p, HookAction.ANIMAL_INTERACT)) return;

        if (isProtectionActive(plot, "animals", true)
                && !plot.canInteractAt(p, loc, plugin, "ANIMALS")) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, p, plot, "ANIMALS", "cannot_interact");
            plugin.effects().playEffect("animals", "deny", p, loc);
        }
    }

    // --------------------------------------------------
    // LECTERN BOOK THEFT (containers ward)
    // --------------------------------------------------

    /**
     * A player carrying Bad Omen into a mob-protected claim must not start a raid there —
     * raid spawns are already cancelled by the spawn ward, but the raid itself (bar, bells,
     * wave bookkeeping) should never trigger inside a claim the carrier can't build in.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onRaidTrigger(RaidTriggerEvent e) {
        Player p = e.getPlayer();
        if (p == null || plugin.isAdmin(p) || plugin.isBypassing(p)) return;

        Plot plot = plugin.store().getPlotAt(e.getRaid().getLocation());
        if (plot == null) return;
        if (!isProtectionActive(plot, "mobs", true)) return;
        if (!plot.canBuildAt(p, e.getRaid().getLocation(), plugin, "MOBS")) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, p, plot, "MOBS", "cannot_interact");
            plugin.effects().playEffect("mobs", "deny", p, e.getRaid().getLocation());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onLecternTakeBook(PlayerTakeLecternBookEvent e) {
        Player p = e.getPlayer();
        if (plugin.isAdmin(p) || plugin.isBypassing(p)) return;
        Location loc = e.getLectern().getLocation();
        Plot plot = plugin.store().getPlotAt(loc);
        if (plot == null) return;
        if (shouldYieldToExternalProtection(loc, p, HookAction.CONTAINER_INTERACT)) return;

        if (isProtectionActive(plot, "containers", true)
                && !plot.canInteractAt(p, loc, plugin, "CONTAINERS")) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, p, plot, "CONTAINERS", "cannot_interact");
            plugin.effects().playEffect("containers", "deny", p, loc);
        }
    }

    // --------------------------------------------------
    // INTERACTABLES (cake, bells, jukeboxes, etc.)
    // --------------------------------------------------

    /**
     * Non-container blocks that can still be consumed or triggered by visitors: cake slices,
     * bells, jukebox discs, note-block tuning, candles, flower pots, composters, cauldrons,
     * decorated pots, chiseled bookshelves, campfires, beehives, dragon eggs. Doors, redstone
     * controls, and real containers are already covered by their own wards.
     */
    private boolean isInteractableDecoration(Material type) {
        String name = type.name();
        return type == Material.CAKE
                || type == Material.BELL
                || type == Material.JUKEBOX
                || type == Material.NOTE_BLOCK
                || type == Material.COMPOSTER
                || type == Material.LECTERN
                || type == Material.CHISELED_BOOKSHELF
                || type == Material.CAMPFIRE
                || type == Material.SOUL_CAMPFIRE
                || type == Material.BEE_NEST
                || type == Material.BEEHIVE
                || type == Material.DECORATED_POT
                || type == Material.FLOWER_POT
                || type == Material.DRAGON_EGG
                || name.endsWith("_CAULDRON")
                || name.startsWith("POTTED_")
                || name.endsWith("_CANDLE")
                || name.endsWith("_CANDLE_CAKE")
                // All standing/wall/hanging sign variants end in SIGN — right-clicking an
                // unwaxed sign opens the text editor, so they belong under interactables.
                || name.endsWith("SIGN")
                // Beds set the visitor's spawn inside the claim (and explode in the
                // Nether/End); anchors charge with glowstone (and explode in the
                // Overworld). Both change owner state without firing BlockBreakEvent.
                || isRespawnPoint(type);
    }

    /**
     * Beds (all 16 colors end in {@code _BED} — a name check avoids the registry-backed
     * {@code Tag.BEDS}, which is unavailable before registries load) and respawn anchors:
     * blocks that let a stranger embed a respawn point inside the claim.
     */
    private static boolean isRespawnPoint(Material type) {
        return type == Material.RESPAWN_ANCHOR || type.name().endsWith("_BED");
    }

    /**
     * Crops harvested by right-click — berries reset the bush age and cave vines drop
     * their fruit without firing BlockBreakEvent, so the farm ward never saw them.
     */
    private static boolean isHarvestable(Material type) {
        return type == Material.SWEET_BERRY_BUSH
                || type == Material.CAVE_VINES
                || type == Material.CAVE_VINES_PLANT;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteractablesInteract(PlayerInteractEvent e) {
        if (e.getClickedBlock() == null) return;
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Material type = e.getClickedBlock().getType();
        if (!isInteractableDecoration(type)) return;

        Player p = e.getPlayer();
        if (plugin.isAdmin(p)) return;

        Plot plot = plugin.store().getPlotAt(e.getClickedBlock().getLocation());
        if (plot == null) return;

        if (shouldYieldToExternalProtection(e.getClickedBlock().getLocation(), p, HookAction.REDSTONE_INTERACT)) {
            return;
        }

        // Respawn blocks embed a spawn point inside the claim — plain INTERACT
        // (which the visitor role holds by default) is not enough trust; they
        // require the same interior tier as containers.
        boolean respawnBlock = isRespawnPoint(type);
        String permission = respawnBlock ? "CONTAINERS" : "INTERACTABLES";
        boolean allowed = respawnBlock
                ? plot.canInteractAt(p, e.getClickedBlock().getLocation(), plugin, permission)
                : plot.canUseWard(p, e.getClickedBlock().getLocation(), plugin, permission);
        if (isProtectionActive(plot, "interactables", true) && !allowed) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, p, plot, permission, "cannot_interact");
            plugin.effects().playEffect("redstone", "deny", p, e.getClickedBlock().getLocation());
        }
    }

    /**
     * Right-click harvests (sweet/glow berries, sheared pumpkins) change or consume
     * the crop without firing BlockBreakEvent, so they bypassed the farm ward.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCropHarvestInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Block clicked = e.getClickedBlock();
        if (clicked == null) return;
        Material type = clicked.getType();
        boolean shears = e.getItem() != null && e.getItem().getType() == Material.SHEARS;
        if (!isHarvestable(type) && !(type == Material.PUMPKIN && shears)) return;

        Player p = e.getPlayer();
        if (plugin.isAdmin(p)) return;
        Location loc = clicked.getLocation();
        Plot plot = plugin.store().getPlotAt(loc);
        if (plot == null) return;
        if (shouldYieldToExternalProtection(loc, p, HookAction.BLOCK_BREAK)) return;

        if (isProtectionActive(plot, "farm", true)
                && !plot.canInteractAt(p, loc, plugin, "FARM")) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, p, plot, "FARM", "cannot_interact");
            plugin.effects().playEffect("farm", "deny", p, loc);
        }
    }

    /**
     * Defense in depth behind {@link #onCropHarvestInteract}: Paper fires this event
     * when the harvest actually completes, so a bypassing interaction cannot slip
     * through even if the click itself was not cancelled.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCropHarvest(PlayerHarvestBlockEvent e) {
        Block block = e.getHarvestedBlock();
        if (block == null || !isHarvestable(block.getType())) return;

        Player p = e.getPlayer();
        if (plugin.isAdmin(p)) return;
        Location loc = block.getLocation();
        Plot plot = plugin.store().getPlotAt(loc);
        if (plot == null) return;
        if (shouldYieldToExternalProtection(loc, p, HookAction.BLOCK_BREAK)) return;

        if (isProtectionActive(plot, "farm", true)
                && !plot.canInteractAt(p, loc, plugin, "FARM")) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, p, plot, "FARM", "cannot_interact");
            plugin.effects().playEffect("farm", "deny", p, loc);
        }
    }

    /**
     * Defense in depth behind the interactables interact check: the event fires when the
     * sign's text is actually applied (also on placement write), so edits can't slip
     * through even if the editor somehow opened.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSignEdit(SignChangeEvent e) {
        Player p = e.getPlayer();
        if (plugin.isAdmin(p)) return;

        Plot plot = plugin.store().getPlotAt(e.getBlock().getLocation());
        if (plot == null) return;

        if (shouldYieldToExternalProtection(e.getBlock().getLocation(), p, HookAction.REDSTONE_INTERACT)) {
            return;
        }

        if (isProtectionActive(plot, "interactables", true)
                && !plot.canUseWard(p, e.getBlock().getLocation(), plugin, "INTERACTABLES")) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, p, plot, "INTERACTABLES", "cannot_interact");
            plugin.effects().playEffect("redstone", "deny", p, e.getBlock().getLocation());
        }
    }

    /**
     * Scooping a fish/axolotl/tadpole into a bucket fires neither an interact nor a damage
     * event — it's its own event — so it bypassed the animals ward and allowed pet theft.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketScoopEntity(PlayerBucketEntityEvent e) {
        Entity target = e.getEntity();
        Player p = e.getPlayer();
        if (plugin.isAdmin(p)) return;

        Plot plot = plugin.store().getPlotAt(target.getLocation());
        if (plot == null) return;

        if (shouldYieldToExternalProtection(target.getLocation(), p, HookAction.ANIMAL_INTERACT)) {
            return;
        }

        Boolean animalsOverride = plot.resolveRoleFlagOverride(p.getUniqueId(), "animals");
        if (animalsOverride != null) {
            if (!animalsOverride) {
                e.setCancelled(true);
                plugin.effects().playEffect("animals", "deny", p, target.getLocation());
            }
            return;
        }
        if (isProtectionActive(plot, "animals", true)
                && !plot.hasPermission(p.getUniqueId(), "ANIMALS", plugin)) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, p, plot, "ANIMALS", "cannot_interact");
            plugin.effects().playEffect("animals", "deny", p, target.getLocation());
        }
    }
}
