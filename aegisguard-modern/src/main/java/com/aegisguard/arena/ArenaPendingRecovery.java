package com.aegisguard.arena;

import java.util.Objects;
import java.util.UUID;

/**
 * Durable offline crash-recovery record. Idempotent login restore.
 */
public final class ArenaPendingRecovery {

    public enum Status { PENDING, COMPLETE }

    private final UUID playerId;
    private final UUID runId;
    private final String snapshotPath;
    private final ArenaSpawnPoint lobbyDestination;
    private volatile long createdAt = System.currentTimeMillis();
    private volatile Status status = Status.PENDING;
    private volatile String appliedToken;
    /** Backend the player arrived from on a cross-server run (null for local). */
    private volatile String originServer;
    /** Arena the run belonged to (for staging-return messaging). */
    private volatile String arenaId;

    public ArenaPendingRecovery(UUID playerId, UUID runId, String snapshotPath, ArenaSpawnPoint lobbyDestination) {
        this.playerId = Objects.requireNonNull(playerId);
        this.runId = Objects.requireNonNull(runId);
        this.snapshotPath = Objects.requireNonNull(snapshotPath);
        this.lobbyDestination = lobbyDestination;
    }

    public UUID getPlayerId() { return playerId; }
    public UUID getRunId() { return runId; }
    public String getSnapshotPath() { return snapshotPath; }
    public long getCreatedAt() { return createdAt; }
    public void setCreatedAt(long createdAt) {
        if (createdAt > 0L) this.createdAt = createdAt;
    }
    public ArenaSpawnPoint getLobbyDestination() { return lobbyDestination; }
    public Status getStatus() { return status; }

    public boolean tryComplete(String token) {
        if (status == Status.COMPLETE) return false;
        if (appliedToken != null && appliedToken.equals(token)) return false;
        this.appliedToken = token;
        this.status = Status.COMPLETE;
        return true;
    }

    public void setStatus(Status status) {
        this.status = status == null ? Status.PENDING : status;
    }

    public String getAppliedToken() { return appliedToken; }
    public void setAppliedToken(String appliedToken) { this.appliedToken = appliedToken; }

    public String getOriginServer() { return originServer; }
    public void setOriginServer(String originServer) { this.originServer = originServer; }

    public String getArenaId() { return arenaId; }
    public void setArenaId(String arenaId) { this.arenaId = arenaId; }

    public boolean isPending() { return status == Status.PENDING; }
}
