package com.aegisguard.claimblocks;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.util.Log;
import com.aegisguard.util.Safe;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * #239 — per-player ledger of the highest ascension level whose ClaimBlock
 * bonus was already paid. Levels live on the (disposable) plot, so keying the
 * reward to the player is the only way "unclaim and re-claim" stops re-earning
 * the same bonus.
 *
 * <p>Persistence: {@code level-bonus-ledger.yml} ({@code players.<uuid>: int}).
 * Players with no ledger entry are seeded from the highest level of their
 * current plots on first check, so existing worlds do not re-pay levels a
 * plot already reached.</p>
 */
public final class LevelBonusLedger {

    private final AegisGuard plugin;
    private final Log log;
    private final File file;
    private final Map<UUID, Integer> maxRewarded = new ConcurrentHashMap<>();
    private volatile boolean dirty = false;

    public LevelBonusLedger(AegisGuard plugin) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "LevelBonus");
        this.file = new File(plugin.getDataFolder(), "level-bonus-ledger.yml");
        load();
    }

    /**
     * Highest level already rewarded (or seeded from live plots) for this
     * player. A return of {@code level >= maxRewardedLevel(uuid)} means the
     * bonus for {@code level} was already granted.
     */
    public int maxRewardedLevel(UUID uuid) {
        if (uuid == null) return 0;
        return maxRewarded.computeIfAbsent(uuid, this::seedFromPlots);
    }

    /**
     * Whether the bonus for {@code level} may be paid: it is higher than every
     * level already rewarded to this player.
     */
    public boolean isBonusDue(UUID uuid, int level) {
        return level > maxRewardedLevel(uuid);
    }

    /**
     * Records {@code level} as paid. Returns {@code true} when it advanced the
     * ledger (i.e. the bonus had not been paid before).
     */
    public boolean recordPaid(UUID uuid, int level) {
        if (uuid == null || level <= 0) return false;
        // Atomic high-water update, same shape as absorb(). A check-then-put
        // lets two level-up payouts both observe the old mark and both return
        // true (#274).
        boolean[] advanced = {false};
        maxRewarded.compute(uuid, (id, current) -> {
            int base = current == null ? seedFromPlots(id) : current;
            if (level <= base) return base;
            advanced[0] = true;
            return level;
        });
        if (!advanced[0]) return false;
        dirty = true;
        saveAsync();
        // Mirror the marker into the shared player-data row so a plot leveled
        // on another backend can't pay the shared account twice.
        Safe.run(() -> {
            if (plugin.networkPlayerData() != null) plugin.networkPlayerData().push(uuid);
        }, "LevelBonusLedger.networkPush");
        return true;
    }

    /**
     * Stored high-water mark without seeding ({@code -1} when absent). Used by
     * the shared-row collector, which must not fabricate ledger entries.
     */
    public int peekMaxRewarded(UUID uuid) {
        if (uuid == null) return -1;
        Integer value = maxRewarded.get(uuid);
        return value == null ? -1 : value;
    }

    /**
     * Raises the local mark from a network-shared row. A fresh entry folds in
     * the plot-derived seed first so this backend can't regress below the
     * baseline live plots already imply.
     */
    public void absorb(UUID uuid, int level) {
        if (uuid == null || level <= 0) return;
        boolean[] advanced = {false};
        maxRewarded.compute(uuid, (id, current) -> {
            int base = current == null ? seedFromPlots(id) : current;
            if (level <= base) return base;
            advanced[0] = true;
            return level;
        });
        if (advanced[0]) {
            dirty = true;
            saveAsync();
        }
    }

    private int seedFromPlots(UUID uuid) {
        int max = 0;
        try {
            if (plugin.store() != null) {
                for (Plot plot : plugin.store().getPlots(uuid)) {
                    if (plot != null) max = Math.max(max, plot.getLevel());
                }
            }
        } catch (RuntimeException e) {
            Safe.note("LevelBonusLedger.seed", e);
        }
        // Players start at level 1 for free — a plot at level 1 earned no bonus.
        return max;
    }

    private void load() {
        if (!file.exists()) return;
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
            org.bukkit.configuration.ConfigurationSection players =
                    yaml.getConfigurationSection("players");
            if (players == null) return;
            for (String key : players.getKeys(false)) {
                try {
                    maxRewarded.put(UUID.fromString(key), players.getInt(key));
                } catch (IllegalArgumentException ignored) {
                    // Not a UUID key — skip.
                }
            }
        } catch (RuntimeException e) {
            Safe.note("LevelBonusLedger.load", e);
        }
        dirty = false;
    }

    public void saveAsync() {
        if (plugin.scheduler() == null) {
            save();
            return;
        }
        plugin.scheduler().runAsync(this::save);
    }

    public synchronized void save() {
        if (!dirty && file.exists()) return;
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<UUID, Integer> entry : maxRewarded.entrySet()) {
            yaml.set("players." + entry.getKey(), entry.getValue());
        }
        File temporary = new File(file.getParentFile(), file.getName() + ".tmp");
        try {
            if (file.getParentFile() != null) file.getParentFile().mkdirs();
            yaml.save(temporary);
            java.nio.file.Files.move(temporary.toPath(), file.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            dirty = false;
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            try {
                java.nio.file.Files.move(temporary.toPath(), file.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                dirty = false;
            } catch (IOException inner) {
                log.warn("log_level_bonus_save_failed",
                        "Could not save level-bonus ledger: {ERROR}", inner,
                        "ERROR", inner.getMessage());
            }
        } catch (IOException e) {
            log.warn("log_level_bonus_save_failed",
                    "Could not save level-bonus ledger: {ERROR}", e,
                    "ERROR", e.getMessage());
        }
    }
}
