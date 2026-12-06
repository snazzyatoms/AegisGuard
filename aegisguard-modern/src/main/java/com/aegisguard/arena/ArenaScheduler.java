package com.aegisguard.arena;

import com.aegisguard.AegisGuard;
import com.aegisguard.scheduler.AegisScheduler;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;

/**
 * Folia/Paper scheduler facade for the Arena module.
 * Arena callers must not use Bukkit's legacy scheduler API directly — route through this class.
 * <p>
 * Every method dispatches through {@link AegisScheduler} — never runs the task
 * inline. Inline execution would let an async caller (DB or schematic IO) touch
 * the Bukkit API off the main thread on Paper.
 */
public final class ArenaScheduler {

    private final AegisGuard plugin;
    private final boolean folia;
    private final boolean capabilitiesOk;

    public ArenaScheduler(AegisGuard plugin) {
        this.plugin = plugin;
        this.folia = plugin != null && plugin.isFolia();
        this.capabilitiesOk = probeCapabilities(this.folia);
    }

    public boolean isFolia() {
        return folia;
    }

    public boolean hasRequiredCapabilities() {
        return capabilitiesOk;
    }

    public String pathName() {
        return folia ? "Folia" : "Paper";
    }

    /** Entity-owned work (inventory, health, teleport, equipment, remove). */
    public void runForEntity(Entity entity, Runnable task) {
        if (task == null) return;
        AegisScheduler scheduler = scheduler();
        if (entity == null || scheduler == null) {
            runGlobal(task);
            return;
        }
        scheduler.runEntity(entity, task, null);
    }

    public void runForEntityLater(Entity entity, Runnable task, long delayTicks) {
        if (task == null) return;
        AegisScheduler scheduler = scheduler();
        if (entity == null || scheduler == null) {
            runGlobalLater(task, delayTicks);
            return;
        }
        scheduler.runEntityLater(entity, task, null, Math.max(1L, delayTicks));
    }

    /** Location/region-owned work (spawns at a point, chunk/location ops). */
    public void runAtLocation(Location location, Runnable task) {
        if (task == null) return;
        AegisScheduler scheduler = scheduler();
        if (location == null || location.getWorld() == null || scheduler == null) {
            runGlobal(task);
            return;
        }
        scheduler.runAt(location, task);
    }

    /** Non-region coordination only (maps, bookkeeping, orchestration). */
    public void runGlobal(Runnable task) {
        if (task == null) return;
        AegisScheduler scheduler = scheduler();
        if (scheduler != null) scheduler.runGlobal(task);
    }

    public void runGlobalLater(Runnable task, long delayTicks) {
        if (task == null) return;
        AegisScheduler scheduler = scheduler();
        if (scheduler != null) scheduler.runGlobalLater(task, Math.max(1L, delayTicks));
    }

    public Object runGlobalRepeating(Runnable task, long initialDelayTicks, long periodTicks) {
        AegisScheduler scheduler = scheduler();
        return scheduler == null ? null
                : scheduler.runGlobalRepeating(task, initialDelayTicks, periodTicks);
    }

    /** Persistence / pure computation. Never touch Bukkit entities from async. */
    public void runAsync(Runnable task) {
        if (task == null) return;
        AegisScheduler scheduler = scheduler();
        if (scheduler != null) scheduler.runAsync(task);
    }

    private AegisScheduler scheduler() {
        return plugin == null ? null : plugin.scheduler();
    }

    private static boolean probeCapabilities(boolean folia) {
        if (!folia) return true;
        try {
            return Bukkit.getGlobalRegionScheduler() != null
                    && Bukkit.getRegionScheduler() != null
                    && Bukkit.getAsyncScheduler() != null;
        } catch (Throwable t) {
            return false;
        }
    }
}
