package com.aegisguard.util;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.command.CommandMap;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionType;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Compatibility helpers for API surfaces that differ between Spigot and Paper.
 *
 * <p>The plugin compiles against the Spigot API so the same artifact runs everywhere;
 * each helper here reaches a Paper-only method reflectively and falls back to the Spigot
 * equivalent (or a documented neutral answer) when the method does not exist. Nothing in
 * this class may reference a Paper type in a signature.</p>
 */
public final class Compat {

    private Compat() {}

    /**
     * Returns the server's {@link CommandMap}. Paper exposes it on {@link Server}; on
     * Spigot it lives on the CraftServer implementation, so it is resolved reflectively.
     * Returns {@code null} when unavailable.
     */
    public static CommandMap commandMap(Server server) {
        if (server == null) return null;
        try {
            Object map = server.getClass().getMethod("getCommandMap").invoke(server);
            return map instanceof CommandMap commandMap ? commandMap : null;
        } catch (Exception | LinkageError e) {
            Safe.note("Compat.commandMap", e);
            return null;
        }
    }

    /**
     * {@code CommandMap#getKnownCommands()} is only declared on the Paper interface;
     * SimpleCommandMap has the method either way, so it is invoked reflectively.
     * Returns an empty map when unavailable.
     */
    @SuppressWarnings("unchecked")
    public static java.util.Map<String, org.bukkit.command.Command> knownCommands(CommandMap map) {
        if (map == null) return new java.util.HashMap<>();
        try {
            Object known = map.getClass().getMethod("getKnownCommands").invoke(map);
            if (known instanceof java.util.Map) {
                return (java.util.Map<String, org.bukkit.command.Command>) known;
            }
        } catch (Exception | LinkageError e) {
            Safe.note("Compat.knownCommands", e);
        }
        return java.util.Map.of();
    }

    /**
     * {@code FallingBlock#getOrigin()} is Paper API. Returns {@code null} on Spigot —
     * the spawn point is unknowable there and callers treat it as border-crossing.
     */
    public static Location fallingOrigin(org.bukkit.entity.FallingBlock falling) {
        if (falling == null) return null;
        try {
            Object origin = falling.getClass().getMethod("getOrigin").invoke(falling);
            return origin instanceof Location location ? location : null;
        } catch (Exception | LinkageError e) {
            return null;
        }
    }

    /**
     * The player's client locale. Paper exposes {@code Player#locale()} returning a
     * {@link Locale}; Spigot only has {@code getLocale()} returning a language tag.
     */
    public static Locale locale(Player player) {
        if (player == null) return Locale.getDefault();
        try {
            Object locale = player.getClass().getMethod("locale").invoke(player);
            if (locale instanceof Locale found) return found;
        } catch (NoSuchMethodException ignored) {
            // Spigot path below
        } catch (Exception | LinkageError e) {
            Safe.note("Compat.locale", e);
        }
        try {
            Object tag = player.getClass().getMethod("getLocale").invoke(player);
            if (tag instanceof String s && !s.isBlank()) {
                return Locale.forLanguageTag(s.replace('_', '-'));
            }
        } catch (Exception | LinkageError e) {
            Safe.note("Compat.getLocale", e);
        }
        return Locale.getDefault();
    }

    /**
     * The base {@link PotionType} of a potion item. Paper renamed the accessor to
     * {@code getBasePotionType()}; Spigot exposes {@code getBasePotionData().getType()}.
     * Returns {@code null} when neither is resolvable.
     */
    public static PotionType basePotionType(PotionMeta meta) {
        return meta == null ? null : basePotionType((Object) meta);
    }

    /**
     * The base {@link PotionType} of a lingering cloud, same accessor split as
     * {@link #basePotionType(PotionMeta)}.
     */
    public static PotionType basePotionType(AreaEffectCloud cloud) {
        return cloud == null ? null : basePotionType((Object) cloud);
    }

    private static PotionType basePotionType(Object holder) {
        try {
            Object type = holder.getClass().getMethod("getBasePotionType").invoke(holder);
            if (type instanceof PotionType potionType) return potionType;
        } catch (NoSuchMethodException ignored) {
            // Spigot path below
        } catch (Exception | LinkageError e) {
            Safe.note("Compat.basePotionType", e);
        }
        try {
            Object data = holder.getClass().getMethod("getBasePotionData").invoke(holder);
            if (data == null) return null;
            Object type = data.getClass().getMethod("getType").invoke(data);
            return type instanceof PotionType potionType ? potionType : null;
        } catch (Exception | LinkageError e) {
            Safe.note("Compat.basePotionData", e);
            return null;
        }
    }

    /**
     * {@code Entity#teleportAsync(Location)} on Paper. Never throws: when the method does
     * not exist (Spigot) or the call fails, the returned future completes exceptionally
     * so callers can keep their fallback branch.
     */
    @SuppressWarnings("unchecked")
    public static CompletableFuture<Boolean> teleportAsync(Entity entity, Location location) {
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        try {
            Object future = entity.getClass().getMethod("teleportAsync", Location.class)
                    .invoke(entity, location);
            if (future instanceof CompletableFuture) {
                return (CompletableFuture<Boolean>) future;
            }
            result.completeExceptionally(new IllegalStateException(
                    "teleportAsync returned " + (future == null ? "null" : future.getClass().getName())));
        } catch (Exception | LinkageError e) {
            result.completeExceptionally(e);
        }
        return result;
    }

    /** Whether the runtime entity type supports {@code teleportAsync(Location)}. */
    public static boolean hasTeleportAsync() {
        try {
            Entity.class.getMethod("teleportAsync", Location.class);
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    /**
     * {@code Bukkit.isOwnedByCurrentRegion(Location)} on Folia. Non-Folia servers have no
     * region ownership, so a missing method means every location is owned.
     */
    public static boolean isOwnedByCurrentRegion(Location location) {
        if (location == null || location.getWorld() == null) return false;
        try {
            Method owned = Bukkit.class.getMethod("isOwnedByCurrentRegion", Location.class);
            return Boolean.TRUE.equals(owned.invoke(null, location));
        } catch (NoSuchMethodException ignored) {
            return true;
        } catch (Exception | LinkageError e) {
            Safe.note("Compat.isOwnedByRegion", e);
            return false;
        }
    }

    /**
     * {@code Bukkit.isOwnedByCurrentRegion(Entity)} on Folia; see the
     * {@link Location} overload for the non-Folia answer.
     */
    public static boolean isOwnedByCurrentRegion(Entity entity) {
        if (entity == null) return false;
        try {
            Method owned = Bukkit.class.getMethod("isOwnedByCurrentRegion", Entity.class);
            return Boolean.TRUE.equals(owned.invoke(null, entity));
        } catch (NoSuchMethodException ignored) {
            return true;
        } catch (Exception | LinkageError e) {
            Safe.note("Compat.isOwnedByRegionEnt", e);
            return false;
        }
    }

    /**
     * {@code Bukkit.getOfflinePlayerIfCached(String)} — a Paper call that never does I/O.
     * Returns {@code null} on Spigot so callers fall back to their blocking path (or a
     * "not cached" answer) rather than risking a main-thread profile lookup.
     */
    public static OfflinePlayer offlinePlayerIfCached(String name) {
        if (name == null || name.isBlank()) return null;
        try {
            Object player = Bukkit.class.getMethod("getOfflinePlayerIfCached", String.class)
                    .invoke(null, name);
            return player instanceof OfflinePlayer offline ? offline : null;
        } catch (NoSuchMethodException ignored) {
            return null;
        } catch (Exception | LinkageError e) {
            Safe.note("Compat.offlinePlayerIfCached", e);
            return null;
        }
    }

    /**
     * {@code World#getEntity(UUID)} on Paper. On Spigot the live-entity list is scanned —
     * identical result, slightly more work, only used for rare lookups.
     */
    public static Entity entityByUuid(World world, UUID uuid) {
        if (world == null || uuid == null) return null;
        try {
            Object entity = world.getClass().getMethod("getEntity", UUID.class).invoke(world, uuid);
            return entity instanceof Entity found ? found : null;
        } catch (NoSuchMethodException ignored) {
            for (Entity entity : world.getEntities()) {
                if (uuid.equals(entity.getUniqueId())) return entity;
            }
            return null;
        } catch (Exception | LinkageError e) {
            Safe.note("Compat.entityByUuid", e);
            return null;
        }
    }

    /**
     * True when the three Folia scheduler entry points resolve — used by the arena
     * scheduler's capability probe.
     */
    public static boolean hasFoliaSchedulers() {
        try {
            return Bukkit.class.getMethod("getGlobalRegionScheduler").invoke(null) != null
                    && Bukkit.class.getMethod("getRegionScheduler").invoke(null) != null
                    && Bukkit.class.getMethod("getAsyncScheduler").invoke(null) != null;
        } catch (Exception | LinkageError e) {
            return false;
        }
    }
}
