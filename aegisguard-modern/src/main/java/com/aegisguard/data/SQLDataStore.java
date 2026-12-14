package com.aegisguard.data;

import com.aegisguard.AegisGuard;
import com.aegisguard.util.Log;
import com.aegisguard.api.events.PlotDeleteEvent;
import com.aegisguard.flags.TriState;
import com.aegisguard.scheduler.AegisScheduler;
import com.aegisguard.util.Threads;
import com.aegisguard.util.Safe;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.ConfigurationSection;

import java.io.File;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * SQLDataStore (v1.2.4 hardened)
 * - MySQL/MariaDB/SQLite support.
 * - Immediate commits per plot save (crash resistant).
 * - Dedicated DB executor (NOT Bukkit scheduler) so writes survive disable/reload flow.
 * - shutdown() flushes pending work + sync saves + closes pool.
 *
 * HARDENING:
 * - NEVER NULL collections
 * - Set-backed owner cache
 * - Chunk index overlap checks
 * - Deduplicate by plotId to prevent ghosts
 * - "Stopping" mode runs saves inline (no dropped async tasks)
 */
public class SQLDataStore implements IDataStore {

    private final AegisGuard plugin;
    private final Log log;
    private HikariDataSource hikari;

    private final Map<UUID, Set<Plot>> plotsByOwner = new ConcurrentHashMap<>();

    // Bumped whenever plot membership changes; getAllPlots() rebuilds its dedupe
    // view only when the stamp moved, instead of allocating a new map per call.
    private final AtomicLong membershipStamp = new AtomicLong();
    private volatile Collection<Plot> allPlotsCache = null;
    private volatile long allPlotsCacheStamp = -1L;
    private final PlotChunkIndex chunkIndex = new PlotChunkIndex();

    /**
     * Plots owned by other backends in a shared-DB network (network.server tag
     * differs from this backend's network.server_name). They are intentionally
     * kept OUT of every live index — no local protection checks, claim limits,
     * upkeep, market, or mutation path may see them. Network-aware GUIs read
     * them through {@link #getNetworkPlots()} / {@link #getNetworkPlotById(UUID)}.
     */
    private final Map<UUID, Plot> remotePlots = new ConcurrentHashMap<>();

    private volatile boolean isDirty = false;
    private String storageType = "sqlite";

    // Hardcore async-survival layer
    private final ExecutorService dbExecutor;
    private final AtomicInteger pendingTasks = new AtomicInteger(0);
    private final Object pendingLock = new Object();
    private final AtomicBoolean stopping = new AtomicBoolean(false);
    private final Set<Long> wildernessRevertsInFlight = ConcurrentHashMap.newKeySet();

    private record WildernessRevertRow(long id, String worldName, int x, int y, int z, String materialName) { }

    // --- TABLES ---
    private static final String CREATE_PLOTS_TABLE =
            "CREATE TABLE IF NOT EXISTS aegis_plots (" +
                    " plot_id VARCHAR(36) PRIMARY KEY," +
                    " owner_uuid VARCHAR(36)," +
                    " owner_name VARCHAR(16)," +
                    " world VARCHAR(64)," +
                    " x1 INT, z1 INT," +
                    " x2 INT, z2 INT," +
                    " level INT," +
                    " xp DOUBLE," +
                    " last_upkeep BIGINT," +
                    " flags TEXT," +
                    " roles TEXT," +
                    " settings TEXT," +
                    " server VARCHAR(64)" +
                    " )";

    private static final String CREATE_ZONES_TABLE =
            "CREATE TABLE IF NOT EXISTS aegis_zones (" +
                    " zone_id VARCHAR(36) PRIMARY KEY," +
                    " plot_id VARCHAR(36)," +
                    " name VARCHAR(32)," +
                    " x1 INT, y1 INT, z1 INT," +
                    " x2 INT, y2 INT, z2 INT," +
                    " renter VARCHAR(36)," +
                    " price DOUBLE," +
                    " expires BIGINT" +
                    " )";

    private static final String CREATE_STALLS_TABLE =
            "CREATE TABLE IF NOT EXISTS aegis_stalls (" +
                    " stall_id VARCHAR(96) PRIMARY KEY," +
                    " plot_id VARCHAR(36)," +
                    " owner_uuid VARCHAR(36)," +
                    " owner_name VARCHAR(32)," +
                    " title VARCHAR(64)," +
                    " zone_name VARCHAR(32)," +
                    " chest_x INT, chest_y INT, chest_z INT," +
                    " sign_x INT, sign_y INT, sign_z INT," +
                    " created_at BIGINT" +
                    " )";

    private static final String CREATE_STALL_LISTINGS_TABLE =
            "CREATE TABLE IF NOT EXISTS aegis_stall_listings (" +
                    " stall_id VARCHAR(96)," +
                    " chest_slot INT," +
                    " price DOUBLE," +
                    " currency VARCHAR(24)," +
                    " bundle_amount INT," +
                    " PRIMARY KEY (stall_id, chest_slot)" +
                    " )";

    private static final String CREATE_ZONE_META_TABLE =
            "CREATE TABLE IF NOT EXISTS aegis_zone_meta (" +
                    " zone_key VARCHAR(160) PRIMARY KEY," +
                    " spawn_x DOUBLE," +
                    " spawn_y DOUBLE," +
                    " spawn_z DOUBLE," +
                    " hotel_mode BOOLEAN," +
                    " guest_visit BOOLEAN," +
                    " guest_interact BOOLEAN," +
                    " guest_containers BOOLEAN," +
                    " guest_build BOOLEAN" +
                    " )";

    private static final String CREATE_ZONE_GUESTS_TABLE =
            "CREATE TABLE IF NOT EXISTS aegis_zone_guests (" +
                    " zone_key VARCHAR(160)," +
                    " guest_uuid VARCHAR(36)," +
                    " PRIMARY KEY (zone_key, guest_uuid)" +
                    " )";

    private static final String UPSERT_PLOT =
            "REPLACE INTO aegis_plots " +
                    "(plot_id, owner_uuid, owner_name, world, x1, z1, x2, z2, level, xp, last_upkeep, flags, roles, settings, server) " +
                    "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";

    private static final String DELETE_PLOT =
            "DELETE FROM aegis_plots WHERE plot_id = ?";

    private static final String DELETE_PLOTS_BY_OWNER =
            "DELETE FROM aegis_plots WHERE owner_uuid = ?";

    private static final String SELECT_PLOT_IDS_BY_OWNER =
            "SELECT plot_id FROM aegis_plots WHERE owner_uuid = ?";

    private static final String DELETE_ZONES_BY_PLOT =
            "DELETE FROM aegis_zones WHERE plot_id = ?";

    private static final String INSERT_ZONE =
            "INSERT INTO aegis_zones " +
                    "(zone_id, plot_id, name, x1, y1, z1, x2, y2, z2, renter, price, expires) " +
                    "VALUES (?,?,?,?,?,?,?,?,?,?,?,?)";

    private static final String DELETE_STALLS_BY_PLOT =
            "DELETE FROM aegis_stalls WHERE plot_id = ?";

    private static final String INSERT_STALL =
            "INSERT INTO aegis_stalls " +
                    "(stall_id, plot_id, owner_uuid, owner_name, title, zone_name, chest_x, chest_y, chest_z, sign_x, sign_y, sign_z, created_at) " +
                    "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)";

    private static final String DELETE_STALL_LISTINGS_BY_PLOT =
            "DELETE FROM aegis_stall_listings WHERE stall_id LIKE ?";

    private static final String INSERT_STALL_LISTING =
            "INSERT INTO aegis_stall_listings " +
                    "(stall_id, chest_slot, price, currency, bundle_amount) VALUES (?,?,?,?,?)";

    private static final String DELETE_ZONE_META_BY_PLOT =
            "DELETE FROM aegis_zone_meta WHERE zone_key LIKE ?";

    private static final String DELETE_ZONE_GUESTS_BY_PLOT =
            "DELETE FROM aegis_zone_guests WHERE zone_key LIKE ?";

    private static final String INSERT_ZONE_META =
            "INSERT INTO aegis_zone_meta " +
                    "(zone_key, spawn_x, spawn_y, spawn_z, hotel_mode, guest_visit, guest_interact, guest_containers, guest_build) VALUES (?,?,?,?,?,?,?,?,?)";

    private static final String INSERT_ZONE_GUEST =
            "INSERT INTO aegis_zone_guests (zone_key, guest_uuid) VALUES (?,?)";

    // Wilderness logging
    private static final String LOG_WILDERNESS =
            "INSERT INTO aegis_wilderness_log (world, x, y, z, old_material, new_material, timestamp, player_uuid, server) VALUES (?,?,?,?,?,?,?,?,?)";
    private static final String GET_REVERTABLE_BLOCKS =
            "SELECT id, world, x, y, z, old_material FROM aegis_wilderness_log "
                    + "WHERE timestamp < ? ORDER BY timestamp DESC, id DESC LIMIT ?";
    private static final String GET_REVERTABLE_BLOCKS_SCOPED =
            "SELECT id, world, x, y, z, old_material FROM aegis_wilderness_log "
                    + "WHERE timestamp < ? AND server = ? ORDER BY timestamp DESC, id DESC LIMIT ?";
    private static final String DELETE_WILDERNESS_BY_ID =
            "DELETE FROM aegis_wilderness_log WHERE id = ?";

    public SQLDataStore(AegisGuard plugin) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "Storage");

        this.dbExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "AegisGuard-DB");
            t.setDaemon(false);
            return t;
        });

        connect();
    }

    private void queueDb(Runnable job) {
        if (job == null) return;

        // During shutdown, run inline so nothing gets dropped.
        if (stopping.get()) {
            try { job.run(); } catch (Exception t) { logDbFailure("shutdown-inline", t); }
            return;
        }

        pendingTasks.incrementAndGet();
        try {
            dbExecutor.execute(() -> {
                try {
                    job.run();
                } catch (Exception t) {
                    logDbFailure("queued", t);
                } finally {
                    int left = pendingTasks.decrementAndGet();
                    synchronized (pendingLock) {
                        if (left <= 0) pendingLock.notifyAll();
                    }
                }
            });
        } catch (RejectedExecutionException rex) {
            // Executor is shutting down unexpectedly: run inline and fix the counter.
            try { job.run(); } catch (Exception t) { logDbFailure("rejected-inline", t); }
            int left = pendingTasks.decrementAndGet();
            synchronized (pendingLock) {
                if (left <= 0) pendingLock.notifyAll();
            }
        }
    }

    private void flushPending(long maxWaitMillis) {
        Threads.assertNotTickThread("SQLDataStore.flushPending");
        long end = System.currentTimeMillis() + maxWaitMillis;
        synchronized (pendingLock) {
            while (pendingTasks.get() > 0 && System.currentTimeMillis() < end) {
                try {
                    pendingLock.wait(50L);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    private void connect() {
        Threads.assertNotTickThread("SQLDataStore.connect");
        ConfigurationSection db = plugin.cfg().raw().getConfigurationSection("storage.database");
        storageType = resolveStorageType(plugin.cfg().raw());

        HikariConfig cfg = new HikariConfig();
        cfg.setPoolName("AegisGuard-Pool");
        cfg.setConnectionTimeout(30000);
        cfg.setLeakDetectionThreshold(10000);

        if (storageType.equalsIgnoreCase("mysql") || storageType.equalsIgnoreCase("mariadb")) {
            String host = db != null ? db.getString("host", "localhost") : "localhost";
            int port = db != null ? db.getInt("port", 3306) : 3306;
            String database = db != null ? db.getString("database", "aegisguard") : "aegisguard";
            boolean useSSL = db != null && db.getBoolean("useSSL", false);

            cfg.setJdbcUrl("jdbc:mysql://" + host + ":" + port + "/" + database + "?useSSL=" + useSSL + "&allowPublicKeyRetrieval=true&autoReconnect=true");
            cfg.setUsername(db != null ? db.getString("username", "root") : "root");
            cfg.setPassword(db != null ? db.getString("password", "") : "");

            cfg.addDataSourceProperty("cachePrepStmts", "true");
            cfg.addDataSourceProperty("prepStmtCacheSize", "250");
            cfg.addDataSourceProperty("prepStmtCacheSqlLimit", "2048");

            log.info("log_storage_sql_connecting", "Connecting to MySQL/MariaDB ({HOST}:{PORT}, DB={DATABASE})...",
                    "HOST", host, "PORT", String.valueOf(port), "DATABASE", database);
        } else {
            String configured = db != null ? db.getString("file", "aegisguard.db") : "aegisguard.db";
            if (configured == null || configured.isBlank()) configured = "aegisguard.db";
            File file = new File(configured);
            if (!file.isAbsolute()) {
                file = new File(plugin.getDataFolder(), configured);
            }
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();

            cfg.setJdbcUrl("jdbc:sqlite:" + file.getAbsolutePath());
            cfg.setDriverClassName("org.sqlite.JDBC");
            cfg.setMaximumPoolSize(1);

            log.info("log_storage_sqlite_file", "Using local SQLite database file: {FILE}", "FILE", file.getAbsolutePath());
        }

        this.hikari = new HikariDataSource(cfg);

        try (Connection conn = hikari.getConnection();
             Statement s = conn.createStatement()) {

            s.execute(CREATE_PLOTS_TABLE);
            s.execute(CREATE_ZONES_TABLE);
            s.execute(CREATE_STALLS_TABLE);
            s.execute(CREATE_STALL_LISTINGS_TABLE);
            s.execute(CREATE_ZONE_META_TABLE);
            s.execute(CREATE_ZONE_GUESTS_TABLE);
            ensureColumn(s, "aegis_plots", "server", "VARCHAR(64)");

            // --- Network (BungeeCord cross-server) tables ---
            s.execute("CREATE TABLE IF NOT EXISTS aegis_network_servers (" +
                    " server_name VARCHAR(64) PRIMARY KEY," +
                    " display_name VARCHAR(64)," +
                    " plugin_version VARCHAR(24)," +
                    " online_players INT," +
                    " last_seen BIGINT" +
                    " )");
            ensureColumn(s, "aegis_network_servers", "instance_id", "VARCHAR(36)");
            ensureColumn(s, "aegis_network_servers", "world_rules", "VARCHAR(255)");
            s.execute("CREATE TABLE IF NOT EXISTS aegis_network_arrivals (" +
                    " player_uuid VARCHAR(36) PRIMARY KEY," +
                    " target_server VARCHAR(64)," +
                    " kind VARCHAR(24)," +
                    " plot_id VARCHAR(36)," +
                    " beacon_id VARCHAR(36)," +
                    " world VARCHAR(64)," +
                    " x DOUBLE, y DOUBLE, z DOUBLE, yaw FLOAT, pitch FLOAT," +
                    " issued_at BIGINT, expires_at BIGINT" +
                    " )");
            ensureColumn(s, "aegis_network_arrivals", "payload", "VARCHAR(255)");
            // ARENA_JOIN payloads ("arenaId|originServer") exceed the old 128-char
            // column — widen it. SQLite ignores VARCHAR widths; only MySQL/MariaDB
            // need the MODIFY (guarded: older engines may reject it harmlessly).
            if (storageType.equalsIgnoreCase("mysql") || storageType.equalsIgnoreCase("mariadb")) {
                try {
                    s.execute("ALTER TABLE aegis_network_arrivals MODIFY COLUMN payload VARCHAR(255)");
                } catch (java.sql.SQLException ignored) { }
            }
            s.execute("CREATE TABLE IF NOT EXISTS aegis_network_arenas (" +
                    " server_name VARCHAR(64)," +
                    " arena_id VARCHAR(64)," +
                    " display_name VARCHAR(96)," +
                    " mode VARCHAR(24)," +
                    " preset_id VARCHAR(64)," +
                    " min_players INT," +
                    " max_players INT," +
                    " enabled BOOLEAN," +
                    " open_runs INT," +
                    " max_runs INT," +
                    " last_seen BIGINT," +
                    " PRIMARY KEY (server_name, arena_id)" +
                    " )");
            if (storageType.equalsIgnoreCase("mysql") || storageType.equalsIgnoreCase("mariadb")) {
                s.execute("CREATE TABLE IF NOT EXISTS aegis_network_events (" +
                        " id BIGINT PRIMARY KEY AUTO_INCREMENT," +
                        " origin_server VARCHAR(64)," +
                        " kind VARCHAR(32)," +
                        " payload TEXT," +
                        " created_at BIGINT" +
                        " )");
            } else {
                s.execute("CREATE TABLE IF NOT EXISTS aegis_network_events (" +
                        " id INTEGER PRIMARY KEY AUTOINCREMENT," +
                        " origin_server TEXT," +
                        " kind TEXT," +
                        " payload TEXT," +
                        " created_at INTEGER" +
                        " )");
            }
            // Heartbeat-prune/lookup columns — small tables today, cheap insurance (#80).
            try { s.execute("CREATE INDEX IF NOT EXISTS idx_net_events_created ON aegis_network_events (created_at)"); } catch (SQLException ignored) { }
            try { s.execute("CREATE INDEX IF NOT EXISTS idx_net_arrivals_expires ON aegis_network_arrivals (expires_at)"); } catch (SQLException ignored) { }
            try { s.execute("CREATE INDEX IF NOT EXISTS idx_beacons_linked ON aegis_teleport_beacons (linked_id)"); } catch (SQLException ignored) { }
            // Per-backend event-bus read cursor: a backend that was offline
            // resumes where it stopped instead of jumping to the table tail.
            s.execute("CREATE TABLE IF NOT EXISTS aegis_network_cursors (" +
                    " server_name VARCHAR(64) PRIMARY KEY," +
                    " last_seen_id BIGINT" +
                    " )");
            // Row-format versions so mixed-version backends can skip shapes
            // they don't understand during rolling upgrades (#80.1).
            ensureColumn(s, "aegis_network_arrivals", "schema_version", "INT");
            s.execute("CREATE TABLE IF NOT EXISTS aegis_player_data (" +
                    " player_uuid VARCHAR(36) PRIMARY KEY," +
                    " data TEXT," +
                    " updated_at BIGINT" +
                    " )");
            // Optimistic-concurrency token for the shared-data row — a stale
            // pull may never REPLACE a newer write (server-switch dupe).
            ensureColumn(s, "aegis_player_data", "version", "BIGINT");
            ensureColumn(s, "aegis_player_data", "schema_version", "INT");
            s.execute("CREATE TABLE IF NOT EXISTS aegis_network_alliances (" +
                    " alliance_id VARCHAR(36) PRIMARY KEY," +
                    " name VARCHAR(64)," +
                    " leader_uuid VARCHAR(36)," +
                    " chat_title VARCHAR(64)," +
                    " created_at BIGINT, updated_at BIGINT" +
                    " )");
            ensureColumn(s, "aegis_network_alliances", "rev", "BIGINT");
            s.execute("CREATE TABLE IF NOT EXISTS aegis_network_alliance_members (" +
                    " alliance_id VARCHAR(36)," +
                    " member_uuid VARCHAR(36)," +
                    " joined_at BIGINT," +
                    " PRIMARY KEY (alliance_id, member_uuid)" +
                    " )");
            s.execute("CREATE TABLE IF NOT EXISTS aegis_network_groups (" +
                    " group_id VARCHAR(36) PRIMARY KEY," +
                    " name VARCHAR(64)," +
                    " leader_uuid VARCHAR(36)," +
                    " chat_title VARCHAR(64)," +
                    " created_at BIGINT, updated_at BIGINT" +
                    " )");
            ensureColumn(s, "aegis_network_groups", "rev", "BIGINT");
            s.execute("CREATE TABLE IF NOT EXISTS aegis_network_social_tombstones (" +
                    " kind VARCHAR(16)," +
                    " entity_id VARCHAR(36)," +
                    " deleted_at BIGINT," +
                    " PRIMARY KEY (kind, entity_id)" +
                    " )");
            s.execute("CREATE TABLE IF NOT EXISTS aegis_network_group_members (" +
                    " group_id VARCHAR(36)," +
                    " member_uuid VARCHAR(36)," +
                    " joined_at BIGINT," +
                    " PRIMARY KEY (group_id, member_uuid)" +
                    " )");
            s.execute("CREATE TABLE IF NOT EXISTS aegis_teleport_beacons (" +
                    " beacon_id VARCHAR(36) PRIMARY KEY," +
                    " plot_id VARCHAR(36)," +
                    " world VARCHAR(64)," +
                    " x INT, y INT, z INT," +
                    " yaw FLOAT, pitch FLOAT," +
                    " material VARCHAR(48)," +
                    " name VARCHAR(64)," +
                    " purpose VARCHAR(24)," +
                    " linked_id VARCHAR(36)," +
                    " custom_model_data INT," +
                    " enabled BOOLEAN," +
                    " owners BOOLEAN, members BOOLEAN, trusted BOOLEAN, guests BOOLEAN," +
                    " alliance_flag BOOLEAN, public_access BOOLEAN, staff_only BOOLEAN," +
                    " require_confirm BOOLEAN, allow_combat BOOLEAN," +
                    " vault_cost DOUBLE, claim_block_cost BIGINT," +
                    " extra_cooldown INT, created_at BIGINT," +
                    " linked_target VARCHAR(64)" +
                    " )");

            if (storageType.equalsIgnoreCase("mysql") || storageType.equalsIgnoreCase("mariadb")) {
                s.execute("CREATE TABLE IF NOT EXISTS aegis_wilderness_log ( " +
                        "id INTEGER PRIMARY KEY AUTO_INCREMENT, " +
                        "world VARCHAR(64), x INT, y INT, z INT, " +
                        "old_material VARCHAR(64), new_material VARCHAR(64), " +
                        "timestamp BIGINT, player_uuid VARCHAR(36), server VARCHAR(64) )");
            } else {
                s.execute("CREATE TABLE IF NOT EXISTS aegis_wilderness_log ( " +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                        "world TEXT, x INTEGER, y INTEGER, z INTEGER, " +
                        "old_material TEXT, new_material TEXT, " +
                        "timestamp INTEGER, player_uuid TEXT, server TEXT )");
            }
            ensureColumn(s, "aegis_wilderness_log", "server", "VARCHAR(64)");
            ensureColumn(s, "aegis_teleport_beacons", "server", "VARCHAR(64)");
            ensureColumn(s, "aegis_teleport_beacons", "linked_target", "VARCHAR(64)");

        } catch (SQLException e) {
            log.severe("log_storage_db_error", "Database Error: {ERROR}", e);
        }
    }

    private String resolveStorageType(org.bukkit.configuration.file.FileConfiguration config) {
        String configured = config.getString("storage.type");
        if (configured == null || configured.isBlank()) {
            configured = config.getString("storage.backend", "sqlite");
        }

        String normalized = configured == null ? "sqlite" : configured.trim().toLowerCase(Locale.ROOT);
        if (normalized.equals("sql") || normalized.equals("yml")) {
            return "sqlite";
        }
        return normalized;
    }

    /**
     * The configured network.server_name when networking is enabled, else null.
     * Used to claim legacy plot rows and tag new plots; consumers distinguish
     * local vs remote rows through {@link Plot#getServer()}.
     */
    private String configuredNetworkServerName() {
        try {
            if (!plugin.getConfig().getBoolean("network.enabled", false)) return null;
            String name = plugin.getConfig().getString("network.server_name", "");
            return (name == null || name.isBlank()) ? null : name.trim();
        } catch (Exception t) {
            return null;
        }
    }

    /** Add a column to an existing table if it is missing (idempotent, both dialects). */
    private void ensureColumn(Statement s, String table, String column, String definition) {
        boolean exists = false;
        try {
            if (storageType.equalsIgnoreCase("mysql") || storageType.equalsIgnoreCase("mariadb")) {
                try (ResultSet rs = s.executeQuery(
                        "SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS " +
                        "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = '" + table +
                        "' AND COLUMN_NAME = '" + column + "'")) {
                    exists = rs.next();
                }
            } else {
                try (ResultSet rs = s.executeQuery("PRAGMA table_info(" + table + ")")) {
                    while (rs.next()) {
                        if (column.equalsIgnoreCase(rs.getString("name"))) { exists = true; break; }
                    }
                }
            }
            if (!exists) {
                s.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
            }
        } catch (SQLException e) {
            log.warn("log_storage_column_verify_failed", "Could not verify/add column {TABLE}.{COLUMN}: {ERROR}",
                    e, "TABLE", table, "COLUMN", column);
        }
    }

    /**
     * Borrow a pooled connection for network features. Callers must close it.
     * Returns null when the pool is down; network code degrades gracefully.
     */
    public Connection getConnection() throws SQLException {
        Threads.assertNotTickThread("SQLDataStore.getConnection");
        if (hikari == null || hikari.isClosed()) {
            throw new SQLException("AegisGuard SQL pool is not connected");
        }
        return hikari.getConnection();
    }

    /** The resolved storage dialect (sqlite | mysql | mariadb). */
    public String storageType() {
        return storageType;
    }

    /** False while a load is in progress or the last plot query failed (#199). */
    private volatile boolean plotIndexComplete = false;

    @Override
    public boolean isPlotIndexComplete() {
        return plotIndexComplete;
    }

    @Override
    public void load() {
        Threads.assertNotTickThread("SQLDataStore.load");
        plotIndexComplete = false;
        plotsByOwner.clear();
        chunkIndex.clear();
        remotePlots.clear();
        membershipStamp.incrementAndGet();

        int plotCount = 0;
        Map<UUID, Plot> plotsById = new HashMap<>();

        // When networking is enabled, atomically claim any legacy rows that have
        // no server tag for this backend. Whichever server runs this first wins;
        // see NETWORK_SETUP.md for migration ordering.
        String localServer = configuredNetworkServerName();
        if (localServer != null) {
            try (Connection conn = hikari.getConnection();
                 PreparedStatement claim = conn.prepareStatement(
                         "UPDATE aegis_plots SET server = ? WHERE server IS NULL OR server = ''")) {
                claim.setString(1, localServer);
                claim.executeUpdate();
            } catch (SQLException e) {
                log.warn("log_storage_legacy_tag_failed", "Could not tag legacy plots with server '{SERVER}': {ERROR}",
                        e, "SERVER", localServer);
            }
            try (Connection conn = hikari.getConnection();
                 PreparedStatement claim = conn.prepareStatement(
                         "UPDATE aegis_wilderness_log SET server = ? WHERE server IS NULL OR server = ''")) {
                claim.setString(1, localServer);
                claim.executeUpdate();
            } catch (SQLException e) {
                log.fine("log_storage_legacy_wild_tag_failed",
                        "Could not tag legacy wilderness rows with server '{SERVER}': {ERROR}",
                        e, "SERVER", localServer);
            }
        }

        try (Connection conn = hikari.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT * FROM aegis_plots");
             ResultSet rs = ps.executeQuery()) {

            while (rs.next()) {
                try {
                    UUID plotId = UUID.fromString(rs.getString("plot_id"));
                    UUID ownerId = UUID.fromString(rs.getString("owner_uuid"));
                    String ownerName = rs.getString("owner_name");
                    String worldName = rs.getString("world");
                    if (worldName == null || worldName.isEmpty()) continue;

                    int x1 = rs.getInt("x1");
                    int z1 = rs.getInt("z1");
                    int x2 = rs.getInt("x2");
                    int z2 = rs.getInt("z2");

                    Plot plot = new Plot(plotId, ownerId, ownerName, worldName, x1, z1, x2, z2, rs.getLong("last_upkeep"));
                    plot.setApiEventsSuppressed(true); // hydration must not fire API change-events
                    plot.setLevel(rs.getInt("level"));
                    plot.setXp(rs.getDouble("xp"));

                    // Flags/roles columns use the canonical Plot serializers ("k=v;k=v"),
                    // which must be read back through the matching deserializers.
                    plot.deserializeFlags(rs.getString("flags"));
                    plot.deserializeRoles(rs.getString("roles"));

                    String settings = rs.getString("settings");
                    if (settings != null && !settings.isEmpty()) applySettings(plot, settings);

                    String serverTag = null;
                    try { serverTag = rs.getString("server"); } catch (SQLException ignored) { }
                    if (serverTag != null && !serverTag.isBlank()) plot.setServer(serverTag);

                    plot.setApiEventsSuppressed(false);
                    cachePlot(plot);
                    plotsById.put(plotId, plot);
                    plotCount++;
                } catch (Exception ex) {
                    log.warn("log_storage_invalid_plot_skipped", "Skipped invalid plot in DB.");
                }
            }

            plotIndexComplete = true;

        } catch (SQLException e) {
            log.severe("log_storage_sql_load_failed", "SQL load failed", e);
        }

        int zoneCount = 0;
        Map<String, Zone> zonesByKey = new HashMap<>();
        try (Connection conn = hikari.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT * FROM aegis_zones");
             ResultSet rs = ps.executeQuery()) {

            long now = System.currentTimeMillis();

            while (rs.next()) {
                try {
                    UUID plotId = UUID.fromString(rs.getString("plot_id"));
                    Plot parent = plotsById.get(plotId);
                    if (parent == null) continue;

                    String name = rs.getString("name");

                    Zone zone = new Zone(
                            parent,
                            name,
                            rs.getInt("x1"), rs.getInt("y1"), rs.getInt("z1"),
                            rs.getInt("x2"), rs.getInt("y2"), rs.getInt("z2")
                    );

                    zone.setRentPrice(rs.getDouble("price"));

                    String renterStr = rs.getString("renter");
                    long expires = rs.getLong("expires");
                    if (renterStr != null && !renterStr.isEmpty() && expires > now) {
                        try {
                            UUID renter = UUID.fromString(renterStr);
                            zone.rentTo(renter, expires - now);
                        } catch (IllegalArgumentException ignored) {}
                    }
                    if (plugin.territoryLife() != null) {
                        plugin.territoryLife().applyZoneDeposit(parent.getPlotId(), zone);
                    }

                    parent.addZone(zone);
                    zonesByKey.put(zoneStorageKey(parent, zone), zone);
                    zoneCount++;
                } catch (Exception e) {
                    Safe.note("SQLDataStore.loadZones.row", e);
                }
            }

        } catch (SQLException e) {
            log.severe("log_storage_sql_load_failed", "SQL load failed", e);
        }

        try (Connection conn = hikari.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT * FROM aegis_zone_meta");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                try {
                    Zone zone = zonesByKey.get(rs.getString("zone_key"));
                    if (zone == null) continue;

                    World world = Bukkit.getWorld(zone.getParent().getWorld());
                    if (world != null) {
                        double x = rs.getDouble("spawn_x");
                        boolean hasSpawn = !rs.wasNull();
                        double y = rs.getDouble("spawn_y");
                        double z = rs.getDouble("spawn_z");
                        if (hasSpawn) {
                            zone.setSpawnLocation(new Location(world, x, y, z));
                        }
                    }

                    zone.setFlag("hotel_mode", rs.getBoolean("hotel_mode"));
                    zone.setFlag("guest_visit", rs.getBoolean("guest_visit"));
                    zone.setFlag("guest_interact", rs.getBoolean("guest_interact"));
                    zone.setFlag("guest_containers", rs.getBoolean("guest_containers"));
                    zone.setFlag("guest_build", rs.getBoolean("guest_build"));
                } catch (Exception e) {
                    Safe.note("SQLDataStore.loadZoneMeta.row", e);
                }
            }
        } catch (SQLException e) {
            log.severe("log_storage_sql_load_failed", "SQL load failed", e);
        }

        try (Connection conn = hikari.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT * FROM aegis_zone_guests");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                try {
                    Zone zone = zonesByKey.get(rs.getString("zone_key"));
                    if (zone == null) continue;
                    String guest = rs.getString("guest_uuid");
                    if (guest == null || guest.isBlank()) continue;
                    zone.addGuest(UUID.fromString(guest));
                } catch (Exception e) {
                    Safe.note("SQLDataStore.loadZoneGuests.row", e);
                }
            }
        } catch (SQLException e) {
            log.severe("log_storage_sql_load_failed", "SQL load failed", e);
        }

        int stallCount = 0;
        Map<String, MarketStall> stallsById = new HashMap<>();
        try (Connection conn = hikari.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT * FROM aegis_stalls");
             ResultSet rs = ps.executeQuery()) {

            while (rs.next()) {
                try {
                    UUID plotId = UUID.fromString(rs.getString("plot_id"));
                    Plot parent = plotsById.get(plotId);
                    if (parent == null) continue;

                    UUID ownerId = UUID.fromString(rs.getString("owner_uuid"));
                    MarketStall stall = new MarketStall(
                            ownerId,
                            rs.getString("owner_name"),
                            parent.getWorld(),
                            rs.getInt("chest_x"),
                            rs.getInt("chest_y"),
                            rs.getInt("chest_z"),
                            rs.getInt("sign_x"),
                            rs.getInt("sign_y"),
                            rs.getInt("sign_z"),
                            rs.getString("title"),
                            rs.getString("zone_name"),
                            rs.getLong("created_at")
                    );

                    parent.addStall(stall);
                    stallsById.put(plotId + ":" + stall.getStorageKey(), stall);
                    stallCount++;
                } catch (Exception e) {
                    Safe.note("SQLDataStore.loadStalls.row", e);
                }
            }
        } catch (SQLException e) {
            log.severe("log_storage_sql_load_failed", "SQL load failed", e);
        }

        try (Connection conn = hikari.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT * FROM aegis_stall_listings");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                try {
                    MarketStall stall = stallsById.get(rs.getString("stall_id"));
                    if (stall == null) continue;
                    stall.setListing(
                            rs.getInt("chest_slot"),
                            new MarketStall.StallListing(
                                    rs.getDouble("price"),
                                    parseCurrencyType(rs.getString("currency")),
                                    rs.getInt("bundle_amount")
                            )
                    );
                } catch (Exception e) {
                    Safe.note("SQLDataStore.loadStallListings.row", e);
                }
            }
        } catch (SQLException e) {
            log.severe("log_storage_sql_load_failed", "SQL load failed", e);
        }

        log.info("log_storage_loaded", "Loaded {PLOTS} plots, {ZONES} zones, and {STALLS} stalls from Database.",
                "PLOTS", String.valueOf(plotCount), "ZONES", String.valueOf(zoneCount),
                "STALLS", String.valueOf(stallCount));
        isDirty = false;
    }

    @Override
    public void save() {
        for (Plot p : getAllPlots()) {
            if (p != null) savePlot(p);
        }
    }

    @Override
    public void saveSync() {
        for (Plot p : getAllPlots()) {
            if (p != null) savePlotInternal(p);
        }
        isDirty = false;
    }

    @Override
    public void savePlot(Plot plot) {
        if (plot == null) return;
        queueDb(() -> savePlotInternal(plot));
    }

    @Override
    public void savePlotSync(Plot plot) {
        if (plot == null) return;
        savePlotInternal(plot);
    }

    private void savePlotInternal(Plot plot) {
        Threads.assertNotTickThread("SQLDataStore JDBC write");
        if (hikari == null || hikari.isClosed()) {
            throw new IllegalStateException("SQL datastore is unavailable while saving plot " + plot.getPlotId());
        }

        // Never write another backend's row — the owning server is the only
        // writer for its plots in a shared-DB network.
        if (isRemotePlot(plot)) {
            log.fine("log_storage_remote_save_skipped", "Skipped save of remote plot {PLOT} (owned by server '{SERVER}')",
                    "PLOT", String.valueOf(plot.getPlotId()), "SERVER", plot.getServer());
            return;
        }

        try (Connection conn = hikari.getConnection()) {
            boolean auto = conn.getAutoCommit();
            try {
                conn.setAutoCommit(false);

                try (PreparedStatement ps = conn.prepareStatement(UPSERT_PLOT)) {
                    ps.setString(1, plot.getPlotId().toString());
                    ps.setString(2, plot.getOwner().toString());
                    ps.setString(3, plot.getOwnerName());
                    ps.setString(4, plot.getWorld());
                    ps.setInt(5, plot.getX1());
                    ps.setInt(6, plot.getZ1());
                    ps.setInt(7, plot.getX2());
                    ps.setInt(8, plot.getZ2());
                    ps.setInt(9, plot.getLevel());
                    ps.setDouble(10, plot.getXp());
                    ps.setLong(11, plot.getLastUpkeepPayment());
                    ps.setString(12, plot.serializeFlags());
                    ps.setString(13, plot.serializeRoles());
                    ps.setString(14, serializeSettings(plot));
                    ps.setString(15, plot.getServer() != null ? plot.getServer() : configuredNetworkServerName());
                    ps.executeUpdate();
                }

                // Zones: wipe + insert
                try (PreparedStatement del = conn.prepareStatement(DELETE_ZONES_BY_PLOT)) {
                    del.setString(1, plot.getPlotId().toString());
                    del.executeUpdate();
                }

                try (PreparedStatement del = conn.prepareStatement(DELETE_ZONE_META_BY_PLOT)) {
                    del.setString(1, plot.getPlotId().toString() + ":%");
                    del.executeUpdate();
                }

                try (PreparedStatement del = conn.prepareStatement(DELETE_ZONE_GUESTS_BY_PLOT)) {
                    del.setString(1, plot.getPlotId().toString() + ":%");
                    del.executeUpdate();
                }

                try (PreparedStatement del = conn.prepareStatement(DELETE_STALLS_BY_PLOT)) {
                    del.setString(1, plot.getPlotId().toString());
                    del.executeUpdate();
                }

                try (PreparedStatement del = conn.prepareStatement(DELETE_STALL_LISTINGS_BY_PLOT)) {
                    del.setString(1, plot.getPlotId().toString() + ":%");
                    del.executeUpdate();
                }

                if (!plot.getZones().isEmpty()) {
                    try (PreparedStatement ins = conn.prepareStatement(INSERT_ZONE)) {
                        for (Zone zone : plot.getZones()) {
                            ins.setString(1, UUID.randomUUID().toString());
                            ins.setString(2, plot.getPlotId().toString());
                            ins.setString(3, zone.getName());
                            ins.setInt(4, zone.getX1());
                            ins.setInt(5, zone.getY1());
                            ins.setInt(6, zone.getZ1());
                            ins.setInt(7, zone.getX2());
                            ins.setInt(8, zone.getY2());
                            ins.setInt(9, zone.getZ2());

                            UUID renter = zone.getRenter();
                            ins.setString(10, renter != null ? renter.toString() : null);
                            ins.setDouble(11, zone.getRentPrice());
                            ins.setLong(12, zone.getRentExpiration());

                            ins.addBatch();
                        }
                        ins.executeBatch();
                    }

                    try (PreparedStatement ins = conn.prepareStatement(INSERT_ZONE_META)) {
                        for (Zone zone : plot.getZones()) {
                            String zoneKey = zoneStorageKey(plot, zone);
                            Location spawn = zone.getSpawnLocation();
                            ins.setString(1, zoneKey);
                            if (spawn != null) {
                                ins.setDouble(2, spawn.getX());
                                ins.setDouble(3, spawn.getY());
                                ins.setDouble(4, spawn.getZ());
                            } else {
                                ins.setNull(2, Types.DOUBLE);
                                ins.setNull(3, Types.DOUBLE);
                                ins.setNull(4, Types.DOUBLE);
                            }
                            ins.setBoolean(5, zone.isHotelMode());
                            ins.setBoolean(6, zone.getFlag("guest_visit", true));
                            ins.setBoolean(7, zone.getFlag("guest_interact", true));
                            ins.setBoolean(8, zone.getFlag("guest_containers", true));
                            ins.setBoolean(9, zone.getFlag("guest_build", false));
                            ins.addBatch();
                        }
                        ins.executeBatch();
                    }

                    try (PreparedStatement ins = conn.prepareStatement(INSERT_ZONE_GUEST)) {
                        for (Zone zone : plot.getZones()) {
                            String zoneKey = zoneStorageKey(plot, zone);
                            for (UUID guestId : zone.getGuestAccess().keySet()) {
                                if (guestId == null) continue;
                                ins.setString(1, zoneKey);
                                ins.setString(2, guestId.toString());
                                ins.addBatch();
                            }
                        }
                        ins.executeBatch();
                    }
                }

                if (!plot.getStalls().isEmpty()) {
                    try (PreparedStatement ins = conn.prepareStatement(INSERT_STALL)) {
                        for (MarketStall stall : plot.getStalls()) {
                            if (stall == null || stall.getOwnerId() == null) continue;

                            ins.setString(1, plot.getPlotId() + ":" + stall.getStorageKey());
                            ins.setString(2, plot.getPlotId().toString());
                            ins.setString(3, stall.getOwnerId().toString());
                            ins.setString(4, stall.getOwnerName());
                            ins.setString(5, stall.getTitle());
                            ins.setString(6, stall.getZoneName());
                            ins.setInt(7, stall.getChestX());
                            ins.setInt(8, stall.getChestY());
                            ins.setInt(9, stall.getChestZ());
                            ins.setInt(10, stall.getSignX());
                            ins.setInt(11, stall.getSignY());
                            ins.setInt(12, stall.getSignZ());
                            ins.setLong(13, stall.getCreatedAt());
                            ins.addBatch();
                        }
                        ins.executeBatch();
                    }

                    try (PreparedStatement ins = conn.prepareStatement(INSERT_STALL_LISTING)) {
                        for (MarketStall stall : plot.getStalls()) {
                            if (stall == null || stall.getOwnerId() == null) continue;
                            String stallId = plot.getPlotId() + ":" + stall.getStorageKey();
                            for (Map.Entry<Integer, MarketStall.StallListing> entry : stall.getListings().entrySet()) {
                                if (entry.getKey() == null || entry.getValue() == null || !entry.getValue().isValid()) continue;
                                ins.setString(1, stallId);
                                ins.setInt(2, entry.getKey());
                                ins.setDouble(3, entry.getValue().getPrice());
                                ins.setString(4, entry.getValue().getCurrency().name());
                                ins.setInt(5, entry.getValue().getBundleAmount());
                                ins.addBatch();
                            }
                        }
                        ins.executeBatch();
                    }
                }

                conn.commit();

            } catch (SQLException e) {
                try { conn.rollback(); } catch (SQLException ignored) {}
                log.severe("log_storage_plot_save_failed", "Failed to save plot {PLOT}: {ERROR}",
                        e, "PLOT", String.valueOf(plot.getPlotId()));
                throw new IllegalStateException("Failed to save plot " + plot.getPlotId(), e);
            } finally {
                try { conn.setAutoCommit(auto); } catch (SQLException ignored) {}
            }
        } catch (SQLException e) {
            log.severe("log_storage_plot_save_failed", "Failed to save plot {PLOT}: {ERROR}",
                        e, "PLOT", String.valueOf(plot.getPlotId()));
            throw new IllegalStateException("Failed to save plot " + plot.getPlotId(), e);
        }
    }

    /**
     * Settings column packs "key=value" pairs joined by ';'. Values may carry
     * player-authored text (welcome/farewell/description) or packed sub-blobs
     * (roleFlags joins entries with ';'), so backslash-escaping is applied to
     * values: '\' -> "\\" then ';' -> "\;". applySettings splits on unescaped
     * ';' only and reverses the escapes.
     */
    private String serializeSettings(Plot plot) {
        StringBuilder sb = new StringBuilder();
        java.util.function.BiConsumer<String, String> add = (k, v) -> {
            if (v == null) return;
            if (sb.length() > 0) sb.append(";");
            sb.append(k).append("=").append(v.replace("\\", "\\\\").replace(";", "\\;"));
        };

        add.accept("maxMembers", String.valueOf(plot.getMaxMembers()));
        if (plot.getPurchasePrice() > 0.0) {
            add.accept("purchasePrice", String.valueOf(plot.getPurchasePrice()));
            add.accept("purchaseCurrency", plot.getPurchaseCurrency());
            if (plot.getPurchasePayer() != null) {
                add.accept("purchasePayer", plot.getPurchasePayer().toString());
            }
        }
        add.accept("horizonRank", String.valueOf(plot.getHorizonRank()));
        add.accept("horizonExpansionRank", String.valueOf(plot.getHorizonExpansionRank()));
        add.accept("horizonRenown", String.valueOf(plot.getHorizonRenown()));
        add.accept("horizonExpansionHighWater", String.valueOf(plot.getHorizonExpansionHighWater()));
        add.accept("horizonClimate", plot.getHorizonClimate());
        add.accept("ascensionFocus", plot.getAscensionFocus());
        add.accept("ascensionFocusChangedAt", String.valueOf(plot.getAscensionFocusChangedAt()));
        add.accept("spawn", plot.getSpawnLocationString());
        add.accept("welcome", plot.getWelcomeMessage());
        add.accept("farewell", plot.getFarewellMessage());
        add.accept("entryTitle", plot.getEntryTitle());
        add.accept("entrySubtitle", plot.getEntrySubtitle());
        add.accept("description", plot.getDescription());
        add.accept("customBiome", plot.getCustomBiome());

        add.accept("plotStatus", plot.getPlotStatus());
        add.accept("isForSale", String.valueOf(plot.isForSale()));
        add.accept("salePrice", String.valueOf(plot.getSalePrice()));
        add.accept("isForRent", String.valueOf(plot.isForRent()));
        add.accept("rentPrice", String.valueOf(plot.getRentPrice()));
        add.accept("rentExpires", String.valueOf(plot.getRentExpires()));
        UUID renter = plot.getCurrentRenter();
        add.accept("currentRenter", renter != null ? renter.toString() : null);

        add.accept("auctionActive", String.valueOf(plot.isForAuction()));
        add.accept("auctionStart", String.valueOf(plot.getAuctionStartPrice()));
        add.accept("auctionEnd", String.valueOf(plot.getAuctionEndTime()));
        add.accept("auctionExtensions", String.valueOf(plot.getAuctionExtensions()));
        add.accept("currentBid", String.valueOf(plot.getCurrentBid()));
        UUID bidder = plot.getCurrentBidder();
        add.accept("currentBidder", bidder != null ? bidder.toString() : null);

        if (!plot.getLikedBy().isEmpty()) {
            add.accept("likedBy", plot.getLikedBy().stream().map(UUID::toString).collect(Collectors.joining(",")));
        }
        if (!plot.getBannedPlayers().isEmpty()) {
            add.accept("banned", plot.getBannedPlayers().stream().map(UUID::toString).collect(Collectors.joining(",")));
        }
        if (!plot.getBanIssuers().isEmpty()) {
            add.accept("banIssuers", plot.getBanIssuers().entrySet().stream()
                    .map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(",")));
        }

        add.accept("borderParticle", plot.getBorderParticle());
        add.accept("ambientParticle", plot.getAmbientParticle());
        add.accept("entryEffect", plot.getEntryEffect());

        add.accept("isServerWarp", String.valueOf(plot.isServerWarp()));
        add.accept("warpName", plot.getWarpName());
        add.accept("warpIcon", plot.getWarpIcon() != null ? plot.getWarpIcon().name() : null);
        add.accept("warpCategory", plot.getWarpCategory());

        add.accept("groupEnabled", String.valueOf(plot.isGroupPlot()));
        add.accept("groupTreasury", String.valueOf(plot.getTreasuryBalance()));
        add.accept("groupId", plot.getGroupId() != null ? plot.getGroupId().toString() : null);
        add.accept("groupName", plot.getGroupName());

        String roleFlags = plot.serializeRoleFlags();
        if (!roleFlags.isEmpty()) add.accept("roleFlags", roleFlags);

        String memberFlags = plot.serializeMemberFlags();
        if (!memberFlags.isEmpty()) add.accept("memberFlags", memberFlags);

        String roleNicknames = plot.serializeRoleNicknames();
        if (!roleNicknames.isEmpty()) add.accept("roleNicknames", roleNicknames);

        String guestPasses = plot.serializeGuestPasses();
        if (!guestPasses.isEmpty()) add.accept("guestPasses", guestPasses);

        String noticeboard = plot.serializeNoticeboard();
        if (!noticeboard.isEmpty()) add.accept("noticeboard", noticeboard);

        String allianceAccess = plot.serializeAllianceAccess();
        if (!allianceAccess.isEmpty()) add.accept("allianceAccess", allianceAccess);

        if (plot.getArrivalMode() != Plot.ArrivalMode.CLASSIC) {
            add.accept("arrivalMode", plot.getArrivalMode().name());
        }
        if (plot.isAllowTravelerOverride()) {
            add.accept("allowTravelerOverride", "true");
        }
        if (plot.getHeir() != null) {
            add.accept("heir", plot.getHeir().toString());
        }
        if (!plot.getLockedMembers().isEmpty()) {
            add.accept("lockedMembers", plot.getLockedMembers().stream().map(UUID::toString)
                    .sorted().collect(Collectors.joining(",")));
        }

        if (plot.isLockdownFlagSet()) {
            add.accept("lockdownActive", "true");
            add.accept("lockdownActivatedAt", String.valueOf(plot.getLockdownActivatedAt()));
            if (plot.getLockdownExpiresAt() > 0L) {
                add.accept("lockdownExpiresAt", String.valueOf(plot.getLockdownExpiresAt()));
            }
            add.accept("lockdownMode", plot.getLockdownMode());
            UUID lockedBy = plot.getLockdownActivatedBy();
            add.accept("lockdownActivatedBy", lockedBy != null ? lockedBy.toString() : null);
            add.accept("lockdownActivatedByName", plot.getLockdownActivatedByName());
        }

        return sb.toString();
    }

    private void applySettings(Plot plot, String settings) {
        if (settings == null || settings.isEmpty()) return;

        boolean[] lockdownActive = {false};
        long[] lockdownActivatedAt = {0L};
        long[] lockdownExpiresAt = {0L};
        String[] lockdownMode = {"FULL"};
        String[] lockdownActivatedBy = {null};
        String[] lockdownActivatedByName = {"Unknown"};

        // Split on unescaped ';' only — values written by serializeSettings escape
        // '\' as "\\" and ';' as "\;". Legacy rows (pre-escape) contain raw ';'
        // inside roleFlags; those fragments stay skipped exactly as before.
        for (String part : splitSettings(settings)) {
            if (part.isEmpty()) continue;
            String[] kv = part.split("=", 2);
            if (kv.length != 2) continue;

            String key = kv[0];
            String value = unescapeSettingsValue(kv[1]);

            try {
                switch (key) {
                    case "maxMembers" -> plot.setMaxMembers(Integer.parseInt(value));
                    case "horizonRank" -> plot.setHorizonRank(Integer.parseInt(value));
                    case "horizonExpansionRank" -> plot.setHorizonExpansionRank(Integer.parseInt(value));
                    case "horizonRenown" -> plot.setHorizonRenown(Long.parseLong(value));
                    case "horizonExpansionHighWater" -> plot.setHorizonExpansionHighWater(Long.parseLong(value));
                    case "horizonClimate" -> plot.setHorizonClimate(value);
                    case "ascensionFocus" -> plot.setAscensionFocus(value);
                    case "ascensionFocusChangedAt" -> plot.setAscensionFocusChangedAt(Long.parseLong(value));
                    case "spawn" -> plot.setSpawnLocationFromString(value);
                    case "welcome" -> plot.setWelcomeMessage(value);
                    case "farewell" -> plot.setFarewellMessage(value);
                    case "entryTitle" -> plot.setEntryTitle(value);
                    case "entrySubtitle" -> plot.setEntrySubtitle(value);
                    case "description" -> plot.setDescription(value);
                    case "customBiome" -> plot.setCustomBiome(value);
                    case "plotStatus" -> plot.setPlotStatus(value);

                    case "isForSale" -> {
                        boolean fs = Boolean.parseBoolean(value);
                        plot.setForSale(fs, fs ? plot.getSalePrice() : 0.0D);
                    }
                    case "salePrice" -> plot.setForSale(plot.isForSale(), Double.parseDouble(value));

                    case "isForRent" -> {
                        boolean fr = Boolean.parseBoolean(value);
                        plot.setForRent(fr, fr ? plot.getRentPrice() : 0.0D);
                    }
                    case "rentPrice" -> plot.setForRent(plot.isForRent(), Double.parseDouble(value));
                    case "rentExpires" -> plot.setRenter(plot.getCurrentRenter(), Long.parseLong(value));
                    case "currentRenter" -> plot.setRenter(UUID.fromString(value), plot.getRentExpires());

                    case "auctionStart" -> plot.setAuctionStartPrice(Double.parseDouble(value));
                    case "auctionEnd" -> plot.setAuctionEndTime(Long.parseLong(value));
                    case "auctionExtensions" -> plot.setAuctionExtensions(Integer.parseInt(value));
                    case "auctionActive" -> {
                        if (Boolean.parseBoolean(value)) plot.setForAuction(true);
                    }
                    case "currentBid" -> plot.setCurrentBid(Double.parseDouble(value), plot.getCurrentBidder());
                    case "currentBidder" -> plot.setCurrentBid(plot.getCurrentBid(), UUID.fromString(value));

                    case "likedBy" -> {
                        for (String uStr : value.split(",")) {
                            if (!uStr.isEmpty()) {
                                try { plot.toggleLike(UUID.fromString(uStr)); } catch (IllegalArgumentException ignored) {}
                            }
                        }
                    }
                    case "banned" -> {
                        for (String uStr : value.split(",")) {
                            if (!uStr.isEmpty()) {
                                try { plot.addBan(UUID.fromString(uStr)); } catch (IllegalArgumentException ignored) {}
                            }
                        }
                    }
                    case "banIssuers" -> {
                        for (String pair : value.split(",")) {
                            int eq = pair.indexOf('=');
                            if (eq <= 0) continue;
                            try {
                                plot.setBanIssuer(UUID.fromString(pair.substring(0, eq)),
                                        UUID.fromString(pair.substring(eq + 1)));
                            } catch (IllegalArgumentException ignored) {}
                        }
                    }

                    case "purchasePrice" -> {
                        try {
                            plot.recordPurchase(Double.parseDouble(value), plot.getPurchaseCurrency(),
                                    plot.getPurchasePayer());
                        } catch (NumberFormatException ignored) {}
                    }
                    case "purchaseCurrency" -> {
                        // purchasePrice may be parsed later in the blob — re-apply both.
                        plot.recordPurchase(plot.getPurchasePrice(),
                                value.isBlank() ? null : value, plot.getPurchasePayer());
                    }
                    case "purchasePayer" -> {
                        try {
                            plot.recordPurchase(plot.getPurchasePrice(), plot.getPurchaseCurrency(),
                                    UUID.fromString(value.trim()));
                        } catch (IllegalArgumentException ignored) {}
                    }
                    case "borderParticle" -> plot.setBorderParticle(value);
                    case "ambientParticle" -> plot.setAmbientParticle(value);
                    case "entryEffect" -> plot.setEntryEffect(value);

                    case "isServerWarp" -> plot.setServerWarp(Boolean.parseBoolean(value), plot.getWarpName(), plot.getWarpIcon());
                    case "warpName" -> plot.setServerWarp(plot.isServerWarp(), value, plot.getWarpIcon());
                    case "warpIcon" -> {
                        if (!value.isEmpty()) {
                            try { plot.setServerWarp(plot.isServerWarp(), plot.getWarpName(), Material.valueOf(value)); }
                            catch (IllegalArgumentException ignored) {}
                        }
                    }
                    case "warpCategory" -> plot.setWarpCategory(value);

                    case "groupEnabled" -> plot.setGroupPlot(Boolean.parseBoolean(value));
                    case "groupTreasury" -> plot.setTreasuryBalance(Double.parseDouble(value));
                    case "groupId" -> {
                        try { plot.setGroupId(UUID.fromString(value)); } catch (IllegalArgumentException ignored) {}
                    }
                    case "groupName" -> plot.setGroupName(value);

                    case "roleFlags" -> plot.deserializeRoleFlags(value);
                    case "memberFlags" -> plot.deserializeMemberFlags(value);
                    case "roleNicknames" -> plot.deserializeRoleNicknames(value);
                    case "guestPasses" -> plot.deserializeGuestPasses(value);
                    case "noticeboard" -> plot.deserializeNoticeboard(value);
                    case "allianceAccess" -> plot.deserializeAllianceAccess(value);

                    case "arrivalMode" -> plot.setArrivalMode(Plot.ArrivalMode.parse(value));
                    case "allowTravelerOverride" -> plot.setAllowTravelerOverride(Boolean.parseBoolean(value));
                    case "heir" -> {
                        try { plot.setHeir(UUID.fromString(value)); } catch (IllegalArgumentException ignored) {}
                    }
                    case "lockedMembers" -> {
                        for (String uStr : value.split(",")) {
                            if (uStr == null || uStr.isBlank()) continue;
                            try { plot.lockMember(UUID.fromString(uStr.trim())); } catch (IllegalArgumentException ignored) {}
                        }
                    }

                    case "lockdownActive" -> lockdownActive[0] = Boolean.parseBoolean(value);
                    case "lockdownActivatedAt" -> lockdownActivatedAt[0] = Long.parseLong(value);
                    case "lockdownExpiresAt" -> lockdownExpiresAt[0] = Long.parseLong(value);
                    case "lockdownMode" -> lockdownMode[0] = value;
                    case "lockdownActivatedBy" -> lockdownActivatedBy[0] = value;
                    case "lockdownActivatedByName" -> lockdownActivatedByName[0] = value;
                }
            } catch (Exception e) {
                Safe.note("SQLDataStore.loadLockdownFlags", e);
            }
        }

        if (lockdownActive[0]) {
            UUID actorId = null;
            try {
                if (lockdownActivatedBy[0] != null && !lockdownActivatedBy[0].isBlank()) {
                    actorId = UUID.fromString(lockdownActivatedBy[0]);
                }
            } catch (IllegalArgumentException ignored) { }
            plot.restoreLockdown(true, actorId, lockdownActivatedByName[0], lockdownActivatedAt[0],
                    lockdownExpiresAt[0], lockdownMode[0]);
        }
    }

    /** Splits the settings blob on unescaped ';' — "\;" stays inside the value. */
    private List<String> splitSettings(String settings) {
        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < settings.length(); i++) {
            char c = settings.charAt(i);
            if (c == '\\' && i + 1 < settings.length()) {
                cur.append(c).append(settings.charAt(++i));
            } else if (c == ';') {
                parts.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        parts.add(cur.toString());
        return parts;
    }

    /** Reverses serializeSettings escapes: "\;" -> ';', "\\" -> '\'. Unknown "\x" passes through. */
    private String unescapeSettingsValue(String value) {
        if (value.indexOf('\\') < 0) return value;
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' && i + 1 < value.length()) {
                char next = value.charAt(i + 1);
                if (next == ';' || next == '\\') {
                    out.append(next);
                    i++;
                    continue;
                }
            }
            out.append(c);
        }
        return out.toString();
    }

    private void cachePlot(Plot plot) {
        // Owner-set cleanup only. De-indexing first opens a window where
        // getPlotAt misses; reindex publishes the new footprint before dropping
        // chunks the previous footprint alone covered.
        boolean alreadyIndexed = chunkIndex.isIndexed(plot.getPlotId());
        removePlotByIdEverywhere(plot.getPlotId(), false);

        // Remote plots live on another backend's world. They stay out of every
        // local index so protection, upkeep, and mutation paths only ever see
        // local plots; network GUIs read them via getNetworkPlots().
        if (isRemotePlot(plot)) {
            remotePlots.put(plot.getPlotId(), plot);
            membershipStamp.incrementAndGet();
            if (alreadyIndexed) chunkIndex.deindex(plot);
            return;
        }

        plotsByOwner.computeIfAbsent(plot.getOwner(), k -> ConcurrentHashMap.newKeySet()).add(plot);
        membershipStamp.incrementAndGet();
        if (alreadyIndexed) chunkIndex.reindex(plot);
        else indexPlot(plot);
    }

    /** Whether this plot belongs to another backend in a shared-DB network. */
    public boolean isRemotePlot(Plot plot) {
        if (plot == null) return false;
        String local = configuredNetworkServerName();
        return plot.isRemote(local);
    }

    private void removePlotByIdEverywhere(UUID plotId) {
        removePlotByIdEverywhere(plotId, true);
    }

    /**
     * @param touchChunkIndex false when the same plot is about to be re-added,
     *                         so the chunk index stays live across the move
     */
    private void removePlotByIdEverywhere(UUID plotId, boolean touchChunkIndex) {
        if (plotId == null) return;

        remotePlots.remove(plotId);

        for (Map.Entry<UUID, Set<Plot>> entry : plotsByOwner.entrySet()) {
            Set<Plot> set = entry.getValue();
            if (set == null || set.isEmpty()) continue;

            Plot found = null;
            for (Plot p : set) {
                if (p != null && plotId.equals(p.getPlotId())) { found = p; break; }
            }
            if (found != null) {
                set.remove(found);
                if (touchChunkIndex) deIndexPlot(found);
            }
        }
        membershipStamp.incrementAndGet();
    }

    private void indexPlot(Plot plot) {
        chunkIndex.index(plot);
    }

    private void deIndexPlot(Plot plot) {
        chunkIndex.deindex(plot);
    }

    // --- IDataStore: Modifications ---

    @Override
    public void createPlot(UUID owner, Location c1, Location c2) {
        if (owner == null || c1 == null || c2 == null || c1.getWorld() == null || c2.getWorld() == null) return;

        UUID id = UUID.randomUUID();
        String ownerName = Bukkit.getOfflinePlayer(owner).getName();

        int x1 = Math.min(c1.getBlockX(), c2.getBlockX());
        int x2 = Math.max(c1.getBlockX(), c2.getBlockX());
        int z1 = Math.min(c1.getBlockZ(), c2.getBlockZ());
        int z2 = Math.max(c1.getBlockZ(), c2.getBlockZ());

        Plot plot = new Plot(id, owner, ownerName, c1.getWorld().getName(), x1, z1, x2, z2, System.currentTimeMillis());
        String localServer = configuredNetworkServerName();
        if (localServer != null) plot.setServer(localServer);
        addPlot(plot);
    }

    @Override
    public void addPlot(Plot plot) {
        if (plot == null) return;
        cachePlot(plot);
        savePlot(plot);
        isDirty = true;
    }

    @Override
    public void reindexPlot(Plot plot) {
        if (plot == null) return;
        cachePlot(plot);
        isDirty = true;
    }

    @Override
    public void removePlot(UUID owner, UUID plotId) {
        removePlot(owner, plotId, null);
    }

    @Override
    public void removePlot(UUID owner, UUID plotId, Runnable afterDurableDelete) {
        if (owner == null || plotId == null) return;

        Plot removedPlot = getAllPlots().stream()
                .filter(plot -> plot != null && plotId.equals(plot.getPlotId()))
                .findFirst()
                .orElse(null);

        // A remote (other-backend) plot must never be deleted by this server —
        // drop it from the remote listing index only.
        if (removedPlot == null && remotePlots.containsKey(plotId)) {
            remotePlots.remove(plotId);
            membershipStamp.incrementAndGet();
            return;
        }

        // Hard dedupe kill-switch: removes plotId from any cached owner set + chunk index
        removePlotByIdEverywhere(plotId);

        firePlotDeleted(removedPlot);

        queueDb(() -> {
            try (Connection conn = hikari.getConnection()) {
                try (PreparedStatement ps = conn.prepareStatement(DELETE_PLOT)) {
                    ps.setString(1, plotId.toString());
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(DELETE_ZONES_BY_PLOT)) {
                    ps.setString(1, plotId.toString());
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(DELETE_ZONE_META_BY_PLOT)) {
                    ps.setString(1, plotId.toString() + ":%");
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(DELETE_ZONE_GUESTS_BY_PLOT)) {
                    ps.setString(1, plotId.toString() + ":%");
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(DELETE_STALLS_BY_PLOT)) {
                    ps.setString(1, plotId.toString());
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(DELETE_STALL_LISTINGS_BY_PLOT)) {
                    ps.setString(1, plotId.toString() + ":%");
                    ps.executeUpdate();
                }
            } catch (SQLException error) {
                log.warn("log_storage_plot_remove_failed", "Failed to remove plot {PLOT} from SQL storage: {ERROR}",
                        error, "PLOT", String.valueOf(plotId));
                return; // not durable — the callback stays un-run (#199).
            }
            if (afterDurableDelete != null) {
                try {
                    afterDurableDelete.run();
                } catch (Exception callbackError) {
                    logDbFailure("removePlot.afterDurableDelete", callbackError);
                }
            }
        });

        isDirty = true;
    }

    @Override
    public void removeAllPlots(UUID owner) {
        if (owner == null) return;

        Set<Plot> owned = plotsByOwner.remove(owner);
        membershipStamp.incrementAndGet();
        if (owned != null) {
            for (Plot plot : owned) {
                if (plot != null) {
                    deIndexPlot(plot);
                    firePlotDeleted(plot);
                }
            }
        }

        queueDb(() -> {
            try (Connection conn = hikari.getConnection()) {
                List<String> plotIds = new ArrayList<>();
                try (PreparedStatement sel = conn.prepareStatement(SELECT_PLOT_IDS_BY_OWNER)) {
                    sel.setString(1, owner.toString());
                    try (ResultSet rs = sel.executeQuery()) {
                        while (rs.next()) {
                            String pid = rs.getString(1);
                            if (pid != null) plotIds.add(pid);
                        }
                    }
                }

                if (!plotIds.isEmpty()) {
                    try (PreparedStatement delZones = conn.prepareStatement(DELETE_ZONES_BY_PLOT)) {
                        for (String pid : plotIds) {
                            delZones.setString(1, pid);
                            delZones.addBatch();
                        }
                        delZones.executeBatch();
                    }
                    try (PreparedStatement delZoneMeta = conn.prepareStatement(DELETE_ZONE_META_BY_PLOT)) {
                        for (String pid : plotIds) {
                            delZoneMeta.setString(1, pid + ":%");
                            delZoneMeta.addBatch();
                        }
                        delZoneMeta.executeBatch();
                    }
                    try (PreparedStatement delZoneGuests = conn.prepareStatement(DELETE_ZONE_GUESTS_BY_PLOT)) {
                        for (String pid : plotIds) {
                            delZoneGuests.setString(1, pid + ":%");
                            delZoneGuests.addBatch();
                        }
                        delZoneGuests.executeBatch();
                    }
                    try (PreparedStatement delStalls = conn.prepareStatement(DELETE_STALLS_BY_PLOT)) {
                        for (String pid : plotIds) {
                            delStalls.setString(1, pid);
                            delStalls.addBatch();
                        }
                        delStalls.executeBatch();
                    }
                    try (PreparedStatement delStallListings = conn.prepareStatement(DELETE_STALL_LISTINGS_BY_PLOT)) {
                        for (String pid : plotIds) {
                            delStallListings.setString(1, pid + ":%");
                            delStallListings.addBatch();
                        }
                        delStallListings.executeBatch();
                    }
                }

                try (PreparedStatement ps = conn.prepareStatement(DELETE_PLOTS_BY_OWNER)) {
                    ps.setString(1, owner.toString());
                    ps.executeUpdate();
                }
            } catch (SQLException ignored) {}
        });

        isDirty = true;
    }

    @Override
    public void addPlayerRole(Plot plot, UUID uuid, String role) {
        if (plot == null || uuid == null) return;
        plot.setRole(uuid, role);
        savePlot(plot);
        isDirty = true;
    }

    @Override
    public void removePlayerRole(Plot plot, UUID uuid) {
        if (plot == null || uuid == null) return;
        plot.removeRole(uuid);
        savePlot(plot);
        isDirty = true;
    }

    @Override
    public void changePlotOwner(Plot plot, UUID newOwner, String newOwnerName) {
        if (plot == null || newOwner == null) return;

        UUID plotId = plot.getPlotId();
        UUID oldOwner = plot.getOwner();

        // Drop owner-set copies without de-indexing; cachePlot reindexes in place.
        removePlotByIdEverywhere(plotId, false);

        // Update the plot itself
        plot.internalSetOwner(newOwner, newOwnerName);

        // A change of hands starts the new owner clean: the previous members,
        // bans, guest passes and the old owner's named heir must not survive
        // a sale or transfer (they would keep access — or reclaim the plot).
        plot.clearPlayerAccess();
        plot.setHeir(null);

        // Re-cache under the correct owner + re-index into chunks
        cachePlot(plot);

        savePlot(plot);
        isDirty = true;
    }

    @Override
    /**
     * Atomic bounds update: index the NEW footprint before the bounds flip so
     * other regions never see a wilderness window, then drop old-only chunk
     * entries via the recorded footprint.
     */
    public void updatePlotBounds(Plot plot, int x1, int z1, int x2, int z2) {
        if (plot == null) return;
        synchronized (pendingLock) {
            chunkIndex.rebound(plot, x1, z1, x2, z2);
            plot.setBounds(x1, z1, x2, z2);
            membershipStamp.incrementAndGet();
            savePlot(plot);
            isDirty = true;
        }
    }

    @Override
    public void removeBannedPlots() {
        List<UUID> banned = new ArrayList<>();
        try {
            for (org.bukkit.OfflinePlayer player : Bukkit.getBannedPlayers()) {
                if (player != null && player.getUniqueId() != null) banned.add(player.getUniqueId());
            }
        } catch (RuntimeException e) {
            Safe.note("SQLDataStore.removeBannedPlots", e);
            return;
        }
        // PlotDeleteEvent is fired by removeAllPlots on the calling thread.
        // Ban wipes must run that on the global region, not a plot region (#126).
        scheduleOnGlobalRegion(() -> {
            for (UUID id : banned) removeAllPlots(id);
        });
    }

    /**
     * {@code PlotDeleteEvent} is synchronous. On a tick thread it runs inline
     * so a region that already owns the plot can react. Off the tick thread
     * (async ban sweep, or a region thread the server does not report as
     * primary) it moves to the global region (#105, #126).
     */
    private void firePlotDeleted(Plot plot) {
        if (plot == null) return;
        Runnable fire = () -> Bukkit.getPluginManager().callEvent(new PlotDeleteEvent(plot));
        if (onTickThread()) {
            fire.run();
            return;
        }
        scheduleOnGlobalRegion(fire);
    }

    private boolean onTickThread() {
        return Safe.get(() -> Bukkit.isPrimaryThread(), true, "SQLDataStore.onTickThread");
    }

    private void scheduleOnGlobalRegion(Runnable task) {
        AegisScheduler scheduler = plugin == null ? null : plugin.scheduler();
        if (scheduler == null) {
            task.run();
            return;
        }
        AegisScheduler.DispatchResult result = scheduler.runGlobal(task);
        if (result == null) {
            task.run();
            return;
        }
        if (!result.accepted()) {
            log.warn("log_storage_wipe_not_scheduled", "Banned-plot wipe was not scheduled ({RESULT})",
                    "RESULT", String.valueOf(result));
        }
    }

    // --- Role Flag State ---

    @Override
    public TriState getRoleFlagState(Plot plot, String roleId, String flagKey) {
        if (plot == null || roleId == null || flagKey == null) return TriState.INHERIT;
        return plot.getRoleFlagState(roleId, flagKey);
    }

    @Override
    public void setRoleFlagState(Plot plot, String roleId, String flagKey, TriState state) {
        if (plot == null || roleId == null || flagKey == null) return;
        plot.setRoleFlagState(roleId, flagKey, state == null ? TriState.INHERIT : state);
        savePlot(plot);
        isDirty = true;
    }

    @Override
    public TriState getMemberFlagState(Plot plot, UUID memberId, String flagKey) {
        if (plot == null || memberId == null || flagKey == null) return TriState.INHERIT;
        return plot.getMemberFlagState(memberId, flagKey);
    }

    @Override
    public void setMemberFlagState(Plot plot, UUID memberId, String flagKey, TriState state) {
        if (plot == null || memberId == null || flagKey == null) return;
        plot.setMemberFlagState(memberId, flagKey, state == null ? TriState.INHERIT : state);
        savePlot(plot);
        isDirty = true;
    }

    // --- Wilderness ---

    @Override
    public void logWildernessBlock(Location loc, String oldMat, String newMat, UUID playerUUID) {
        if (loc == null || loc.getWorld() == null || playerUUID == null) return;

        String worldName = loc.getWorld().getName();
        int x = loc.getBlockX();
        int y = loc.getBlockY();
        int z = loc.getBlockZ();

        queueDb(() -> {
            try (Connection conn = hikari.getConnection();
                 PreparedStatement ps = conn.prepareStatement(LOG_WILDERNESS)) {
                ps.setString(1, worldName);
                ps.setInt(2, x);
                ps.setInt(3, y);
                ps.setInt(4, z);
                ps.setString(5, oldMat);
                ps.setString(6, newMat);
                ps.setLong(7, System.currentTimeMillis());
                ps.setString(8, playerUUID.toString());
                ps.setString(9, configuredNetworkServerName());
                ps.executeUpdate();
            } catch (SQLException error) {
                log.warn("log_storage_wild_record_failed", "Failed to persist wilderness restoration record at "
                        + "{WORLD} {X},{Y},{Z}: {ERROR}", error,
                        "WORLD", worldName, "X", String.valueOf(x), "Y", String.valueOf(y), "Z", String.valueOf(z));
            }
        });
    }

    @Override
    public void revertWildernessBlocks(long timestamp, int limit) {
        if (limit <= 0) return;

        queueDb(() -> {
            List<WildernessRevertRow> rows = new ArrayList<>();
            String localServer = configuredNetworkServerName();
            String query = localServer != null ? GET_REVERTABLE_BLOCKS_SCOPED : GET_REVERTABLE_BLOCKS;
            try (Connection conn = hikari.getConnection();
                 PreparedStatement ps = conn.prepareStatement(query)) {

                ps.setLong(1, timestamp);
                if (localServer != null) {
                    ps.setString(2, localServer);
                    ps.setInt(3, limit);
                } else {
                    ps.setInt(2, limit);
                }

                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        long id = rs.getLong("id");
                        if (!wildernessRevertsInFlight.add(id)) continue;

                        String worldName = rs.getString("world");
                        int x = rs.getInt("x");
                        int y = rs.getInt("y");
                        int z = rs.getInt("z");
                        String oldMat = rs.getString("old_material");

                        if (worldName == null || oldMat == null) {
                            wildernessRevertsInFlight.remove(id);
                            continue;
                        }

                        rows.add(new WildernessRevertRow(id, worldName, x, y, z, oldMat));
                    }
                }

            } catch (SQLException error) {
                for (WildernessRevertRow row : rows) wildernessRevertsInFlight.remove(row.id());
                log.warn("log_storage_wild_read_failed", "Failed to read wilderness restoration records: {ERROR}", error);
                return;
            }

            if (!rows.isEmpty()) {
                plugin.runSync(() -> rows.forEach(this::scheduleWildernessRevert));
            }
        });
    }

    private void scheduleWildernessRevert(WildernessRevertRow row) {
        World world = Bukkit.getWorld(row.worldName());
        Material material = Material.matchMaterial(row.materialName());
        if (world == null || material == null) {
            wildernessRevertsInFlight.remove(row.id());
            return;
        }

        Location location = new Location(world, row.x(), row.y(), row.z());
        plugin.runAt(location, () -> {
            try {
                Block block = location.getBlock();
                BlockData before = block.getBlockData();
                block.setType(material, false);
                if (plugin.blockChanges() != null) {
                    plugin.blockChanges().logChange(location, before, block.getBlockData());
                }
                acknowledgeWildernessRevert(row.id());
            } catch (Exception error) {
                wildernessRevertsInFlight.remove(row.id());
                log.warn("log_storage_wild_restore_failed", "Wilderness restoration failed at "
                        + "{WORLD} {X},{Y},{Z}: {ERROR}", error,
                        "WORLD", row.worldName(), "X", String.valueOf(row.x()),
                        "Y", String.valueOf(row.y()), "Z", String.valueOf(row.z()));
            }
        });
    }

    private void acknowledgeWildernessRevert(long id) {
        queueDb(() -> {
            try (Connection conn = hikari.getConnection();
                 PreparedStatement delete = conn.prepareStatement(DELETE_WILDERNESS_BY_ID)) {
                delete.setLong(1, id);
                delete.executeUpdate();
            } catch (SQLException error) {
                log.warn("log_storage_wild_ack_failed", "Restored wilderness block but could not acknowledge record {ID}: {ERROR}",
                        error, "ID", String.valueOf(id));
            } finally {
                wildernessRevertsInFlight.remove(id);
            }
        });
    }

    // --- Accessors (NEVER NULL) ---

    @Override public boolean isDirty() { return isDirty; }
    @Override public void setDirty(boolean dirty) { this.isDirty = dirty; }

    @Override
    public List<Plot> getPlots(UUID owner) {
        if (owner == null) return Collections.emptyList();
        Set<Plot> set = plotsByOwner.get(owner);
        if (set == null || set.isEmpty()) return Collections.emptyList();
        return new ArrayList<>(set);
    }

    @Override
    public Plot getPlot(UUID owner, UUID plotId) {
        if (owner == null || plotId == null) return null;
        Set<Plot> set = plotsByOwner.get(owner);
        if (set == null || set.isEmpty()) return null;
        for (Plot p : set) if (p != null && plotId.equals(p.getPlotId())) return p;
        return null;
    }

    @Override
    public Collection<Plot> getAllPlots() {
        Collection<Plot> cached = allPlotsCache;
        if (cached != null && allPlotsCacheStamp == membershipStamp.get()) return cached;

        Map<UUID, Plot> byId = new HashMap<>();
        for (Set<Plot> set : plotsByOwner.values()) {
            if (set == null || set.isEmpty()) continue;
            for (Plot p : set) if (p != null) byId.put(p.getPlotId(), p);
        }
        // Stamp first, then publish: a mutation landing between the read and the
        // write leaves the cache stamped stale, so the next call just rebuilds.
        allPlotsCacheStamp = membershipStamp.get();
        allPlotsCache = List.copyOf(byId.values());
        return allPlotsCache;
    }

    @Override
    public Collection<Plot> getNetworkPlots() {
        if (remotePlots.isEmpty()) return getAllPlots();
        List<Plot> out = new ArrayList<>(getAllPlots());
        out.addAll(remotePlots.values());
        return out;
    }

    @Override
    public Plot getNetworkPlotById(UUID plotId) {
        if (plotId == null) return null;
        Plot remote = remotePlots.get(plotId);
        return remote != null ? remote : getPlotById(plotId);
    }

    @Override
    public Collection<Plot> getPlotsForSale() {
        Collection<Plot> all = getAllPlots();
        if (all.isEmpty()) return Collections.emptyList();
        return all.stream().filter(Plot::isForSale).collect(Collectors.toList());
    }

    @Override
    public Collection<Plot> getPlotsForAuction() {
        Collection<Plot> all = getAllPlots();
        if (all.isEmpty()) return Collections.emptyList();
        return all.stream().filter(Plot::isForAuction).collect(Collectors.toList());
    }

    @Override
    public Plot getPlotAt(Location loc) {
        if (loc == null || loc.getWorld() == null) return null;

        String worldName = loc.getWorld().getName();
        Set<Plot> chunkPlots = chunkIndex.at(worldName, loc.getBlockX(), loc.getBlockZ());
        if (chunkPlots == null || chunkPlots.isEmpty()) return null;

        for (Plot p : chunkPlots) if (p != null && p.isInside(loc)) return p;
        return null;
    }

    @Override
    public boolean isAreaOverlapping(Plot ignore, String world, int x1, int z1, int x2, int z2) {
        if (world == null || world.isEmpty()) return false;

        Map<String, Set<Plot>> worldMap = chunkIndex.worldMap(world);
        if (worldMap == null || worldMap.isEmpty()) return false;

        int minX = Math.min(x1, x2), maxX = Math.max(x1, x2);
        int minZ = Math.min(z1, z2), maxZ = Math.max(z1, z2);

        int cMinX = minX >> 4, cMaxX = maxX >> 4;
        int cMinZ = minZ >> 4, cMaxZ = maxZ >> 4;

        Set<Plot> candidates = new HashSet<>();
        for (int cx = cMinX; cx <= cMaxX; cx++) {
            for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                Set<Plot> set = worldMap.get(cx + "," + cz);
                if (set != null && !set.isEmpty()) candidates.addAll(set);
            }
        }

        for (Plot p : candidates) {
            if (p == null) continue;
            if (!world.equals(p.getWorld())) continue;
            if (ignore != null && ignore.getPlotId().equals(p.getPlotId())) continue;

            if (minX <= p.getX2() && maxX >= p.getX1() && minZ <= p.getZ2() && maxZ >= p.getZ1()) {
                return true;
            }
        }
        return false;
    }

    private com.aegisguard.economy.CurrencyType parseCurrencyType(String raw) {
        if (raw == null || raw.isBlank()) return com.aegisguard.economy.CurrencyType.VAULT;
        try {
            return com.aegisguard.economy.CurrencyType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return com.aegisguard.economy.CurrencyType.VAULT;
        }
    }

    private String zoneStorageKey(Plot plot, Zone zone) {
        if (plot == null || zone == null || zone.getName() == null) return "";
        return plot.getPlotId() + ":" + zone.getName().trim().toLowerCase(Locale.ROOT);
    }

    /**
     * Borrow a JDBC connection for optional dual-write of teleport beacons.
     * Caller must close the connection.
     */
    public Connection borrowBeaconConnection() {
        Threads.assertNotTickThread("SQLDataStore.borrowBeaconConnection");
        if (hikari == null || hikari.isClosed()) return null;
        try {
            return hikari.getConnection();
        } catch (SQLException ignored) {
            return null;
        }
    }

    /** Same pool as beacons; caller must close the connection. */
    public Connection borrowCaravanConnection() {
        return borrowBeaconConnection();
    }

    // --- shutdown helper (HARDCORE EDITION) ---
    @Override
    public void shutdown() {
        try {
            stopping.set(true);

            // Let queued DB work finish
            flushPending(5000L);

            // Final sync save-all (belt + suspenders)
            try { saveSync(); } catch (Exception t) {
                log.severe("log_storage_final_save_failed", "Final SQL save during shutdown failed: {ERROR}",
                    t, "ERROR", String.valueOf(t));
            }

            // Stop executor
            dbExecutor.shutdown();
            try { dbExecutor.awaitTermination(3, TimeUnit.SECONDS); } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }

        } catch (Exception t) {
            log.severe("log_storage_shutdown_failed", "SQL data store shutdown failed: {ERROR}",
                t, "ERROR", String.valueOf(t));
        } finally {
            if (hikari != null && !hikari.isClosed()) {
                try { hikari.close(); } catch (Exception t) {
                    log.warn("log_storage_pool_close_failed", "Failed to close connection pool: {ERROR}", t);
                }
            }
        }
    }

    private void logDbFailure(String phase, Throwable t) {
        try {
            log.warn("log_storage_db_job_failed", "Background DB job failed ({PHASE}): {ERROR}",
                t, "PHASE", phase, "ERROR", String.valueOf(t));
        } catch (RuntimeException e) {
            Safe.note("SQLDataStore.logDbFailure", e);
            // Logger unavailable; nothing else we can do.
        }
    }
}
