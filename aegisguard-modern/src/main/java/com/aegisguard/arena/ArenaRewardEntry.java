package com.aegisguard.arena;

import org.bukkit.configuration.ConfigurationSection;

import java.util.Objects;
import java.util.UUID;

/**
 * Durable reward ledger entry. Stable key: runId + playerId + rewardKey.
 * Money, claim blocks, and XP are stored on the entry so a later resolve
 * pays what the player earned.
 */
public final class ArenaRewardEntry {

    private final String entryId;
    private final UUID runId;
    private final UUID playerId;
    private final String rewardKey;
    private volatile ArenaRewardStatus status;
    private volatile String detail;
    private volatile long updatedAt;
    private volatile double money;
    private volatile long claimBlocks;
    private volatile int xp;

    public ArenaRewardEntry(UUID runId, UUID playerId, String rewardKey) {
        this.runId = Objects.requireNonNull(runId, "runId");
        this.playerId = Objects.requireNonNull(playerId, "playerId");
        this.rewardKey = Objects.requireNonNull(rewardKey, "rewardKey");
        this.entryId = stableId(runId, playerId, rewardKey);
        this.status = ArenaRewardStatus.PENDING;
        this.updatedAt = System.currentTimeMillis();
    }

    public static String stableId(UUID runId, UUID playerId, String rewardKey) {
        return runId + ":" + playerId + ":" + rewardKey;
    }

    public String getEntryId() { return entryId; }
    public UUID getRunId() { return runId; }
    public UUID getPlayerId() { return playerId; }
    public String getRewardKey() { return rewardKey; }

    public ArenaRewardStatus getStatus() { return status; }
    public void setStatus(ArenaRewardStatus status) {
        this.status = status == null ? ArenaRewardStatus.FAILED : status;
        this.updatedAt = System.currentTimeMillis();
    }

    public String getDetail() { return detail; }
    public void setDetail(String detail) { this.detail = detail; }
    public long getUpdatedAt() { return updatedAt; }

    public double getMoney() { return money; }
    public long getClaimBlocks() { return claimBlocks; }
    public int getXp() { return xp; }

    public void setAmounts(double money, long claimBlocks, int xp) {
        this.money = (Double.isFinite(money) && money > 0.0D) ? money : 0.0D;
        this.claimBlocks = Math.max(0L, claimBlocks);
        this.xp = Math.max(0, xp);
    }

    /** True when at least one stored payout component is positive. */
    public boolean hasRecordedAmounts() {
        return money > 0.0D || claimBlocks > 0L || xp > 0;
    }

    public void writeTo(ConfigurationSection sec) {
        sec.set("entryId", entryId);
        sec.set("runId", runId.toString());
        sec.set("playerId", playerId.toString());
        sec.set("rewardKey", rewardKey);
        sec.set("status", status == null ? ArenaRewardStatus.PENDING.name() : status.name());
        sec.set("detail", detail);
        sec.set("updatedAt", updatedAt);
        sec.set("money", money);
        sec.set("claim_blocks", claimBlocks);
        sec.set("xp", xp);
    }

    public static ArenaRewardEntry readFrom(ConfigurationSection sec) {
        if (sec == null) return null;
        UUID runId = parseUuid(sec.getString("runId"));
        UUID playerId = parseUuid(sec.getString("playerId"));
        if (runId == null || playerId == null) return null;
        String rewardKey = sec.getString("rewardKey", "default");
        if (rewardKey == null || rewardKey.isBlank()) rewardKey = "default";
        ArenaRewardEntry entry = new ArenaRewardEntry(runId, playerId, rewardKey);
        try {
            entry.setStatus(ArenaRewardStatus.valueOf(sec.getString("status", "PENDING")));
        } catch (IllegalArgumentException ignored) {
            entry.setStatus(ArenaRewardStatus.NEEDS_REVIEW);
        }
        entry.setDetail(sec.getString("detail"));
        entry.setAmounts(
                sec.getDouble("money", 0.0D),
                sec.getLong("claim_blocks", 0L),
                sec.getInt("xp", 0));
        long updated = sec.getLong("updatedAt", 0L);
        if (updated > 0L) entry.updatedAt = updated;
        return entry;
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
