package com.aegisguard.scheduler;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Reflection boundary for Folia's threaded-regions scheduler API.
 *
 * <p>The plugin ships against the Spigot API for its widest-compatible build, so the
 * {@code io.papermc.paper.threadedregions} types never appear in signatures here. Every
 * scheduler object, task handle, and {@code ScheduledTask} consumer is carried as
 * {@link Object}; {@link java.util.function.Consumer} is API-neutral and can be created
 * without naming the Paper type.</p>
 *
 * <p>An instance is only created when Folia has already been detected (the
 * {@code RegionizedServer} class exists), so every lookup in {@link #open()} resolves on
 * a real Folia server. Failure to open the bridge should fall back to fail-closed
 * scheduling rather than half-working dispatch.</p>
 */
final class FoliaBridge {

    private final Object globalScheduler;
    private final Object regionScheduler;
    private final Object asyncScheduler;

    private final Method globalRun;
    private final Method globalRunDelayed;
    private final Method globalRunAtFixedRate;
    private final Method globalCancelTasks;
    private final Method regionRun;
    private final Method asyncRunNow;
    private final Method asyncRunAtFixedRate;
    private final Method asyncCancelTasks;
    private final Method entityGetScheduler;
    private final Method entitySchedRun;
    private final Method entitySchedRunDelayed;
    private final Method entitySchedRunAtFixedRate;
    private final Method ownedByCurrentRegionLocation;
    private final Method ownedByCurrentRegionEntity;

    private FoliaBridge() throws ReflectiveOperationException {
        globalScheduler = Bukkit.class.getMethod("getGlobalRegionScheduler").invoke(null);
        regionScheduler = Bukkit.class.getMethod("getRegionScheduler").invoke(null);
        asyncScheduler = Bukkit.class.getMethod("getAsyncScheduler").invoke(null);
        if (globalScheduler == null || regionScheduler == null || asyncScheduler == null) {
            throw new ReflectiveOperationException("Folia schedulers are not present");
        }

        Class<?> globalType = Class.forName("io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler");
        Class<?> regionType = Class.forName("io.papermc.paper.threadedregions.scheduler.RegionScheduler");
        Class<?> asyncType = Class.forName("io.papermc.paper.threadedregions.scheduler.AsyncScheduler");
        Class<?> entitySchedType = Class.forName("io.papermc.paper.threadedregions.scheduler.EntityScheduler");

        globalRun = globalType.getMethod("run", Plugin.class, Consumer.class);
        globalRunDelayed = globalType.getMethod("runDelayed", Plugin.class, Consumer.class, long.class);
        globalRunAtFixedRate = globalType.getMethod("runAtFixedRate", Plugin.class, Consumer.class, long.class, long.class);
        globalCancelTasks = globalType.getMethod("cancelTasks", Plugin.class);
        regionRun = regionType.getMethod("run", Plugin.class, Location.class, Consumer.class);
        asyncRunNow = asyncType.getMethod("runNow", Plugin.class, Consumer.class);
        asyncRunAtFixedRate = asyncType.getMethod("runAtFixedRate",
                Plugin.class, Consumer.class, long.class, long.class, TimeUnit.class);
        asyncCancelTasks = asyncType.getMethod("cancelTasks", Plugin.class);

        entityGetScheduler = Entity.class.getMethod("getScheduler");
        entitySchedRun = entitySchedType.getMethod("run", Plugin.class, Consumer.class, Runnable.class);
        entitySchedRunDelayed = entitySchedType.getMethod("runDelayed",
                Plugin.class, Consumer.class, Runnable.class, long.class);
        entitySchedRunAtFixedRate = entitySchedType.getMethod("runAtFixedRate",
                Plugin.class, Consumer.class, Runnable.class, long.class, long.class);

        ownedByCurrentRegionLocation = Bukkit.class.getMethod("isOwnedByCurrentRegion", Location.class);
        ownedByCurrentRegionEntity = Bukkit.class.getMethod("isOwnedByCurrentRegion", Entity.class);
    }

    /**
     * Opens the bridge on a server where Folia was already detected. Returns {@code null}
     * when the threaded-regions API cannot be fully resolved.
     */
    static FoliaBridge open() {
        try {
            return new FoliaBridge();
        } catch (Exception | LinkageError e) {
            return null;
        }
    }

    void runGlobal(Plugin plugin, Consumer<Object> body) throws ReflectiveOperationException {
        globalRun.invoke(globalScheduler, plugin, body);
    }

    Object runGlobalDelayed(Plugin plugin, Consumer<Object> body, long delayTicks) throws ReflectiveOperationException {
        return globalRunDelayed.invoke(globalScheduler, plugin, body, delayTicks);
    }

    Object runGlobalFixedRate(Plugin plugin, Consumer<Object> body, long delayTicks, long periodTicks)
            throws ReflectiveOperationException {
        return globalRunAtFixedRate.invoke(globalScheduler, plugin, body, delayTicks, periodTicks);
    }

    void runRegion(Plugin plugin, Location location, Consumer<Object> body) throws ReflectiveOperationException {
        regionRun.invoke(regionScheduler, plugin, location, body);
    }

    void runAsyncNow(Plugin plugin, Consumer<Object> body) throws ReflectiveOperationException {
        asyncRunNow.invoke(asyncScheduler, plugin, body);
    }

    Object runAsyncFixedRate(Plugin plugin, Consumer<Object> body, long delay, long period, TimeUnit unit)
            throws ReflectiveOperationException {
        return asyncRunAtFixedRate.invoke(asyncScheduler, plugin, body, delay, period, unit);
    }

    /**
     * Schedules on an entity's region thread. Returns the accepted {@code ScheduledTask}
     * handle, or {@code null} when the entity retired before dispatch.
     */
    Object runEntity(Entity entity, Plugin plugin, Consumer<Object> body, Runnable retired)
            throws ReflectiveOperationException {
        Object scheduler = entityGetScheduler.invoke(entity);
        if (scheduler == null) return null;
        return entitySchedRun.invoke(scheduler, plugin, body, retired);
    }

    Object runEntityDelayed(Entity entity, Plugin plugin, Consumer<Object> body, Runnable retired, long delayTicks)
            throws ReflectiveOperationException {
        Object scheduler = entityGetScheduler.invoke(entity);
        if (scheduler == null) return null;
        return entitySchedRunDelayed.invoke(scheduler, plugin, body, retired, delayTicks);
    }

    Object runEntityFixedRate(Entity entity, Plugin plugin, Consumer<Object> body, Runnable retired,
                              long delayTicks, long periodTicks) throws ReflectiveOperationException {
        Object scheduler = entityGetScheduler.invoke(entity);
        if (scheduler == null) return null;
        return entitySchedRunAtFixedRate.invoke(scheduler, plugin, body, retired, delayTicks, periodTicks);
    }

    boolean isOwnedByCurrentRegion(Location location) throws ReflectiveOperationException {
        Object result = ownedByCurrentRegionLocation.invoke(null, location);
        return Boolean.TRUE.equals(result);
    }

    boolean isOwnedByCurrentRegion(Entity entity) throws ReflectiveOperationException {
        Object result = ownedByCurrentRegionEntity.invoke(null, entity);
        return Boolean.TRUE.equals(result);
    }

    void cancelTasks(Plugin plugin) throws ReflectiveOperationException {
        globalCancelTasks.invoke(globalScheduler, plugin);
        asyncCancelTasks.invoke(asyncScheduler, plugin);
    }
}
