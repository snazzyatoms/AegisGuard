package com.aegisguard.scheduler;

import com.aegisguard.AegisGuard;
import com.aegisguard.util.Log;
import com.aegisguard.util.Safe;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.scheduler.BukkitTask;

import java.lang.reflect.Method;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Single scheduling boundary for Bukkit/Paper/Purpur and Folia.
 *
 * <p>Callers select the ownership domain of their work instead of selecting a server scheduler
 * directly. Scheduling failures are reported as values so recovery workflows can fail closed.</p>
 *
 * <p>Folia's threaded-regions API is reached exclusively through {@link FoliaBridge}, which
 * binds the scheduler objects and entity schedulers reflectively. No
 * {@code io.papermc.paper.threadedregions} type appears in this class, so the artifact stays
 * compilable against the Spigot API while still dispatching on the regionized schedulers at
 * runtime on Folia.</p>
 */
public final class AegisScheduler {

    public enum DispatchResult {
        ACCEPTED,
        REJECTED_SHUTDOWN,
        REJECTED_INVALID_TARGET,
        REJECTED_RETIRED_ENTITY,
        FAILED;

        public boolean accepted() {
            return this == ACCEPTED;
        }
    }

    private final AegisGuard plugin;
    private final Log log;
    private final boolean folia;
    private final FoliaBridge foliaBridge;
    private final AtomicBoolean accepting = new AtomicBoolean(true);

    public AegisScheduler(AegisGuard plugin, boolean folia) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.log = Log.of(plugin, "Scheduler");
        this.folia = folia;
        this.foliaBridge = folia ? FoliaBridge.open() : null;
    }

    public boolean isFolia() {
        return folia;
    }

    public boolean isAccepting() {
        return accepting.get();
    }

    public DispatchResult runGlobal(Runnable task) {
        if (!canAccept(task)) return rejectedFor(task);
        try {
            if (folia) requireBridge().runGlobal(plugin, ignored -> runGuarded("global", task));
            else Bukkit.getScheduler().runTask(plugin, () -> runGuarded("main", task));
            return DispatchResult.ACCEPTED;
        } catch (Exception | LinkageError error) {
            return scheduleFailed("global", error);
        }
    }

    public DispatchResult runEntity(Entity entity, Runnable task, Runnable retired) {
        if (!canAccept(task)) return rejectedFor(task);
        if (entity == null) return DispatchResult.REJECTED_INVALID_TARGET;
        try {
            if (!folia) {
                Bukkit.getScheduler().runTask(plugin, () -> runGuarded("entity-main", task));
                return DispatchResult.ACCEPTED;
            }
            Object accepted = requireBridge().runEntity(
                    entity,
                    plugin,
                    ignored -> runGuarded("entity", task),
                    () -> runGuarded("retired-entity", retired));
            return accepted == null ? DispatchResult.REJECTED_RETIRED_ENTITY : DispatchResult.ACCEPTED;
        } catch (Exception | LinkageError error) {
            return scheduleFailed("entity", error);
        }
    }

    public DispatchResult runAt(Location location, Runnable task) {
        if (!canAccept(task)) return rejectedFor(task);
        if (location == null || location.getWorld() == null) return DispatchResult.REJECTED_INVALID_TARGET;
        Location target = location.clone();
        try {
            if (folia) requireBridge().runRegion(plugin, target, ignored -> runGuarded("region", task));
            else Bukkit.getScheduler().runTask(plugin, () -> runGuarded("main-region", task));
            return DispatchResult.ACCEPTED;
        } catch (Exception | LinkageError error) {
            return scheduleFailed("region", error);
        }
    }

    public DispatchResult runAsync(Runnable task) {
        if (!canAccept(task)) return rejectedFor(task);
        try {
            if (folia) requireBridge().runAsyncNow(plugin, ignored -> runGuarded("async", task));
            else Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> runGuarded("async", task));
            return DispatchResult.ACCEPTED;
        } catch (Exception | LinkageError error) {
            return scheduleFailed("async", error);
        }
    }

    public Object runGlobalRepeating(Runnable task, long initialDelayTicks, long periodTicks) {
        if (!canAccept(task)) return null;
        long delay = Math.max(1L, initialDelayTicks);
        long period = Math.max(1L, periodTicks);
        try {
            if (folia) {
                return requireBridge().runGlobalFixedRate(
                        plugin, ignored -> runGuarded("global-repeat", task), delay, period);
            }
            return Bukkit.getScheduler().runTaskTimer(
                    plugin, () -> runGuarded("main-repeat", task), delay, period);
        } catch (Exception | LinkageError error) {
            scheduleFailed("global-repeat", error);
            return null;
        }
    }

    public Object runAsyncRepeating(Runnable task, long initialDelaySeconds, long periodSeconds) {
        if (!canAccept(task)) return null;
        long delay = Math.max(1L, initialDelaySeconds);
        long period = Math.max(1L, periodSeconds);
        try {
            if (folia) {
                return requireBridge().runAsyncFixedRate(
                        plugin, ignored -> runGuarded("async-repeat", task),
                        delay, period, TimeUnit.SECONDS);
            }
            return Bukkit.getScheduler().runTaskTimerAsynchronously(
                    plugin, () -> runGuarded("async-repeat", task), delay * 20L, period * 20L);
        } catch (Exception | LinkageError error) {
            scheduleFailed("async-repeat", error);
            return null;
        }
    }

    public Object runEntityRepeating(Entity entity, Runnable task, Runnable retired,
                                     long initialDelayTicks, long periodTicks) {
        if (!canAccept(task) || entity == null) return null;
        long delay = Math.max(1L, initialDelayTicks);
        long period = Math.max(1L, periodTicks);
        try {
            if (folia) {
                return requireBridge().runEntityFixedRate(
                        entity,
                        plugin, ignored -> runGuarded("entity-repeat", task),
                        () -> runGuarded("retired-entity-repeat", retired), delay, period);
            }
            return Bukkit.getScheduler().runTaskTimer(
                    plugin, () -> runGuarded("entity-main-repeat", task), delay, period);
        } catch (Exception | LinkageError error) {
            scheduleFailed("entity-repeat", error);
            return null;
        }
    }

    public DispatchResult runEntityLater(Entity entity, Runnable task, Runnable retired, long delayTicks) {
        if (!canAccept(task)) return rejectedFor(task);
        if (entity == null) return DispatchResult.REJECTED_INVALID_TARGET;
        long delay = Math.max(1L, delayTicks);
        try {
            if (folia) {
                Object accepted = requireBridge().runEntityDelayed(
                        entity,
                        plugin, ignored -> runGuarded("entity-delayed", task),
                        () -> runGuarded("retired-entity-delayed", retired), delay);
                return accepted == null ? DispatchResult.REJECTED_RETIRED_ENTITY : DispatchResult.ACCEPTED;
            }
            Bukkit.getScheduler().runTaskLater(plugin, () -> runGuarded("entity-main-delayed", task), delay);
            return DispatchResult.ACCEPTED;
        } catch (Exception | LinkageError error) {
            return scheduleFailed("entity-delayed", error);
        }
    }

    public DispatchResult runGlobalLater(Runnable task, long delayTicks) {
        if (!canAccept(task)) return rejectedFor(task);
        long delay = Math.max(1L, delayTicks);
        try {
            if (folia) requireBridge().runGlobalDelayed(
                    plugin, ignored -> runGuarded("global-delayed", task), delay);
            else Bukkit.getScheduler().runTaskLater(plugin, () -> runGuarded("main-delayed", task), delay);
            return DispatchResult.ACCEPTED;
        } catch (Exception | LinkageError error) {
            return scheduleFailed("global-delayed", error);
        }
    }

    /** Verify ownership only from inside the dispatched task. */
    public boolean owns(Location location) {
        if (location == null || location.getWorld() == null) return false;
        if (!folia) return true;
        try {
            return requireBridge().isOwnedByCurrentRegion(location);
        } catch (Exception | LinkageError error) {
            log.fine("log_scheduler_owns_failed", "Could not verify region ownership", error);
            return false;
        }
    }

    public void cancel(Object task) {
        if (task == null) return;
        try {
            if (task instanceof BukkitTask bukkitTask) {
                bukkitTask.cancel();
            } else {
                Method cancel = task.getClass().getMethod("cancel");
                cancel.invoke(task);
            }
        } catch (Exception | LinkageError error) {
            log.fine("log_scheduler_cancel_failed", "Could not cancel scheduled task", error);
        }
    }

    /** Reject new work and cancel scheduler-owned tasks during plugin shutdown. */
    public void shutdown() {
        if (!accepting.compareAndSet(true, false)) return;
        try {
            Bukkit.getScheduler().cancelTasks(plugin);
        } catch (Exception | LinkageError e) {
            Safe.note("AegisScheduler.shutdownBukkit", e);
        }
        if (foliaBridge != null) {
            try {
                foliaBridge.cancelTasks(plugin);
            } catch (Exception | LinkageError e) {
                Safe.note("AegisScheduler.shutdownFolia", e);
            }
        }
    }

    private FoliaBridge requireBridge() throws ReflectiveOperationException {
        if (foliaBridge == null) {
            throw new ReflectiveOperationException("Folia scheduler API is unavailable");
        }
        return foliaBridge;
    }

    private boolean canAccept(Runnable task) {
        return task != null && accepting.get();
    }

    private DispatchResult rejectedFor(Runnable task) {
        return task == null ? DispatchResult.REJECTED_INVALID_TARGET : DispatchResult.REJECTED_SHUTDOWN;
    }

    private DispatchResult scheduleFailed(String domain, Throwable error) {
        log.warn("log_scheduler_schedule_failed", "Failed to schedule {DOMAIN} work", error, "DOMAIN", domain);
        return DispatchResult.FAILED;
    }

    private void runGuarded(String domain, Runnable task) {
        if (task == null || !accepting.get()) return;
        try {
            task.run();
        } catch (Exception | LinkageError error) {
            log.severe("log_scheduler_task_error", "Uncaught error in {DOMAIN} task", error, "DOMAIN", domain);
        }
    }
}
