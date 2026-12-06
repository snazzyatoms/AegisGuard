package com.aegisguard.arena;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Owns the arena reward ledger: {@code arena-rewards.yml} persistence, reward
 * issuance at run end, staff resolve/cancel, and payout through injected ports.
 * Extracted from {@code ArenaService} (#130) — behavior-preserving move.
 */
public final class ArenaRewardService {

    /** Failure-key channel — the caller renders the key + vars for staff. */
    public interface FailureSink {
        String fail(String key);
        String fail(String key, String k1, String v1);
    }

    /** Read-only config view for the arena.rewards.* knobs. */
    public interface ConfigView {
        boolean getBoolean(String key, boolean def);
        double getDouble(String key, double def);
    }

    private final ArenaRewardLedger ledger = new ArenaRewardLedger();
    private final File rewardsFile;
    private final ArenaPersistenceQueue persistence;
    private final BiConsumer<Player, Runnable> entityRunner;
    private final Function<UUID, Player> playerLookup;
    private final ArenaRewardPayer.MoneyPort money;
    private final ArenaRewardPayer.BlocksPort blocks;
    private final ConfigView config;
    private final FailureSink failures;
    private final Logger logger;
    private volatile boolean dirty;

    public ArenaRewardService(File rewardsFile,
                            ArenaPersistenceQueue persistence,
                            BiConsumer<Player, Runnable> entityRunner,
                            Function<UUID, Player> playerLookup,
                            ArenaRewardPayer.MoneyPort money,
                            ArenaRewardPayer.BlocksPort blocks,
                            ConfigView config,
                            FailureSink failures,
                            Logger logger) {
        this.rewardsFile = rewardsFile;
        this.persistence = persistence;
        this.entityRunner = entityRunner;
        this.playerLookup = playerLookup;
        this.money = money;
        this.blocks = blocks;
        this.config = config;
        this.failures = failures;
        this.logger = logger;
    }

    public ArenaRewardLedger ledger() { return ledger; }
    public boolean isDirty() { return dirty; }
    public void markDirty() { dirty = true; }

    // ------------------------------------------------------------------
    // Persistence
    // ------------------------------------------------------------------

    public void load() {
        if (!rewardsFile.exists()) { dirty = false; return; }
        try {
            FileConfiguration data = YamlConfiguration.loadConfiguration(rewardsFile);
            ConfigurationSection root = data.getConfigurationSection("entries");
            if (root != null) {
                for (String id : root.getKeys(false)) {
                    ConfigurationSection sec = root.getConfigurationSection(id);
                    ArenaRewardEntry entry = ArenaRewardEntry.readFrom(sec);
                    if (entry == null) continue;
                    ledger.put(entry);
                }
                ledger.sanitizeAfterLoad();
            }
        } catch (Exception e) {
            logger.log(Level.WARNING, "[Arena] Failed to load arena-rewards.yml", e);
        }
        dirty = false;
    }

    public void save() {
        try {
            YamlConfiguration out = new YamlConfiguration();
            for (ArenaRewardEntry e : ledger.all()) {
                String base = "entries." + e.getEntryId().replace(':', '_');
                ConfigurationSection sec = out.createSection(base);
                e.writeTo(sec);
            }
            persistence.saveYamlAtomic(rewardsFile, out, null);
            dirty = false;
        } catch (Exception e) {
            logger.log(Level.WARNING, "[Arena] Failed to save arena-rewards.yml", e);
        }
    }

    // ------------------------------------------------------------------
    // Staff surface
    // ------------------------------------------------------------------

    public List<ArenaRewardEntry> review() {
        return ledger.needsReview();
    }

    public String resolve(String entryId, boolean commit) {
        ArenaRewardEntry entry = ledger.get(entryId);
        if (entry == null) {
            // try underscore form
            for (ArenaRewardEntry e : ledger.all()) {
                if (e.getEntryId().replace(':', '_').equals(entryId) || e.getEntryId().equals(entryId)) {
                    entry = e;
                    break;
                }
            }
        }
        if (entry == null) return failures.fail("arena_unknown_reward_entry");
        if (commit) {
            if (!entry.hasRecordedAmounts()) {
                return failures.fail("arena_reward_no_amounts");
            }
            if (!ledger.beginProcessing(entry)) {
                return failures.fail("arena_reward_bad_status", "STATUS",
                        entry.getStatus() == null ? "" : entry.getStatus().name());
            }
            Player online = playerLookup.apply(entry.getPlayerId());
            if (online == null || !online.isOnline()) {
                ledger.markFailed(entry, "Player offline for money payout");
                dirty = true;
                persistence.enqueue(this::save);
                return failures.fail("arena_payout_player_offline");
            }
            ArenaRewardEntry target = entry;
            entityRunner.accept(online, () -> {
                try {
                    payoutEntry(online, target);
                    ledger.markCommitted(target);
                } catch (Exception e) {
                    ledger.markFailed(target, e.getMessage());
                }
                dirty = true;
                persistence.enqueue(this::save);
            });
            return null;
        } else {
            entry.setStatus(ArenaRewardStatus.CANCELLED);
        }
        dirty = true;
        persistence.enqueue(this::save);
        return null;
    }

    // ------------------------------------------------------------------
    // Issuance at run end
    // ------------------------------------------------------------------

    public void issue(ArenaRun run, ArenaDefinition def, ArenaEndReason end) {
        if (!config.getBoolean("arena.rewards.enabled", true)) return;
        List<ArenaParticipant> eligible = new ArrayList<>();
        for (ArenaParticipant p : run.getParticipants().values()) {
            if (p.isRewardEligible()) eligible.add(p);
        }
        if (eligible.isEmpty()) return;

        // Hybrid: equal milestone pot + score bonus (pots owner-tuned in config)
        double milestonePot = end == ArenaEndReason.CLEAR
                ? config.getDouble("arena.rewards.clear_pot", 200.0D)
                : config.getDouble("arena.rewards.wipe_pot", 50.0D);
        milestonePot *= run.getLockedScale().rewardMultiplier;
        double bonusShare = config.getDouble("arena.rewards.score_bonus_share", 0.25D);
        double configuredXp = config.getDouble(
                end == ArenaEndReason.CLEAR ? "arena.rewards.xp_clear" : "arena.rewards.xp_wipe", 0.0D);
        int eligibleCount = eligible.size();
        int partyScore = run.getPartyScore();

        for (ArenaParticipant part : eligible) {
            String rewardKey = end == ArenaEndReason.CLEAR ? "clear" : "wipe_wave_" + run.getDeepestWave();
            if (ledger.alreadyCommitted(run.getRunId(), part.getPlayerId(), rewardKey)) continue;
            ArenaRewardEntry entry = ledger.getOrCreate(run.getRunId(), part.getPlayerId(), rewardKey);
            if (!ledger.beginProcessing(entry)) continue;

            ArenaRewardAmounts amounts = ArenaRewardAmounts.forPlayer(
                    milestonePot, eligibleCount, bonusShare, partyScore,
                    part.getPersonalScore(), configuredXp);
            entry.setAmounts(amounts.money(), amounts.claimBlocks(), amounts.xp());
            dirty = true;
            persistence.enqueue(this::save);

            Player online = playerLookup.apply(part.getPlayerId());
            if (online == null || !online.isOnline()) {
                ledger.markFailed(entry, "Player offline for money payout");
                logger.warning("[Arena] Reward needs review (offline): " + part.getPlayerId());
                persistence.enqueue(this::save);
                continue;
            }
            entityRunner.accept(online, () -> {
                try {
                    payoutEntry(online, entry);
                    ledger.markCommitted(entry);
                } catch (Exception e) {
                    ledger.markFailed(entry, e.getMessage());
                    logger.log(Level.WARNING, "[Arena] Reward failed for " + part.getPlayerId(), e);
                }
                dirty = true;
                persistence.enqueue(this::save);
            });
        }
        dirty = true;
    }

    private void payoutEntry(Player player, ArenaRewardEntry entry) {
        new ArenaRewardPayer(money, blocks, logger).pay(player, entry);
    }
}
