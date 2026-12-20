package com.aegisguard.claimblocks;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.util.Log;
import com.aegisguard.util.Safe;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class ClaimBlockManager {

    private final AegisGuard plugin;
    private final Log log;

    private final Map<UUID, ClaimBlockData> cache = new ConcurrentHashMap<>();

    /** Non-creating lookup — null when the player's ledger was never loaded. */
    public ClaimBlockData getCached(UUID uuid) {
        return uuid == null ? null : cache.get(uuid);
    }

    private final File file;
    private FileConfiguration data;

    private final Object ioLock = new Object();
    private volatile boolean dirty = false;
    private volatile boolean saveQueued = false;

    public ClaimBlockManager(AegisGuard plugin) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "ClaimBlocks");
        this.file = new File(plugin.getDataFolder(), "claim-blocks.yml");
        load();
    }

    // =========================================================================
    // ✅ NEW (v1.2.5): Sell Lock Support Types
    // =========================================================================

    public enum SellLockScope {
        EXCHANGE_PURCHASED_ONLY,
        ALL
    }

    public static final class SellLockConfig {
        public final boolean enabled;
        public final long holdMinutes;
        public final SellLockScope scope;
        public final long maxLockedBlocks;

        public SellLockConfig(boolean enabled, long holdMinutes, SellLockScope scope, long maxLockedBlocks) {
            this.enabled = enabled;
            this.holdMinutes = Math.max(0, holdMinutes);
            this.scope = (scope == null) ? SellLockScope.EXCHANGE_PURCHASED_ONLY : scope;
            this.maxLockedBlocks = maxLockedBlocks;
        }

        public long holdMillis() {
            return holdMinutes * 60_000L;
        }
    }

    public static final class SaleWithdrawResult {
        public final boolean success;
        public final String failKey; // reason marker for messaging
        public final long requested;

        public final long fromBought;
        public final long fromEarned;
        public final long fromBonus;

        public final long lockedSecondsRemaining; // 0 if not locked
        public final long unlockedAvailable;      // for helpful messaging

        private SaleWithdrawResult(boolean success, String failKey, long requested,
                                   long fromBought, long fromEarned, long fromBonus,
                                   long lockedSecondsRemaining, long unlockedAvailable) {
            this.success = success;
            this.failKey = failKey;
            this.requested = requested;
            this.fromBought = fromBought;
            this.fromEarned = fromEarned;
            this.fromBonus = fromBonus;
            this.lockedSecondsRemaining = lockedSecondsRemaining;
            this.unlockedAvailable = unlockedAvailable;
        }

        public static SaleWithdrawResult ok(long requested, long fromBought, long fromEarned, long fromBonus) {
            return new SaleWithdrawResult(true, null, requested, fromBought, fromEarned, fromBonus, 0, 0);
        }

        public static SaleWithdrawResult fail(String key, long requested, long lockedSeconds, long unlockedAvailable) {
            return new SaleWithdrawResult(false, key, requested, 0, 0, 0, lockedSeconds, unlockedAvailable);
        }
    }

    // -------------------------------------------------------------------------
    // --- Core Math ---
    // -------------------------------------------------------------------------

    public long getTotalBlocks(UUID uuid) {
        ClaimBlockData user = getOrCreate(uuid);
        long starter = plugin.cfg().getClaimBlocksStarterAmount();
        return starter + user.getEarnedBlocks() + user.getBonusBlocks() + user.getBoughtBlocks()
                + user.getGiftedBlocks();
    }

    public long getUsedBlocks(UUID uuid) {
        ClaimBlockData data = getOrCreate(uuid);
        long now = System.currentTimeMillis();
        if ((now - data.getLastUsedCacheUpdate()) <= 5000L) {
            return data.getUsedBlocksCache();
        }

        long used = 0;
        for (Plot plot : plugin.store().getPlots(uuid)) {
            if (plot != null) used += plot.getArea();
        }
        data.setUsedBlocksCache(used);
        return used;
    }

    public long getSpentBlocks(UUID uuid) {
        return getOrCreate(uuid).getSpentBlocks();
    }

    /**
     * Available blocks excluding the starter grant — what a player may give away
     * when {@code claim_blocks.gift.allow_starter_blocks} is off (#238). Matches
     * the exchange's non-starter consumption model: land and ledger spend eat
     * the starter grant first.
     */
    public long nonStarterAvailable(UUID uuid) {
        ClaimBlockData user = getOrCreate(uuid);
        long starter = plugin.cfg().getClaimBlocksStarterAmount();
        long nonStarterConsumed = Math.max(0L, (getUsedBlocks(uuid) + getSpentBlocks(uuid)) - starter);
        return Math.max(0L, user.getTotalNonStarter() - nonStarterConsumed);
    }

    public long getAvailableBlocks(UUID uuid) {
        reconcileLandSpendOnce(uuid);
        long available = getTotalBlocks(uuid) - getUsedBlocks(uuid) - getSpentBlocks(uuid);
        return Math.max(0L, available);
    }

    /**
     * Older builds charged plot area via {@link #spend} and also subtracted live plot area,
     * so expansion made the ledger look negative. Land is {@code used}; {@code spent} is
     * non-land (beacons, exchange, etc.). Run once per player to peel duplicated land out of spent.
     */
    private void reconcileLandSpendOnce(UUID uuid) {
        if (uuid == null) return;
        ClaimBlockData data = getOrCreate(uuid);
        if (data.isLandSpendReconciled()) return;
        synchronized (data) {
            if (data.isLandSpendReconciled()) return;
            long used = Math.max(0L, getUsedBlocks(uuid));
            long spent = Math.max(0L, data.getSpentBlocks());
            long total = getTotalBlocks(uuid);
            // Only peel when the old double-count would over-commit the wallet.
            // Do not subtract min(spent, used) for healthy ledgers — that would
            // treat beacon/exchange spend as duplicated land.
            if (used > 0L && spent > 0L && spent + used > total) {
                data.removeSpentBlocks(Math.min(spent, used));
            }
            data.setLandSpendReconciled(true);
        }
        saveAsync();
    }

    public void invalidateOwnerCache(UUID uuid) {
        if (uuid == null) return;
        ClaimBlockData data = getOrCreate(uuid);
        data.setUsedBlocksCache(0L);
        data.setLastUsedCacheUpdate(0L);
        saveAsync();
    }

    public boolean canAfford(UUID uuid, long amount) {
        Player p = plugin.getServer().getPlayer(uuid);
        if (p != null && p.hasPermission("aegis.admin.bypass-limits")) return true;
        return getAvailableBlocks(uuid) >= amount;
    }

    /** Result of a player-to-player claim block gift. */
    public record GiftResult(boolean success, String reason) {}

    /**
     * Transfers spendable claim blocks while enforcing the sender's configured
     * daily allowance. Claimed or otherwise committed blocks are never giftable.
     */
    public GiftResult gift(Player sender, UUID recipient, long amount) {
        if (sender == null || recipient == null || recipient.equals(sender.getUniqueId())) {
            return new GiftResult(false, "invalid_recipient");
        }
        if (!plugin.cfg().raw().getBoolean("claim_blocks.enabled", true)
                || !plugin.cfg().raw().getBoolean("claim_blocks.gift.enabled", true)) {
            return new GiftResult(false, "disabled");
        }
        String permission = plugin.cfg().raw().getString("claim_blocks.gift.permission", "aegis.claimblocks.gift");
        if (permission != null && !permission.isBlank() && !sender.hasPermission(permission)) {
            return new GiftResult(false, "no_permission");
        }
        long maximum = Math.max(1L, plugin.cfg().raw().getLong("claim_blocks.gift.max_amount", 1000L));
        if (amount <= 0 || amount > maximum) return new GiftResult(false, "amount_limit");
        if (getAvailableBlocks(sender.getUniqueId()) < amount) return new GiftResult(false, "insufficient_blocks");
        // Starter blocks stay with the player: only blocks beyond the starter
        // grant may be gifted away (#238). Otherwise every fresh alt account
        // could launder its starter blocks into a main account's balance.
        boolean allowStarter = plugin.cfg().raw()
                .getBoolean("claim_blocks.gift.allow_starter_blocks", false);
        if (!allowStarter && nonStarterAvailable(sender.getUniqueId()) < amount) {
            return new GiftResult(false, "starter_not_giftable");
        }

        String day = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString();
        String path = "gifts." + sender.getUniqueId() + "." + day;
        long dailyLimit = Math.max(0L, plugin.cfg().raw().getLong("claim_blocks.gift.daily_limit", 5000L));
        synchronized (ioLock) {
            // The unlocked pre-check can go stale: another gift, spend, or sell
            // may drain the wallet before this thread enters ioLock. Re-check
            // both gates before any bucket change so we never clamp the
            // transfer and spend() the starter grant (#274).
            UUID senderId = sender.getUniqueId();
            if (getAvailableBlocks(senderId) < amount) {
                return new GiftResult(false, "insufficient_blocks");
            }
            if (!allowStarter && nonStarterAvailable(senderId) < amount) {
                return new GiftResult(false, "starter_not_giftable");
            }
            long giftedToday = data == null ? 0L : data.getLong(path, 0L);
            if (dailyLimit > 0 && giftedToday + amount > dailyLimit) {
                return new GiftResult(false, "daily_limit");
            }
            long targetAvailable = getAvailableBlocks(senderId) - amount;
            long after = setAvailableBlocks(senderId, targetAvailable);
            // Starter blocks are virtual (config amount, no stored lot), so
            // setAvailableBlocks cannot drain them. Cover the remainder through
            // the spent ledger, which subtracts from the starter-inclusive total.
            long starterBacked = after - targetAvailable;
            if (starterBacked > 0 && !spend(senderId, starterBacked)) {
                return new GiftResult(false, "insufficient_blocks");
            }
            // Gifts keep their provenance: they land in the recipient's gifted
            // bucket (claimable, never sellable) unless the server opts in to
            // sellable gifts (#238).
            if (plugin.cfg().raw()
                    .getBoolean("claim_blocks.gift.sellable_by_recipient", false)) {
                addBonus(recipient, amount);
            } else {
                addGifted(recipient, amount);
            }
            if (data != null) data.set(path, giftedToday + amount);
        }
        saveAsync();
        return new GiftResult(true, null);
    }

    // -------------------------------------------------------------------------
    // --- Spending for upgrades/features ---
    // -------------------------------------------------------------------------

    public boolean spend(UUID uuid, long amount) {
        if (uuid == null) return false;
        if (amount <= 0) return true;
        if (plugin.cfg() == null || !plugin.cfg().raw().getBoolean("claim_blocks.enabled", true)) return false;

        if (!canAfford(uuid, amount)) return false;

        getOrCreate(uuid).addSpentBlocks(amount);
        saveAsync();
        return true;
    }

    public void refund(UUID uuid, long amount) {
        if (uuid == null) return;
        if (amount <= 0) return;

        getOrCreate(uuid).removeSpentBlocks(amount);
        saveAsync();
    }

    // -------------------------------------------------------------------------
    // --- Safer Mutators (always persisted) ---
    // -------------------------------------------------------------------------

    public void addEarned(UUID uuid, long amount) {
        if (uuid == null || amount <= 0) return;
        ClaimBlockData d = getOrCreate(uuid);
        d.addEarnedBlocks(amount);
        d.recordLot(ClaimBlockData.LotType.EARNED, amount);
        saveAsync();
    }

    public void addBonus(UUID uuid, long amount) {
        if (uuid == null || amount <= 0) return;
        ClaimBlockData d = getOrCreate(uuid);
        d.addBonusBlocks(amount);
        d.recordLot(ClaimBlockData.LotType.BONUS, amount);
        saveAsync();
    }

    /**
     * Gifted blocks land in their own bucket: usable for land but never sellable
     * through the exchange (#238). Deliberately records no sell-lock lot — the
     * bucket is excluded from sell math entirely.
     */
    public void addGifted(UUID uuid, long amount) {
        if (uuid == null || amount <= 0) return;
        ClaimBlockData d = getOrCreate(uuid);
        d.addGiftedBlocks(amount);
        saveAsync();
    }

    /** Set the usable ClaimBlock balance while preserving blocks already committed to plots/upgrades. */
    public long setAvailableBlocks(UUID uuid, long targetAvailable) {
        if (uuid == null) return 0L;
        long safeTarget = Math.max(0L, targetAvailable);
        ClaimBlockData d = getOrCreate(uuid);
        synchronized (d) {
            long current = getAvailableBlocks(uuid);
            if (safeTarget > current) {
                long add = safeTarget - current;
                d.addBonusBlocks(add);
                d.recordLot(ClaimBlockData.LotType.BONUS, add);
            } else if (safeTarget < current) {
                long remove = current - safeTarget;
                long fromBonus = Math.min(remove, d.getBonusBlocks());
                d.setBonusBlocks(d.getBonusBlocks() - fromBonus);
                d.consumeLotsFIFO(EnumSet.of(ClaimBlockData.LotType.BONUS), fromBonus);
                remove -= fromBonus;

                long fromEarned = Math.min(remove, d.getEarnedBlocks());
                d.setEarnedBlocks(d.getEarnedBlocks() - fromEarned);
                d.consumeLotsFIFO(EnumSet.of(ClaimBlockData.LotType.EARNED), fromEarned);
                remove -= fromEarned;

                long fromBought = Math.min(remove, d.getBoughtBlocks());
                d.setBoughtBlocks(d.getBoughtBlocks() - fromBought);
                d.consumeLotsFIFO(EnumSet.of(ClaimBlockData.LotType.BOUGHT, ClaimBlockData.LotType.EXCHANGE), fromBought);
                remove -= fromBought;

                long fromGifted = Math.min(remove, d.getGiftedBlocks());
                d.setGiftedBlocks(d.getGiftedBlocks() - fromGifted);
            }
        }
        saveAsync();
        return getAvailableBlocks(uuid);
    }

    public long adjustAvailableBlocks(UUID uuid, long delta) {
        long current = getAvailableBlocks(uuid);
        long target;
        try {
            target = Math.addExact(current, delta);
        } catch (ArithmeticException ignored) {
            target = delta > 0 ? Long.MAX_VALUE : 0L;
        }
        return setAvailableBlocks(uuid, Math.max(0L, target));
    }

    /**
     * Generic bought blocks (NOT exchange-tracked).
     * If you want sell-lock scope EXCHANGE_PURCHASED_ONLY to apply, use addBoughtFromExchange().
     */
    public void addBought(UUID uuid, long amount) {
        if (uuid == null || amount <= 0) return;
        ClaimBlockData d = getOrCreate(uuid);
        d.addBoughtBlocks(amount);
        d.recordLot(ClaimBlockData.LotType.BOUGHT, amount);
        saveAsync();
    }

    /**
     * ✅ NEW (v1.2.5): Bought via ClaimBlocks Exchange (Vault buy).
     * This is what sell-lock uses when scope = EXCHANGE_PURCHASED_ONLY.
     */
    public void addBoughtFromExchange(UUID uuid, long amount) {
        if (uuid == null || amount <= 0) return;
        ClaimBlockData d = getOrCreate(uuid);
        d.addBoughtBlocks(amount);
        d.recordLot(ClaimBlockData.LotType.EXCHANGE, amount);
        saveAsync();
    }

    public ClaimBlockData getOrCreate(UUID uuid) {
        return cache.computeIfAbsent(uuid, ClaimBlockData::new);
    }

    public void setStarterClaimed(UUID uuid, boolean claimed) {
        ClaimBlockData d = getOrCreate(uuid);
        d.setClaimedStarter(claimed);
        saveAsync();
    }

    public boolean isPlaytimeEarningEnabled(UUID uuid) {
        return getOrCreate(uuid).isPlaytimeEarningEnabled();
    }

    public void setPlaytimeEarningEnabled(UUID uuid, boolean enabled) {
        ClaimBlockData d = getOrCreate(uuid);
        d.setPlaytimeEarningEnabled(enabled);
        saveAsync();
    }

    // =========================================================================
    // ✅ NEW (v1.2.5): Exchange Sell Withdrawal (sell-lock aware)
    // =========================================================================

    /**
     * Removes claimblocks from the wallet for an exchange "SELL" transaction.
     *
     * Enforces sell-lock if enabled and not bypassed.
     * Also respects available blocks: total - used - spent.
     *
     * @param bypassLock true if player has bypass permission
     */
    public SaleWithdrawResult withdrawForExchangeSell(UUID uuid, long amount, SellLockConfig lock, boolean bypassLock) {
        if (uuid == null) return SaleWithdrawResult.fail("invalid_uuid", amount, 0, 0);
        if (amount <= 0) return SaleWithdrawResult.ok(amount, 0, 0, 0);

        if (plugin.cfg() == null || !plugin.cfg().raw().getBoolean("claim_blocks.enabled", true)) {
            return SaleWithdrawResult.fail("claimblocks_disabled", amount, 0, 0);
        }

        long available = getAvailableBlocks(uuid);
        if (available < amount) {
            return SaleWithdrawResult.fail("insufficient_claimblocks", amount, 0, available);
        }

        ClaimBlockData d = getOrCreate(uuid);

        long now = System.currentTimeMillis();
        long holdMillis = (lock == null) ? 0 : lock.holdMillis();
        long maxLocked = (lock == null) ? 0 : lock.maxLockedBlocks;

        // If scope ALL, we can do a direct lock check against available.
        if (lock != null && lock.enabled && !bypassLock && holdMillis > 0 && lock.scope == SellLockScope.ALL) {
            EnumSet<ClaimBlockData.LotType> eligible = EnumSet.allOf(ClaimBlockData.LotType.class);
            long locked = d.computeLockedBlocks(eligible, holdMillis, maxLocked, now);
            locked = Math.min(locked, available);
            long unlocked = Math.max(0, available - locked);

            if (amount > unlocked) {
                long remSec = d.getMinRemainingHoldSeconds(eligible, holdMillis, maxLocked, now);
                return SaleWithdrawResult.fail("sell_lock_active", amount, remSec, unlocked);
            }
        }

        long remaining = amount;
        long fromBought = 0;
        long fromEarned = 0;
        long fromBonus = 0;

        // 1) Withdraw from bought blocks (respecting EXCHANGE_PURCHASED_ONLY lock when enabled)
        long bought = d.getBoughtBlocks();
        if (bought > 0 && remaining > 0) {

            if (lock != null && lock.enabled && !bypassLock && holdMillis > 0 && lock.scope == SellLockScope.EXCHANGE_PURCHASED_ONLY) {
                EnumSet<ClaimBlockData.LotType> exchangeOnly = EnumSet.of(ClaimBlockData.LotType.EXCHANGE);

                long exchangeTracked = d.sumLots(exchangeOnly);
                long boughtTracked = d.sumLots(EnumSet.of(ClaimBlockData.LotType.BOUGHT));
                long trackedTotal = exchangeTracked + boughtTracked;

                // Legacy/untracked bought blocks are considered "unlocked"
                long unknownBought = Math.max(0, bought - trackedTotal);

                long lockedExchange = d.computeLockedBlocks(exchangeOnly, holdMillis, maxLocked, now);
                lockedExchange = Math.min(lockedExchange, exchangeTracked);

                long unlockedExchange = Math.max(0, exchangeTracked - lockedExchange);

                long unlockedBoughtTotal = unknownBought + boughtTracked + unlockedExchange;
                long takeBought = Math.min(remaining, Math.min(unlockedBoughtTotal, bought));

                if (takeBought > 0) {
                    d.setBoughtBlocks(bought - takeBought);

                    long left = takeBought;

                    // Unknown bought has no lots to consume; treat as consumed first
                    long takeUnknown = Math.min(left, unknownBought);
                    left -= takeUnknown;

                    long takeBoughtLots = Math.min(left, boughtTracked);
                    if (takeBoughtLots > 0) {
                        d.consumeLotsFIFO(EnumSet.of(ClaimBlockData.LotType.BOUGHT), takeBoughtLots);
                        left -= takeBoughtLots;
                    }

                    long takeExchangeLots = Math.min(left, unlockedExchange);
                    if (takeExchangeLots > 0) {
                        d.consumeLotsFIFO(EnumSet.of(ClaimBlockData.LotType.EXCHANGE), takeExchangeLots);
                        left -= takeExchangeLots;
                    }

                    fromBought = takeBought;
                    remaining -= takeBought;
                }

            } else {
                long take = Math.min(remaining, bought);
                if (take > 0) {
                    d.setBoughtBlocks(bought - take);

                    long consumedBoughtLots = d.consumeLotsFIFO(EnumSet.of(ClaimBlockData.LotType.BOUGHT), take);
                    long leftover = take - consumedBoughtLots;
                    if (leftover > 0) {
                        d.consumeLotsFIFO(EnumSet.of(ClaimBlockData.LotType.EXCHANGE), leftover);
                    }

                    fromBought = take;
                    remaining -= take;
                }
            }
        }

        // 2) Earned blocks
        if (remaining > 0) {
            long earned = d.getEarnedBlocks();
            long take = Math.min(remaining, earned);
            if (take > 0) {
                d.setEarnedBlocks(earned - take);
                d.consumeLotsFIFO(EnumSet.of(ClaimBlockData.LotType.EARNED), take);
                fromEarned = take;
                remaining -= take;
            }
        }

        // 3) Bonus blocks
        if (remaining > 0) {
            long bonus = d.getBonusBlocks();
            long take = Math.min(remaining, bonus);
            if (take > 0) {
                d.setBonusBlocks(bonus - take);
                d.consumeLotsFIFO(EnumSet.of(ClaimBlockData.LotType.BONUS), take);
                fromBonus = take;
                remaining -= take;
            }
        }

        // Should never happen due to availability check, but keep a safety net.
        if (remaining > 0) {
            // Best-effort rollback of numeric balances.
            d.addBoughtBlocks(fromBought);
            d.addEarnedBlocks(fromEarned);
            d.addBonusBlocks(fromBonus);

            saveAsync();
            return SaleWithdrawResult.fail("sale_withdraw_inconsistent", amount, 0, available);
        }

        saveAsync();
        return SaleWithdrawResult.ok(amount, fromBought, fromEarned, fromBonus);
    }

    // -------------------------------------------------------------------------
    // --- Persistence (YAML) ---
    // -------------------------------------------------------------------------

    public void load() {
        synchronized (ioLock) {
            cache.clear();
            if (!file.exists()) {
                try { file.getParentFile().mkdirs(); file.createNewFile(); }
                catch (IOException e) {
                    log.warn("log_claimblocks_file_create_failed",
                            "Could not create data file {FILE}", e, "FILE", file.getName());
                }
            }

            data = YamlConfiguration.loadConfiguration(file);

            if (data.contains("players")) {
                for (String key : Objects.requireNonNull(data.getConfigurationSection("players")).getKeys(false)) {
                    try {
                        UUID uuid = UUID.fromString(key);
                        ClaimBlockData cbd = new ClaimBlockData(uuid);
                        String path = "players." + key;

                        cbd.setEarnedBlocks(data.getLong(path + ".earned", 0));
                        cbd.setBonusBlocks(data.getLong(path + ".bonus", 0));
                        cbd.setBoughtBlocks(data.getLong(path + ".bought", 0));
                        cbd.setGiftedBlocks(data.getLong(path + ".gifted", 0));
                        cbd.setSpentBlocks(data.getLong(path + ".spent", 0)); // ✅ NEW
                        cbd.setClaimedStarter(data.getBoolean(path + ".starter_claimed", false));
                        cbd.setPlaytimeEarningEnabled(data.getBoolean(path + ".playtime_earning_enabled", true));
                        cbd.setLandSpendReconciled(data.getBoolean(path + ".land_spend_reconciled", false));
                        cbd.setOnboardingShown(data.getBoolean(path + ".onboarding_shown", false));

                        // ✅ NEW (v1.2.5): Sell-Lock lots
                        List<String> lots = data.getStringList(path + ".sell_lock_lots");
                        if (lots != null && !lots.isEmpty()) {
                            cbd.deserializeLots(lots);
                        }

                        cache.put(uuid, cbd);
                    } catch (RuntimeException e) {
                        Safe.note("ClaimBlockManager.loadEntry", e);
                    }
                }
            }
            dirty = false;
        }
    }

    public void save() {
        synchronized (ioLock) {
            if (!dirty && file.exists()) {
                saveQueued = false;
                return;
            }

            dirty = false;

            if (data == null) data = YamlConfiguration.loadConfiguration(file);

            Map<UUID, ClaimBlockData> snap = new HashMap<>(cache);

            for (Map.Entry<UUID, ClaimBlockData> entry : snap.entrySet()) {
                String path = "players." + entry.getKey();
                ClaimBlockData cbd = entry.getValue();

                data.set(path + ".earned", cbd.getEarnedBlocks());
                data.set(path + ".bonus", cbd.getBonusBlocks());
                data.set(path + ".bought", cbd.getBoughtBlocks());
                data.set(path + ".gifted", cbd.getGiftedBlocks());
                data.set(path + ".spent", cbd.getSpentBlocks()); // ✅ NEW
                data.set(path + ".starter_claimed", cbd.hasClaimedStarter());
                data.set(path + ".playtime_earning_enabled", cbd.isPlaytimeEarningEnabled());
                data.set(path + ".land_spend_reconciled", cbd.isLandSpendReconciled());
                data.set(path + ".onboarding_shown", cbd.hasSeenOnboarding());

                // ✅ NEW (v1.2.5): Persist sell-lock lots
                data.set(path + ".sell_lock_lots", cbd.serializeLots());
            }

            // Network (BungeeCord): mirror balances into the shared player-data
            // row when networking is on. push() dedupes unchanged blobs.
            Safe.run(() -> {
                if (plugin.networkPlayerData() != null) {
                    for (UUID owner : snap.keySet()) {
                        plugin.networkPlayerData().push(owner);
                    }
                }
            }, "ClaimBlockManager.networkPush");

            try { data.save(file); }
            catch (IOException e) {
                log.warn("log_claimblocks_file_save_failed",
                        "Failed to save {FILE}", e, "FILE", file.getName());
                dirty = true;
            } finally {
                saveQueued = false;
            }
        }
    }

    public void saveAsync() {
        dirty = true;
        if (saveQueued) return;

        saveQueued = true;
        plugin.runGlobalAsync(() -> {
            save();
            if (dirty && !saveQueued) {
                saveAsync();
            }
        });
    }

    public void shutdown() {
        save();
    }
}
