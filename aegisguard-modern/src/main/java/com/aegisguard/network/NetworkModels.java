package com.aegisguard.network;

import java.util.UUID;

/**
 * Immutable data carriers for the BungeeCord/proxy network layer.
 * All state lives in the shared SQL database; these are read views.
 */
public final class NetworkModels {

    private NetworkModels() { }

    /** A backend server registered in aegis_network_servers. */
    public record NetworkServer(
            String serverName,
            String displayName,
            String pluginVersion,
            int onlinePlayers,
            long lastSeen,
            String worldRules) {

        public String label() {
            return displayName != null && !displayName.isBlank() ? displayName : serverName;
        }

        public boolean isOnline(long offlineAfterMs) {
            return System.currentTimeMillis() - lastSeen <= Math.max(1L, offlineAfterMs);
        }

        /** Online check against a normalized (DB-clock) reference time. */
        public boolean isOnlineAt(long referenceNow, long offlineAfterMs) {
            return referenceNow - lastSeen <= Math.max(1L, offlineAfterMs);
        }
    }

    /** A pending cross-server arrival written before a proxy hop. */
    public record NetworkArrival(
            UUID playerUuid,
            String targetServer,
            ArrivalKind kind,
            UUID plotId,
            UUID beaconId,
            String world,
            double x, double y, double z,
            float yaw, float pitch,
            long issuedAt,
            long expiresAt,
            String payload) {

        /** Legacy shape (rows written before the payload column existed). */
        public NetworkArrival(UUID playerUuid, String targetServer, ArrivalKind kind,
                              UUID plotId, UUID beaconId, String world,
                              double x, double y, double z, float yaw, float pitch,
                              long issuedAt, long expiresAt) {
            this(playerUuid, targetServer, kind, plotId, beaconId, world,
                    x, y, z, yaw, pitch, issuedAt, expiresAt, null);
        }

        public enum ArrivalKind {
            PLOT_SPAWN,
            BEACON_PAD,
            SERVER_WARP,
            /** Plain server hop — land at the target world's spawn (or stored coords). */
            WORLD_SPAWN,
            /** Hop to join an arena run on the target backend; payload = "arenaId|originServer". */
            ARENA_JOIN,
            /** Hop to the arena staging zone on the target backend; payload = "|originServer". */
            ARENA_STAGING
        }

        public boolean isExpired() {
            return System.currentTimeMillis() > expiresAt;
        }

        /** Expiry check against a normalized (DB-clock) reference time. */
        public boolean isExpiredAt(long referenceNow) {
            return referenceNow > expiresAt;
        }
    }

    /** One row on the aegis_network_events bus (chat relay etc.). */
    public record NetworkEvent(
            long id,
            String originServer,
            String kind,
            String payload,
            long createdAt) { }

    /** An arena advertised by another backend in aegis_network_arenas. */
    public record RemoteArena(
            String serverName,
            String arenaId,
            String displayName,
            String mode,
            String presetId,
            int minPlayers,
            int maxPlayers,
            boolean enabled,
            int openRuns,
            int maxRuns,
            long lastSeen) {

        public String label() {
            return displayName != null && !displayName.isBlank() ? displayName : arenaId;
        }
    }
}
