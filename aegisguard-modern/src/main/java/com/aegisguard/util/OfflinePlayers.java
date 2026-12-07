package com.aegisguard.util;

import com.aegisguard.AegisGuard;
import com.aegisguard.util.Safe;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.function.Consumer;

/**
 * OfflinePlayers
 *
 * Folia/region-thread safe resolution of players by name.
 *
 * {@code Bukkit.getOfflinePlayer(String)} can issue a blocking web request for
 * names the server has never seen, freezing the ticking thread that calls it.
 * Resolution here is cache-first ({@code getPlayerExact}, then Paper's
 * {@code getOfflinePlayerIfCached} / the legacy fallback), and only an
 * uncached name goes through a single async lookup before the callback resumes
 * on the sender's owning thread — so command and GUI code keeps its previous
 * semantics without ever blocking a tick.
 */
public final class OfflinePlayers {

    private OfflinePlayers() {}

    /**
     * Resolves {@code name} to an {@link OfflinePlayer} and invokes {@code onResolved}
     * on the sender's entity thread (player) or the global region thread (console).
     * Cached names resolve inline; uncached names hop through one async lookup.
     */
    public static void resolve(AegisGuard plugin, CommandSender sender, String name,
                               Consumer<OfflinePlayer> onResolved) {
        OfflinePlayer cached = cached(name);
        if (cached != null) {
            onResolved.accept(cached);
            return;
        }
        plugin.scheduler().runAsync(() -> {
            OfflinePlayer target;
            try {
                target = Bukkit.getOfflinePlayer(name); // off-thread: safe to hit the profile lookup
            } catch (Exception t) {
                target = null;
            }
            OfflinePlayer resolved = target;
            resume(plugin, sender, () -> onResolved.accept(resolved));
        });
    }

    /**
     * Cache-only lookup — never blocks. Returns the online player, or the
     * cached offline profile if the server has seen this name before, else null.
     */
    public static OfflinePlayer cached(String name) {
        if (name == null || name.isBlank()) return null;
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) return online;
        try {
            return Bukkit.getOfflinePlayerIfCached(name); // Paper — never does I/O
        } catch (Exception | LinkageError e) {
            Safe.note("OfflinePlayers.cached", e);
            // Spigot lacks getOfflinePlayerIfCached — the blocking lookup is our
            // only option off-thread, so report "not cached" here.
            return null;
        }
    }

    private static void resume(AegisGuard plugin, CommandSender sender, Runnable task) {
        if (sender instanceof Player p) {
            plugin.scheduler().runEntity(p, task, null);
        } else {
            plugin.scheduler().runGlobal(task);
        }
    }
}
