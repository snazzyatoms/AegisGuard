package com.aegisguard.network;

import com.aegisguard.util.Log;
import com.aegisguard.AegisGuard;
import com.aegisguard.data.SQLDataStore;
import com.aegisguard.network.NetworkModels.NetworkArrival;
import com.aegisguard.network.NetworkModels.NetworkEvent;
import com.aegisguard.network.NetworkModels.NetworkServer;
import com.aegisguard.util.Safe;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * SQL access for the aegis_network_* tables. Every method borrows a pooled
 * connection from {@link SQLDataStore}; callers run these off the main thread
 * via the plugin scheduler's async helpers.
 */
public final class NetworkStore {

    /**
     * Bus/row format version. Receivers skip payloads and rows stamped with a
     * version they don't understand, so mixed-version backends (rolling
     * upgrades) degrade to "that event was ignored" instead of misreading it.
     * Bump when a payload/row shape changes incompatibly.
     */
    public static final int PROTOCOL_VERSION = 1;
    /** Hard cap on a bus payload — larger events are dropped at publish. */
    public static final int MAX_EVENT_PAYLOAD_CHARS = 8192;

    private final AegisGuard plugin;
    private final Log log;

    public NetworkStore(AegisGuard plugin) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "NetworkStore");
    }

    private Connection conn() throws SQLException {
        if (!(plugin.store() instanceof SQLDataStore sql)) {
            throw new SQLException("Network store requires SQLDataStore");
        }
        return sql.getConnection();
    }

    // ------------------------------------------------------------------
    // Server registry
    // ------------------------------------------------------------------

    /**
     * Heartbeat the registry row for {@code serverName}.
     *
     * Before overwriting, checks whether a DIFFERENT live {@code instanceId} was
     * seen within {@code freshWindowMs} — the symptom of two backends cloned
     * with the same {@code network.server_name}. Returns {@code true} when this
     * instance should yield (the foreign instance sorts lower, so exactly one
     * survivor keeps the name and the loser stops heartbeating).
     */
    public boolean heartbeat(String serverName, String displayName, String version,
                             int onlinePlayers, String instanceId, long freshWindowMs,
                             String worldRules) {
        // last_seen uses the DATABASE clock — every backend shares one DB, so
        // it is the canonical time reference and backend clock skew cannot
        // make a live server look offline.
        String sql = "REPLACE INTO aegis_network_servers " +
                "(server_name, display_name, plugin_version, online_players, instance_id, last_seen, world_rules) " +
                "VALUES (?,?,?,?,?, UNIX_TIMESTAMP(NOW(3))*1000, ?)";
        try (Connection c = conn()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT instance_id, last_seen, UNIX_TIMESTAMP(NOW(3))*1000 " +
                            "FROM aegis_network_servers WHERE server_name = ?")) {
                ps.setString(1, serverName);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        String other = rs.getString(1);
                        long lastSeen = rs.getLong(2);
                        long dbNow = rs.getLong(3);
                        if (other != null && !other.equals(instanceId)
                                && dbNow - lastSeen < freshWindowMs
                                && other.compareTo(instanceId) < 0) {
                            markOk();
                            return true; // a live foreign instance owns this name — we yield
                        }
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, serverName);
                ps.setString(2, displayName);
                ps.setString(3, version);
                ps.setInt(4, onlinePlayers);
                ps.setString(5, instanceId);
                ps.setString(6, worldRules == null ? "" : worldRules);
                ps.executeUpdate();
            }
            markOk();
        } catch (SQLException e) {
            log("heartbeat", e);
        }
        return false;
    }

    /**
     * Current time in milliseconds, measured by the shared database server, or
     * {@code null} when the query fails — callers keep their last known offset
     * instead of snapping to a possibly-skewed local clock on a DB blip.
     */
    public Long dbNowMillis() {
        try (Connection c = conn();
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT UNIX_TIMESTAMP(NOW(3))*1000")) {
            if (rs.next()) {
                markOk();
                return rs.getLong(1);
            }
        } catch (SQLException e) {
            log("db now", e);
        }
        return null;
    }

    /** Registry snapshot, or {@code null} on failure so callers keep the last good list. */
    public List<NetworkServer> servers() {
        List<NetworkServer> out = new ArrayList<>();
        try (Connection c = conn();
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT * FROM aegis_network_servers")) {
            while (rs.next()) {
                out.add(new NetworkServer(
                        rs.getString("server_name"),
                        rs.getString("display_name"),
                        rs.getString("plugin_version"),
                        rs.getInt("online_players"),
                        rs.getLong("last_seen"),
                        rs.getString("world_rules")));
            }
            markOk();
        } catch (SQLException e) {
            log("list servers", e);
            return null;
        }
        return out;
    }

    /**
     * Remove this backend from the registry on clean shutdown. The delete is
     * conditioned on OUR instance id — a backend that lost a duplicate-name
     * conflict (or a stale row from a previous boot) never deletes a live
     * successor's row.
     */
    public void deregisterServer(String serverName, String instanceId) {
        if (serverName == null || serverName.isBlank()) return;
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
                "DELETE FROM aegis_network_servers WHERE server_name = ? AND instance_id = ?")) {
            ps.setString(1, serverName);
            ps.setString(2, instanceId);
            ps.executeUpdate();
            markOk();
        } catch (SQLException e) {
            log("deregister server", e);
        }
    }

    // ------------------------------------------------------------------
    // Arena catalog (aegis_network_arenas) — hosts publish, others read
    // ------------------------------------------------------------------

    /**
     * Upsert this backend's arena catalog. {@code rows} carries the arenas that
     * should currently be advertised; ids absent from the list are pruned so a
     * disabled/deleted arena disappears on the next heartbeat.
     */
    public void publishArenas(String serverName, List<NetworkModels.RemoteArena> rows) {
        if (serverName == null || serverName.isBlank()) return;
        List<NetworkModels.RemoteArena> safe = rows == null ? List.of() : rows;
        String upsert = "REPLACE INTO aegis_network_arenas " +
                "(server_name, arena_id, display_name, mode, preset_id, min_players, max_players, " +
                " enabled, open_runs, max_runs, last_seen) " +
                "VALUES (?,?,?,?,?,?,?,?,?,?, UNIX_TIMESTAMP(NOW(3))*1000)";
        try (Connection c = conn()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement(upsert)) {
                for (NetworkModels.RemoteArena a : safe) {
                    if (a == null || !isValidArenaId(a.arenaId())) continue;
                    ps.setString(1, serverName);
                    ps.setString(2, a.arenaId());
                    ps.setString(3, a.displayName());
                    ps.setString(4, a.mode());
                    ps.setString(5, a.presetId());
                    ps.setInt(6, a.minPlayers());
                    ps.setInt(7, a.maxPlayers());
                    ps.setBoolean(8, a.enabled());
                    ps.setInt(9, a.openRuns());
                    ps.setInt(10, a.maxRuns());
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            if (safe.isEmpty()) {
                try (PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM aegis_network_arenas WHERE server_name = ?")) {
                    ps.setString(1, serverName);
                    ps.executeUpdate();
                }
            } else {
                List<String> ids = new ArrayList<>();
                for (NetworkModels.RemoteArena a : safe) {
                    if (a != null && isValidArenaId(a.arenaId())) ids.add(a.arenaId());
                }
                if (!ids.isEmpty()) {
                    // Fully parameterized NOT IN — arena ids are never spliced
                    // into the SQL text.
                    String placeholders = String.join(", ", java.util.Collections.nCopies(ids.size(), "?"));
                    try (PreparedStatement ps = c.prepareStatement(
                            "DELETE FROM aegis_network_arenas WHERE server_name = ? AND arena_id NOT IN (" + placeholders + ")")) {
                        ps.setString(1, serverName);
                        for (int i = 0; i < ids.size(); i++) ps.setString(i + 2, ids.get(i));
                        ps.executeUpdate();
                    }
                }
            }
            c.commit();
            c.setAutoCommit(true);
        } catch (SQLException e) {
            log("publish arenas", e);
        }
    }

    /** Arena ids are slugs — lowercase letters, digits, underscore, hyphen. */
    public static boolean isValidArenaId(String id) {
        if (id == null || id.isEmpty() || id.length() > 64) return false;
        for (char c : id.toCharArray()) {
            if (!(c >= 'a' && c <= 'z') && !(c >= '0' && c <= '9') && c != '_' && c != '-') {
                return false;
            }
        }
        return true;
    }

    /** Arenas advertised by OTHER backends (enabled only; caller filters freshness). */
    public List<NetworkModels.RemoteArena> remoteArenas(String localServer) {
        List<NetworkModels.RemoteArena> out = new ArrayList<>();
        String sql = localServer != null
                ? "SELECT * FROM aegis_network_arenas WHERE enabled = 1 AND server_name <> ?"
                : "SELECT * FROM aegis_network_arenas WHERE enabled = 1";
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(sql)) {
            if (localServer != null) ps.setString(1, localServer);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new NetworkModels.RemoteArena(
                            rs.getString("server_name"),
                            rs.getString("arena_id"),
                            rs.getString("display_name"),
                            rs.getString("mode"),
                            rs.getString("preset_id"),
                            rs.getInt("min_players"),
                            rs.getInt("max_players"),
                            rs.getBoolean("enabled"),
                            rs.getInt("open_runs"),
                            rs.getInt("max_runs"),
                            rs.getLong("last_seen")));
                }
            }
        } catch (SQLException e) {
            log("remote arenas", e);
        }
        return out;
    }

    /** Remove this backend's arena advertisements (shutdown / module off). */
    public void clearOwnArenas(String serverName) {
        if (serverName == null || serverName.isBlank()) return;
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
                "DELETE FROM aegis_network_arenas WHERE server_name = ?")) {
            ps.setString(1, serverName);
            ps.executeUpdate();
        } catch (SQLException e) {
            log("clear arenas", e);
        }
    }

    // ------------------------------------------------------------------
    // Pending arrivals
    // ------------------------------------------------------------------

    /**
     * Commit the pending-arrival row. Returns {@code true} only when the row is
     * durable — callers must NOT send the proxy hop on failure, or the player
     * lands at the destination's default spawn with no handoff waiting.
     */
    public boolean writeArrival(NetworkArrival arrival) {
        // issued_at/expires_at stamped by the DB clock; the TTL comes from the
        // model delta so consumers on any backend compare like-for-like times.
        String sql = "REPLACE INTO aegis_network_arrivals " +
                "(player_uuid, target_server, kind, plot_id, beacon_id, world, x, y, z, yaw, pitch, payload, schema_version, issued_at, expires_at) " +
                "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?, UNIX_TIMESTAMP(NOW(3))*1000, UNIX_TIMESTAMP(NOW(3))*1000 + ?)";
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, arrival.playerUuid().toString());
            ps.setString(2, arrival.targetServer());
            ps.setString(3, arrival.kind().name());
            ps.setString(4, arrival.plotId() != null ? arrival.plotId().toString() : null);
            ps.setString(5, arrival.beaconId() != null ? arrival.beaconId().toString() : null);
            ps.setString(6, arrival.world());
            ps.setDouble(7, arrival.x());
            ps.setDouble(8, arrival.y());
            ps.setDouble(9, arrival.z());
            ps.setFloat(10, arrival.yaw());
            ps.setFloat(11, arrival.pitch());
            ps.setString(12, arrival.payload());
            ps.setInt(13, PROTOCOL_VERSION);
            ps.setLong(14, Math.max(0L, arrival.expiresAt() - arrival.issuedAt()));
            ps.executeUpdate();
            markOk();
            return true;
        } catch (SQLException e) {
            log("write arrival", e);
            return false;
        }
    }

    /** Drop a pending arrival — used when a hop is abandoned after the write. */
    public void deleteArrival(UUID playerUuid) {
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
                "DELETE FROM aegis_network_arrivals WHERE player_uuid = ?")) {
            ps.setString(1, playerUuid.toString());
            ps.executeUpdate();
            markOk();
        } catch (SQLException e) {
            log("delete arrival", e);
        }
    }

    /**
     * Read-and-delete the pending arrival for a joining player (one-shot), but
     * ONLY when it targets this backend. A foreign-target arrival is returned
     * for inspection yet left in the table so the correct server can consume
     * it — no delete-then-requeue window to lose the row in.
     */
    public NetworkArrival consumeArrival(UUID playerUuid, String localServer) {
        NetworkArrival found = null;
        try (Connection c = conn()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT * FROM aegis_network_arrivals WHERE player_uuid = ?")) {
                ps.setString(1, playerUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        found = readArrival(rs);
                    }
                }
            }
            if (found == null) return null;
            boolean ours = localServer == null
                    || found.targetServer() == null
                    || found.targetServer().equalsIgnoreCase(localServer);
            if (!ours) return found;
            try (PreparedStatement del = c.prepareStatement(
                    "DELETE FROM aegis_network_arrivals WHERE player_uuid = ? AND expires_at = ?")) {
                del.setString(1, playerUuid.toString());
                del.setLong(2, found.expiresAt());
                if (del.executeUpdate() == 0) {
                    // Another backend claimed the row between our SELECT and
                    // DELETE (e.g. the refund sweep) — it owns settlement now.
                    return null;
                }
            }
        } catch (SQLException e) {
            log("consume arrival", e);
        }
        return found;
    }

    public int countPendingArrivals() {
        try (Connection c = conn();
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM aegis_network_arrivals")) {
            if (rs.next()) return rs.getInt(1);
        } catch (SQLException e) {
            log("count arrivals", e);
        }
        return 0;
    }

    /** Expired arrival rows, read before pruning so callers can settle paid fees. */
    public List<NetworkArrival> expiredArrivals() {
        List<NetworkArrival> out = new ArrayList<>();
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
                "SELECT * FROM aegis_network_arrivals WHERE expires_at < UNIX_TIMESTAMP(NOW(3))*1000")) {
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    NetworkArrival a = readArrival(rs);
                    if (a != null) out.add(a);
                }
            }
        } catch (SQLException e) {
            log("expired arrivals", e);
        }
        return out;
    }

    /**
     * Atomically claim one expired arrival row for settlement. Exactly one
     * caller across all backends wins the delete; only the winner may refund.
     */
    public boolean claimExpiredArrival(UUID playerUuid, long expiresAt) {
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
                "DELETE FROM aegis_network_arrivals WHERE player_uuid = ? AND expires_at = ?")) {
            ps.setString(1, playerUuid.toString());
            ps.setLong(2, expiresAt);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            log("claim arrival", e);
            return false;
        }
    }

    public void pruneExpiredArrivals() {
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
                "DELETE FROM aegis_network_arrivals WHERE expires_at < UNIX_TIMESTAMP(NOW(3))*1000"
                        + " AND (payload IS NULL OR payload NOT LIKE 'padfee:%')")) {
            ps.executeUpdate();
        } catch (SQLException e) {
            log("prune arrivals", e);
        }
    }

    private NetworkArrival readArrival(ResultSet rs) throws SQLException {
        String plot = rs.getString("plot_id");
        String beacon = rs.getString("beacon_id");
        NetworkArrival.ArrivalKind kind;
        try {
            kind = NetworkArrival.ArrivalKind.valueOf(rs.getString("kind"));
        } catch (Exception t) {
            kind = NetworkArrival.ArrivalKind.PLOT_SPAWN;
        }
        return new NetworkArrival(
                UUID.fromString(rs.getString("player_uuid")),
                rs.getString("target_server"),
                kind,
                plot != null ? UUID.fromString(plot) : null,
                beacon != null ? UUID.fromString(beacon) : null,
                rs.getString("world"),
                rs.getDouble("x"), rs.getDouble("y"), rs.getDouble("z"),
                rs.getFloat("yaw"), rs.getFloat("pitch"),
                rs.getLong("issued_at"), rs.getLong("expires_at"),
                rs.getString("payload"));
    }

    // ------------------------------------------------------------------
    // Event bus (chat relay + future network signals)
    // ------------------------------------------------------------------

    public void publishEvent(String originServer, String kind, String payload) {
        // Publish-time size cap (#80.6): an oversized payload would never be
        // delivered anyway (receivers cap reads), so fail loudly here.
        if (payload == null || payload.length() > MAX_EVENT_PAYLOAD_CHARS) {
            log.warn("log_netstore_event_dropped", "Dropped {KIND} event: payload {SIZE} exceeds {MAX}", "KIND", kind, "SIZE", payload == null ? "null" : payload.length() + " chars", "MAX", String.valueOf(MAX_EVENT_PAYLOAD_CHARS));
            return;
        }
        String sql = "INSERT INTO aegis_network_events (origin_server, kind, payload, created_at) " +
                "VALUES (?,?,?, UNIX_TIMESTAMP(NOW(3))*1000)";
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, originServer);
            ps.setString(2, kind);
            ps.setString(3, payload);
            ps.executeUpdate();
        } catch (SQLException e) {
            log("publish event", e);
        }
    }

    // ------------------------------------------------------------------
    // Per-backend bus cursor (#80.5) — survives restarts so a backend that
    // was offline resumes where it stopped instead of skipping events.
    // ------------------------------------------------------------------

    public long loadEventCursor(String serverName) {
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
                "SELECT last_seen_id FROM aegis_network_cursors WHERE server_name = ?")) {
            ps.setString(1, serverName);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return rs.getLong(1);
            }
        } catch (SQLException e) {
            log("load cursor", e);
        }
        return -1L;
    }

    public void saveEventCursor(String serverName, long lastSeenId) {
        String sql = "REPLACE INTO aegis_network_cursors (server_name, last_seen_id) VALUES (?,?)";
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, serverName);
            ps.setLong(2, lastSeenId);
            ps.executeUpdate();
        } catch (SQLException e) {
            log("save cursor", e);
        }
    }

    /** Events with id &gt; cursor, oldest first. */
    public List<NetworkEvent> eventsAfter(long cursor) {
        List<NetworkEvent> out = new ArrayList<>();
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
                "SELECT * FROM aegis_network_events WHERE id > ? ORDER BY id ASC LIMIT 500")) {
            ps.setLong(1, cursor);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new NetworkEvent(
                            rs.getLong("id"),
                            rs.getString("origin_server"),
                            rs.getString("kind"),
                            rs.getString("payload"),
                            rs.getLong("created_at")));
                }
            }
        } catch (SQLException e) {
            log("poll events", e);
        }
        return out;
    }

    public void pruneEvents(long olderThanMs) {
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
                "DELETE FROM aegis_network_events WHERE created_at < UNIX_TIMESTAMP(NOW(3))*1000 - ?")) {
            ps.setLong(1, Math.max(60_000L, olderThanMs));
            ps.executeUpdate();
        } catch (SQLException e) {
            log("prune events", e);
        }
    }

    // ------------------------------------------------------------------
    // Shared player data (claim blocks + settings blob)
    // ------------------------------------------------------------------

    /**
     * The player's shared-data blob, or {@code null} when they have no row.
     * Throws on failure — callers must distinguish "new to the network" from
     * "could not read", since treating an error as a new player and pushing
     * would REPLACE the live row with near-empty defaults.
     */
    public String loadPlayerData(UUID playerUuid) throws SQLException {
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
                "SELECT data FROM aegis_player_data WHERE player_uuid = ?")) {
            ps.setString(1, playerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                markOk();
                if (rs.next()) return rs.getString("data");
            }
        } catch (SQLException e) {
            log("load player data", e);
            throw e;
        }
        return null;
    }

    /** Shared-data row: blob + optimistic-concurrency version + DB-clock update time. */
    public record PlayerDataRow(String data, long version, long updatedAt) { }

    /** Outcome of a version-conditional write. */
    public enum SaveResult { WROTE, CONFLICT, FAILED }

    /**
     * Read the player's shared row (blob + version + DB-clock timestamp), or
     * {@code null} when they have none. Throws on failure so callers never
     * treat an error as a brand-new player.
     */
    public PlayerDataRow loadPlayerDataRow(UUID playerUuid) throws SQLException {
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
                "SELECT data, version, updated_at FROM aegis_player_data WHERE player_uuid = ?")) {
            ps.setString(1, playerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                markOk();
                if (rs.next()) {
                    return new PlayerDataRow(rs.getString("data"),
                            rs.getLong("version"), rs.getLong("updated_at"));
                }
            }
        } catch (SQLException e) {
            log("load player data", e);
            throw e;
        }
        return null;
    }

    /**
     * Version-conditional write: the UPDATE only lands when the row still has
     * the version the caller pulled (or inserts when absent). Returns
     * {@link SaveResult#CONFLICT} when a newer write beat us — the caller must
     * re-pull and merge instead of overwriting. A pre-version row (version
     * NULL/0) accepts a write expecting 0 or the null-equivalent.
     */
    public SaveResult savePlayerData(UUID playerUuid, String data, long expectedVersion) {
        try (Connection c = conn()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE aegis_player_data SET data=?, version=COALESCE(version,0)+1, " +
                            "schema_version=" + PROTOCOL_VERSION + ", " +
                            "updated_at=UNIX_TIMESTAMP(NOW(3))*1000 " +
                            "WHERE player_uuid=? AND COALESCE(version,0)=?")) {
                ps.setString(1, data);
                ps.setString(2, playerUuid.toString());
                ps.setLong(3, expectedVersion);
                if (ps.executeUpdate() > 0) {
                    markOk();
                    return SaveResult.WROTE;
                }
            }
            // 0 rows: either absent (insert) or a newer version won (conflict).
            try (PreparedStatement ins = c.prepareStatement(
                    "INSERT INTO aegis_player_data (player_uuid, data, version, schema_version, updated_at) " +
                            "VALUES (?,?,1," + PROTOCOL_VERSION + ", UNIX_TIMESTAMP(NOW(3))*1000)")) {
                ins.setString(1, playerUuid.toString());
                ins.setString(2, data);
                try {
                    ins.executeUpdate();
                    markOk();
                    return SaveResult.WROTE;
                } catch (SQLException dup) {
                    return SaveResult.CONFLICT;
                }
            }
        } catch (SQLException e) {
            log("save player data", e);
            return SaveResult.FAILED;
        }
    }

    // ------------------------------------------------------------------
    // Remote beacons (cross-server pad links/hops)
    // ------------------------------------------------------------------

    /** A teleport-pad row read from the shared table, owned by any backend. */
    public record RemoteBeacon(UUID beaconId, String server, UUID plotId, String world,
                               double x, double y, double z, float yaw, float pitch,
                               String name, boolean enabled, boolean publicAccess) { }

    /** Look up a pad row by id in the shared table regardless of owning server. */
    public RemoteBeacon findBeacon(UUID beaconId) {
        if (beaconId == null) return null;
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
                "SELECT beacon_id, server, plot_id, world, x, y, z, yaw, pitch, name, enabled, public_access " +
                "FROM aegis_teleport_beacons WHERE beacon_id = ?")) {
            ps.setString(1, beaconId.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return readRemoteBeacon(rs);
            }
        } catch (SQLException e) {
            log("find beacon", e);
        }
        return null;
    }

    /**
     * Every pad on OTHER backends that a local pad may link to: enabled and
     * public_access only — private pads stay link-local.
     */
    public List<RemoteBeacon> remotePublicBeacons(String localServer) {
        List<RemoteBeacon> out = new ArrayList<>();
        String sql = localServer != null
                ? "SELECT beacon_id, server, plot_id, world, x, y, z, yaw, pitch, name, enabled, public_access " +
                  "FROM aegis_teleport_beacons WHERE enabled = 1 AND public_access = 1 AND server <> ?"
                : "SELECT beacon_id, server, plot_id, world, x, y, z, yaw, pitch, name, enabled, public_access " +
                  "FROM aegis_teleport_beacons WHERE enabled = 1 AND public_access = 1";
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(sql)) {
            if (localServer != null) ps.setString(1, localServer);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    RemoteBeacon b = readRemoteBeacon(rs);
                    if (b != null) out.add(b);
                }
            }
        } catch (SQLException e) {
            log("remote beacons", e);
        }
        return out;
    }

    /** Clear inbound links to a deleted pad — also pads owned by other backends. */
    public void clearInboundBeaconLinks(UUID beaconId) {
        if (beaconId == null) return;
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
                "UPDATE aegis_teleport_beacons SET linked_id = NULL WHERE linked_id = ?")) {
            ps.setString(1, beaconId.toString());
            ps.executeUpdate();
        } catch (SQLException e) {
            log("clear inbound beacon links", e);
        }
    }

    private RemoteBeacon readRemoteBeacon(ResultSet rs) throws SQLException {
        return new RemoteBeacon(
                parseUuid(rs.getString("beacon_id")),
                rs.getString("server"),
                parseUuid(rs.getString("plot_id")),
                rs.getString("world"),
                rs.getDouble("x"), rs.getDouble("y"), rs.getDouble("z"),
                rs.getFloat("yaw"), rs.getFloat("pitch"),
                rs.getString("name"),
                rs.getBoolean("enabled"),
                rs.getBoolean("public_access"));
    }

    // ------------------------------------------------------------------
    // Alliance / group roster sync
    // ------------------------------------------------------------------

    /**
     * Sync a full alliance meta+roster snapshot, conditional on
     * {@code expectedRev}: the row only moves when its stored rev is at or
     * below what the caller last pulled, so a stale backend can't overwrite
     * newer roster state. Returns {@link SaveResult}; on CONFLICT the caller
     * must re-pull and merge instead of rewriting.
     */
    public SaveResult syncAlliance(UUID allianceId, String name, UUID leader, String chatTitle,
                                   long createdAt, Set<UUID> members, long expectedRev) {
        long newRev = expectedRev + 1;
        try (Connection c = conn()) {
            boolean prevAuto = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                int updated;
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE aegis_network_alliances SET name=?, leader_uuid=?, chat_title=?, " +
                                "updated_at=?, rev=COALESCE(rev,0)+1 " +
                                "WHERE alliance_id=? AND COALESCE(rev,0)<=?")) {
                    ps.setString(1, name);
                    ps.setString(2, leader != null ? leader.toString() : null);
                    ps.setString(3, chatTitle);
                    ps.setLong(4, System.currentTimeMillis());
                    ps.setString(5, allianceId.toString());
                    ps.setLong(6, expectedRev);
                    updated = ps.executeUpdate();
                }
                if (updated == 0) {
                    // Absent row or newer rev — try INSERT; a duplicate key
                    // means someone else's write won the race.
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO aegis_network_alliances " +
                                    "(alliance_id, name, leader_uuid, chat_title, created_at, updated_at, rev) " +
                                    "VALUES (?,?,?,?,?,?,?)")) {
                        ps.setString(1, allianceId.toString());
                        ps.setString(2, name);
                        ps.setString(3, leader != null ? leader.toString() : null);
                        ps.setString(4, chatTitle);
                        ps.setLong(5, createdAt);
                        ps.setLong(6, System.currentTimeMillis());
                        ps.setLong(7, Math.max(1L, newRev));
                        try {
                            ps.executeUpdate();
                        } catch (SQLException dup) {
                            c.rollback();
                            return SaveResult.CONFLICT;
                        }
                    }
                }
                try (PreparedStatement del = c.prepareStatement(
                        "DELETE FROM aegis_network_alliance_members WHERE alliance_id = ?")) {
                    del.setString(1, allianceId.toString());
                    del.executeUpdate();
                }
                if (members != null) {
                    try (PreparedStatement ins = c.prepareStatement(
                            "INSERT INTO aegis_network_alliance_members (alliance_id, member_uuid, joined_at) VALUES (?,?,?)")) {
                        for (UUID member : members) {
                            if (member == null) continue;
                            ins.setString(1, allianceId.toString());
                            ins.setString(2, member.toString());
                            ins.setLong(3, System.currentTimeMillis());
                            ins.addBatch();
                        }
                        ins.executeBatch();
                    }
                }
                c.commit();
                markOk();
                return SaveResult.WROTE;
            } catch (SQLException inner) {
                try { c.rollback(); } catch (SQLException e) { Safe.note("NetworkStore.rollback", e); }
                throw inner;
            } finally {
                c.setAutoCommit(prevAuto);
            }
        } catch (SQLException e) {
            log("sync alliance", e);
            return SaveResult.FAILED;
        }
    }

    /** Delete the alliance rows and leave a tombstone so a stale re-push can't resurrect it. */
    public void deleteAlliance(UUID allianceId) {
        writeTombstone("alliance", allianceId);
        try (Connection c = conn()) {
            try (PreparedStatement del = c.prepareStatement(
                    "DELETE FROM aegis_network_alliance_members WHERE alliance_id = ?")) {
                del.setString(1, allianceId.toString());
                del.executeUpdate();
            }
            try (PreparedStatement del = c.prepareStatement(
                    "DELETE FROM aegis_network_alliances WHERE alliance_id = ?")) {
                del.setString(1, allianceId.toString());
                del.executeUpdate();
            }
            markOk();
        } catch (SQLException e) {
            log("delete alliance", e);
        }
    }

    /** One alliance meta row [id, name, leader, chatTitle, createdAt, rev], or null. */
    public Object[] loadAlliance(UUID allianceId) {
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
                "SELECT * FROM aegis_network_alliances WHERE alliance_id = ?")) {
            ps.setString(1, allianceId.toString());
            try (ResultSet rs = ps.executeQuery()) {
                markOk();
                if (rs.next()) {
                    return new Object[]{
                            UUID.fromString(rs.getString("alliance_id")),
                            rs.getString("name"),
                            parseUuid(rs.getString("leader_uuid")),
                            rs.getString("chat_title"),
                            rs.getLong("created_at"),
                            rs.getLong("rev")};
                }
            }
        } catch (SQLException e) {
            log("load alliance", e);
        }
        return null;
    }

    /** One group meta row [id, name, leader, chatTitle, createdAt, rev], or null. */
    public Object[] loadGroup(UUID groupId) {
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
                "SELECT * FROM aegis_network_groups WHERE group_id = ?")) {
            ps.setString(1, groupId.toString());
            try (ResultSet rs = ps.executeQuery()) {
                markOk();
                if (rs.next()) {
                    return new Object[]{
                            UUID.fromString(rs.getString("group_id")),
                            rs.getString("name"),
                            parseUuid(rs.getString("leader_uuid")),
                            rs.getString("chat_title"),
                            rs.getLong("created_at"),
                            rs.getLong("rev")};
                }
            }
        } catch (SQLException e) {
            log("load group", e);
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Social tombstones — deletions survive the boot-time re-push
    // ------------------------------------------------------------------

    public void writeTombstone(String kind, UUID entityId) {
        if (kind == null || entityId == null) return;
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
                "REPLACE INTO aegis_network_social_tombstones (kind, entity_id, deleted_at) VALUES (?,?,?)")) {
            ps.setString(1, kind);
            ps.setString(2, entityId.toString());
            ps.setLong(3, System.currentTimeMillis());
            ps.executeUpdate();
            markOk();
        } catch (SQLException e) {
            log("write tombstone", e);
        }
    }

    /** Ids deleted on ANY backend — rows and re-pushes for these must not resurrect them. */
    public Set<UUID> loadTombstones(String kind) {
        Set<UUID> out = new java.util.HashSet<>();
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
                "SELECT entity_id FROM aegis_network_social_tombstones WHERE kind = ?")) {
            ps.setString(1, kind);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID id = parseUuid(rs.getString(1));
                    if (id != null) out.add(id);
                }
            }
            markOk();
        } catch (SQLException e) {
            log("load tombstones", e);
            return null;
        }
        return out;
    }

    public void pruneTombstones(long olderThanMs) {
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
                "DELETE FROM aegis_network_social_tombstones WHERE deleted_at < ?")) {
            ps.setLong(1, System.currentTimeMillis() - Math.max(86_400_000L, olderThanMs));
            ps.executeUpdate();
        } catch (SQLException e) {
            log("prune tombstones", e);
        }
    }

    /** All alliance meta rows: [id, name, leaderUuid, chatTitle, createdAt] — {@code null} on failure. */
    public List<Object[]> loadAlliances() {
        List<Object[]> out = new ArrayList<>();
        try (Connection c = conn(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT * FROM aegis_network_alliances")) {
            while (rs.next()) {
                out.add(new Object[]{
                        UUID.fromString(rs.getString("alliance_id")),
                        rs.getString("name"),
                        parseUuid(rs.getString("leader_uuid")),
                        rs.getString("chat_title"),
                        rs.getLong("created_at"),
                        rs.getLong("rev")});
            }
            markOk();
        } catch (SQLException e) {
            log("load alliances", e);
            return null;
        }
        return out;
    }

    public Set<UUID> loadAllianceMembers(UUID allianceId) {
        Set<UUID> out = new LinkedHashSet<>();
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
                "SELECT member_uuid FROM aegis_network_alliance_members WHERE alliance_id = ?")) {
            ps.setString(1, allianceId.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(UUID.fromString(rs.getString(1)));
            }
        } catch (SQLException e) {
            log("load alliance members", e);
        }
        return out;
    }

    /** Group counterpart of {@link #syncAlliance} — conditional on {@code expectedRev}. */
    public SaveResult syncGroup(UUID groupId, String name, UUID leader, String chatTitle,
                                long createdAt, Set<UUID> members, long expectedRev) {
        try (Connection c = conn()) {
            boolean prevAuto = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                int updated;
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE aegis_network_groups SET name=?, leader_uuid=?, chat_title=?, " +
                                "updated_at=?, rev=COALESCE(rev,0)+1 " +
                                "WHERE group_id=? AND COALESCE(rev,0)<=?")) {
                    ps.setString(1, name);
                    ps.setString(2, leader != null ? leader.toString() : null);
                    ps.setString(3, chatTitle);
                    ps.setLong(4, System.currentTimeMillis());
                    ps.setString(5, groupId.toString());
                    ps.setLong(6, expectedRev);
                    updated = ps.executeUpdate();
                }
                if (updated == 0) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO aegis_network_groups " +
                                    "(group_id, name, leader_uuid, chat_title, created_at, updated_at, rev) " +
                                    "VALUES (?,?,?,?,?,?,?)")) {
                        ps.setString(1, groupId.toString());
                        ps.setString(2, name);
                        ps.setString(3, leader != null ? leader.toString() : null);
                        ps.setString(4, chatTitle);
                        ps.setLong(5, createdAt);
                        ps.setLong(6, System.currentTimeMillis());
                        ps.setLong(7, Math.max(1L, expectedRev + 1));
                        try {
                            ps.executeUpdate();
                        } catch (SQLException dup) {
                            c.rollback();
                            return SaveResult.CONFLICT;
                        }
                    }
                }
                try (PreparedStatement del = c.prepareStatement(
                        "DELETE FROM aegis_network_group_members WHERE group_id = ?")) {
                    del.setString(1, groupId.toString());
                    del.executeUpdate();
                }
                if (members != null) {
                    try (PreparedStatement ins = c.prepareStatement(
                            "INSERT INTO aegis_network_group_members (group_id, member_uuid, joined_at) VALUES (?,?,?)")) {
                        for (UUID member : members) {
                            if (member == null) continue;
                            ins.setString(1, groupId.toString());
                            ins.setString(2, member.toString());
                            ins.setLong(3, System.currentTimeMillis());
                            ins.addBatch();
                        }
                        ins.executeBatch();
                    }
                }
                c.commit();
                markOk();
                return SaveResult.WROTE;
            } catch (SQLException inner) {
                try { c.rollback(); } catch (SQLException e) { Safe.note("NetworkStore.rollback", e); }
                throw inner;
            } finally {
                c.setAutoCommit(prevAuto);
            }
        } catch (SQLException e) {
            log("sync group", e);
            return SaveResult.FAILED;
        }
    }

    public void deleteGroup(UUID groupId) {
        writeTombstone("group", groupId);
        try (Connection c = conn()) {
            try (PreparedStatement del = c.prepareStatement(
                    "DELETE FROM aegis_network_group_members WHERE group_id = ?")) {
                del.setString(1, groupId.toString());
                del.executeUpdate();
            }
            try (PreparedStatement del = c.prepareStatement(
                    "DELETE FROM aegis_network_groups WHERE group_id = ?")) {
                del.setString(1, groupId.toString());
                del.executeUpdate();
            }
            markOk();
        } catch (SQLException e) {
            log("delete group", e);
        }
    }

    /** All group meta rows — {@code null} on failure so callers skip merge/re-push. */
    public List<Object[]> loadGroups() {
        List<Object[]> out = new ArrayList<>();
        try (Connection c = conn(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT * FROM aegis_network_groups")) {
            while (rs.next()) {
                out.add(new Object[]{
                        UUID.fromString(rs.getString("group_id")),
                        rs.getString("name"),
                        parseUuid(rs.getString("leader_uuid")),
                        rs.getString("chat_title"),
                        rs.getLong("created_at"),
                        rs.getLong("rev")});
            }
            markOk();
        } catch (SQLException e) {
            log("load groups", e);
            return null;
        }
        return out;
    }

    public Set<UUID> loadGroupMembers(UUID groupId) {
        Set<UUID> out = new LinkedHashSet<>();
        try (Connection c = conn(); PreparedStatement ps = c.prepareStatement(
                "SELECT member_uuid FROM aegis_network_group_members WHERE group_id = ?")) {
            ps.setString(1, groupId.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(UUID.fromString(rs.getString(1)));
            }
        } catch (SQLException e) {
            log("load group members", e);
        }
        return out;
    }

    private UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try { return UUID.fromString(raw); } catch (IllegalArgumentException e) { return null; }
    }

    // SQL failures surface at WARNING (rate-limited per operation) instead of
    // hidden FINE — a DB blip should be visible in the console, and every read
    // that fails returns null so callers keep their last good data rather than
    // treating "error" as "empty".
    private final java.util.concurrent.ConcurrentHashMap<String, Long> lastWarnAt = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicInteger consecutiveFailures = new java.util.concurrent.atomic.AtomicInteger();
    private volatile long lastFailureAt = 0L;
    private volatile long lastSuccessAt = 0L;
    private volatile String lastFailurePhase = null;
    private static final long WARN_INTERVAL_MS = 60_000L;

    private void markOk() {
        consecutiveFailures.set(0);
        lastSuccessAt = System.currentTimeMillis();
    }

    private void log(String phase, SQLException e) {
        long now = System.currentTimeMillis();
        lastFailureAt = now;
        lastFailurePhase = phase;
        int failures = consecutiveFailures.incrementAndGet();
        Long last = lastWarnAt.get(phase);
        if (last == null || now - last >= WARN_INTERVAL_MS) {
            lastWarnAt.put(phase, now);
            log.warn("log_netstore_phase_failed", "{PHASE} failed (consecutive failures: {FAILURES}): {ERROR}", e, "PHASE", phase, "FAILURES", String.valueOf(failures));
        } else {
            log.fine("log_netstore_phase_failed_fine", "{PHASE} failed: {ERROR}", e, "PHASE", phase);
        }
    }

    /** Consecutive SQL failures since the last successful query — diagnostics surface this. */
    public int consecutiveFailures() { return consecutiveFailures.get(); }
    /** Epoch ms of the last SQL failure, or 0 if none this session. */
    public long lastFailureAt() { return lastFailureAt; }
    /** Which operation last failed (heartbeat, list servers, ...), or null. */
    public String lastFailurePhase() { return lastFailurePhase; }
    /** Epoch ms of the last successful query, or 0 if none this session. */
    public long lastSuccessAt() { return lastSuccessAt; }
}
