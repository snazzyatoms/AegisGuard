package com.aegisguard.network;

import com.aegisguard.AegisGuard;
import com.aegisguard.beacon.BeaconCharges;
import com.aegisguard.data.SQLDataStore;
import com.aegisguard.network.NetworkModels.NetworkArrival;
import com.aegisguard.network.NetworkModels.NetworkServer;
import com.google.common.io.ByteArrayDataInput;
import com.google.common.io.ByteArrayDataOutput;
import com.google.common.io.ByteStreams;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * BungeeCord/Velocity network identity. Registers the standard "BungeeCord"
 * plugin channel for proxy hops ({@code Connect}/{@code GetServers}), maintains
 * the servers-registry heartbeat, and exposes
 * {@link #sendToServer(Player, String)}. Cross-server events ride the shared
 * DB event bus — no custom plugin channel exists, so a client can never inject
 * forged relay traffic.
 *
 * <p>Requires {@code network.enabled: true}, a shared MySQL/MariaDB backend
 * (YML/SQLite are per-server and cannot network), and {@code network.server_name}
 * matching this backend's name in the proxy config. On misconfiguration the
 * service logs a warning and disables itself — the plugin keeps working
 * single-server.</p>
 */
public final class NetworkService implements PluginMessageListener {

    public static final String BUNGEE_CHANNEL = "BungeeCord";

    private final AegisGuard plugin;
    private final NetworkStore store;

    private volatile boolean networked;
    private volatile String serverName;
    private volatile String displayName;
    /** Unique identity for this boot — detects two backends sharing one server_name. */
    private final String instanceId = java.util.UUID.randomUUID().toString();
    /** Set when we yielded a duplicate-name conflict — stop() must not deregister the winner's row. */
    private volatile boolean nameConflicted;
    private volatile List<NetworkServer> servers = List.of();
    private final AtomicBoolean nameVerified = new AtomicBoolean();
    /** Offset between this JVM's clock and the shared DB clock, refreshed by heartbeat. */
    private volatile long dbOffsetMs = 0L;

    private Object heartbeatTask;

    public NetworkService(AegisGuard plugin) {
        this.plugin = plugin;
        this.store = new NetworkStore(plugin);
    }

    /** Validate config + backend, register channels, start the heartbeat. */
    public void start() {
        if (!plugin.getConfig().getBoolean("network.enabled", false)) {
            networked = false;
            return;
        }

        String backend = resolveBackend();
        boolean sharedSql = "mysql".equals(backend) || "mariadb".equals(backend);
        if (!sharedSql) {
            plugin.getLogger().warning("[Network] network.enabled requires storage backend 'mysql' or 'mariadb' " +
                    "with the SAME database on every server (found '" + backend + "'). Network features disabled.");
            networked = false;
            return;
        }
        if (!(plugin.store() instanceof SQLDataStore)) {
            plugin.getLogger().warning("[Network] network.enabled but the live data store is not SQLDataStore. Network features disabled.");
            networked = false;
            return;
        }

        String configured = plugin.getConfig().getString("network.server_name", "");
        if (configured == null || configured.isBlank()) {
            plugin.getLogger().warning("[Network] network.enabled is true but network.server_name is empty. " +
                    "Set it to this backend's name in the proxy config. Network features disabled.");
            networked = false;
            return;
        }
        serverName = configured.trim();
        String label = plugin.getConfig().getString("network.display_name", "");
        displayName = label == null || label.isBlank() ? serverName : label.trim();

        try {
            var messenger = plugin.getServer().getMessenger();
            messenger.registerOutgoingPluginChannel(plugin, BUNGEE_CHANNEL);
            messenger.registerIncomingPluginChannel(plugin, BUNGEE_CHANNEL, this);
        } catch (Throwable t) {
            plugin.getLogger().warning("[Network] Failed to register plugin channels: " + t.getMessage());
            networked = false;
            return;
        }

        networked = true;
        plugin.getLogger().info("[Network] Online as '" + serverName + "' (" + displayName + ").");

        // Immediate + recurring heartbeat (SQL — always off the main thread).
        plugin.scheduler().runAsync(this::heartbeatNow);
        long period = Math.max(5L, plugin.getConfig().getLong("network.heartbeat_seconds", 30L));
        heartbeatTask = plugin.scheduler().runAsyncRepeating(this::heartbeatNow, period, period);
    }

    public void stop() {
        networked = false;
        if (heartbeatTask != null) {
            try { plugin.scheduler().cancel(heartbeatTask); } catch (Throwable ignored) { }
            heartbeatTask = null;
        }
        try {
            // Instance-conditional delete — after a duplicate-name conflict this
            // is a no-op, so we never remove the surviving backend's row.
            store.deregisterServer(serverName, instanceId);
            if (!nameConflicted) store.clearOwnArenas(serverName);
        } catch (Throwable ignored) { }
        try {
            var messenger = plugin.getServer().getMessenger();
            messenger.unregisterIncomingPluginChannel(plugin, BUNGEE_CHANNEL, this);
            messenger.unregisterOutgoingPluginChannel(plugin, BUNGEE_CHANNEL);
        } catch (Throwable ignored) { }
    }

    public NetworkStore store() {
        return store;
    }

    public boolean isNetworked() {
        return networked;
    }

    /** This backend's name as configured (should match the proxy's name for us). */
    public String serverName() {
        return serverName;
    }

    public String displayName() {
        return displayName;
    }

    /** All registered servers (cache refreshed by heartbeat). */
    public List<NetworkServer> servers() {
        return servers;
    }

    /** Registered servers other than this one. */
    public List<NetworkServer> remoteServers() {
        List<NetworkServer> out = new ArrayList<>();
        for (NetworkServer s : servers) {
            if (s != null && s.serverName() != null && !s.serverName().equalsIgnoreCase(serverName)) {
                out.add(s);
            }
        }
        return out;
    }

    public NetworkServer findServer(String name) {
        if (name == null) return null;
        for (NetworkServer s : servers) {
            if (s != null && name.equalsIgnoreCase(s.serverName())) return s;
        }
        return null;
    }

    public long offlineAfterMillis() {
        return Math.max(10L, plugin.getConfig().getLong("network.offline_after_seconds", 120L)) * 1000L;
    }

    public boolean isServerOnline(String name) {
        NetworkServer server = findServer(name);
        return server != null && server.isOnlineAt(networkNow(), offlineAfterMillis());
    }

    /**
     * "Now" on the shared database clock — the canonical time base for the
     * network tables (last_seen, expires_at, created_at). Falls back to the
     * local clock until the first successful heartbeat.
     */
    public long networkNow() {
        return System.currentTimeMillis() + dbOffsetMs;
    }

    /** Whether a plot object belongs to another backend. */
    public boolean isRemote(com.aegisguard.data.Plot plot) {
        return networked && plot != null && plot.isRemote(serverName);
    }

    /** Whether a plot belongs to this backend (or networking is off). */
    public boolean isLocal(com.aegisguard.data.Plot plot) {
        return !isRemote(plot);
    }

    // ------------------------------------------------------------------
    // Heartbeat
    // ------------------------------------------------------------------

    private void heartbeatNow() {
        if (!networked) return;
        try {
            boolean conflict = store.heartbeat(serverName, displayName,
                    plugin.getDescription().getVersion(),
                    Bukkit.getOnlinePlayers().size(), instanceId,
                    Math.max(10_000L, offlineAfterMillis()),
                    plugin.worldRules() == null ? "" : plugin.worldRules().summaryString());
            if (conflict) {
                nameConflicted = true;
                networked = false;
                if (heartbeatTask != null) {
                    try { plugin.scheduler().cancel(heartbeatTask); } catch (Throwable ignored) { }
                    heartbeatTask = null;
                }
                plugin.getLogger().severe("[Network] DUPLICATE SERVER NAME '" + serverName + "' — another live " +
                        "backend already owns this identity (a different instance_id is heartbeating it). " +
                        "This backend yielded and disabled networking. Give each server a unique " +
                        "network.server_name matching the proxy config.");
                return;
            }
            Long dbNow = store.dbNowMillis();
            if (dbNow != null) dbOffsetMs = dbNow - System.currentTimeMillis();
            List<NetworkServer> fresh = store.servers();
            if (fresh != null) servers = new CopyOnWriteArrayList<>(fresh);
            // Paid pad hops abandoned mid-flight (proxy drop, player logged off)
            // would lose the departure fee — refund them. The row is claimed
            // atomically first so exactly one backend pays (#103).
            if (plugin.networkTravel() != null) {
                for (NetworkArrival expired : store.expiredArrivals()) {
                    BeaconCharges.TripCost fee =
                            NetworkTravelService.decodePadFee(expired.payload());
                    if (fee != null
                            && store.claimExpiredArrival(expired.playerUuid(), expired.expiresAt())) {
                        plugin.networkTravel().refundPadFeeOffline(expired.playerUuid(), fee);
                    }
                }
            }
            // prune skips rows still carrying a fee — those are only removed
            // by the atomic claim above, so no paid fee is ever dropped.
            store.pruneExpiredArrivals();
            store.pruneEvents(300_000L);
            publishArenaCatalog();
            verifyServerName();
        } catch (Throwable t) {
            plugin.getLogger().log(java.util.logging.Level.FINE, "[Network] heartbeat failed: " + t.getMessage());
        }
    }

    /**
     * Advertise this backend's arenas to the network so other servers can list
     * and route players to them. Rows ride the same DB-clock heartbeat as the
     * server registry; stale/removed arenas prune themselves out.
     */
    private void publishArenaCatalog() {
        try {
            if (!plugin.getConfig().getBoolean("network.arenas.publish", false)) return;
            com.aegisguard.arena.ArenaService arenas = plugin.arena();
            if (arenas == null || !arenas.isEnabled()) {
                store.publishArenas(serverName, List.of());
                return;
            }
            store.publishArenas(serverName, arenas.networkCatalog());
        } catch (Throwable t) {
            plugin.getLogger().log(java.util.logging.Level.FINE,
                    "[Network] arena publish failed: " + t.getMessage());
        }
    }

    /** Force an immediate registry refresh (admin command / tests). */
    public void refreshServers() {
        try {
            List<NetworkServer> fresh = store.servers();
            if (fresh != null) {
                servers = new CopyOnWriteArrayList<>(fresh);
                warnOnVersionDrift(fresh);
            }
        } catch (Throwable t) {
            plugin.getLogger().log(java.util.logging.Level.FINE, "[Network] server refresh failed: " + t.getMessage());
        }
    }

    private long lastVersionDriftWarnAt;
    /**
     * Warn (rate-limited) when registry rows show backends running a different
     * plugin version — rolling upgrades are the case where bus payloads and
     * rows stamped with unknown protocol versions must be skipped (#80.1).
     */
    private void warnOnVersionDrift(List<NetworkServer> fresh) {
        String own = plugin.getDescription().getVersion();
        StringBuilder drift = new StringBuilder();
        for (NetworkServer s : fresh) {
            if (s == null || s.pluginVersion() == null) continue;
            if (s.serverName() != null && s.serverName().equalsIgnoreCase(serverName)) continue;
            if (!s.pluginVersion().equals(own)) {
                if (drift.length() > 0) drift.append(", ");
                drift.append(s.serverName()).append('(').append(s.pluginVersion()).append(')');
            }
        }
        if (drift.length() == 0) return;
        long now = System.currentTimeMillis();
        if (now - lastVersionDriftWarnAt < 600_000L) return;
        lastVersionDriftWarnAt = now;
        plugin.getLogger().warning("[Network] Version drift: " + own + " here vs " + drift
                + " — unknown-protocol events are skipped until versions match.");
    }

    // ------------------------------------------------------------------
    // Proxy hops (Connect / ConnectOther / Forward)
    // ------------------------------------------------------------------

    /** Ask the proxy to move a player to another backend server. */
    public boolean sendToServer(Player player, String targetServer) {
        if (!networked || player == null || targetServer == null || targetServer.isBlank()) return false;
        try {
            ByteArrayDataOutput out = ByteStreams.newDataOutput();
            out.writeUTF("Connect");
            out.writeUTF(targetServer);
            player.sendPluginMessage(plugin, BUNGEE_CHANNEL, out.toByteArray());
            return true;
        } catch (Throwable t) {
            plugin.getLogger().log(java.util.logging.Level.FINE,
                    "[Network] Connect send failed for " + player.getName() + ": " + t.getMessage());
            return false;
        }
    }

    /**
     * Verify our configured server_name is one the proxy actually knows.
     * Needs a player online to carry the query — safe to call repeatedly.
     */
    public void verifyServerName() {
        Player carrier = Bukkit.getOnlinePlayers().stream().findFirst().orElse(null);
        if (!networked || carrier == null || nameVerified.get()) return;
        // Plugin messages ride the player's connection — entity thread on Folia.
        try {
            plugin.runMain(carrier, () -> {
                if (nameVerified.get() || !networked) return;
                try {
                    ByteArrayDataOutput out = ByteStreams.newDataOutput();
                    out.writeUTF("GetServers");
                    carrier.sendPluginMessage(plugin, BUNGEE_CHANNEL, out.toByteArray());
                } catch (Throwable t) {
                    plugin.getLogger().log(java.util.logging.Level.FINE,
                            "[Network] GetServers query failed: " + t.getMessage());
                }
            });
        } catch (Throwable t) {
            plugin.getLogger().log(java.util.logging.Level.FINE,
                    "[Network] GetServers query failed: " + t.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // PluginMessageListener
    // ------------------------------------------------------------------

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (BUNGEE_CHANNEL.equals(channel)) {
            handleBungee(message);
        }
    }

    private void handleBungee(byte[] message) {
        try {
            ByteArrayDataInput in = ByteStreams.newDataInput(message);
            String sub = in.readUTF();
            if ("GetServers".equals(sub)) {
                String joined = in.readUTF();
                boolean known = false;
                String caseOnlyMatch = null;
                List<String> names = new ArrayList<>();
                for (String name : joined.split(",")) {
                    String trimmed = name.trim();
                    names.add(trimmed);
                    if (trimmed.equals(serverName)) {
                        known = true;
                    } else if (trimmed.equalsIgnoreCase(serverName)) {
                        caseOnlyMatch = trimmed;
                    }
                }
                nameVerified.set(true);
                if (!known && caseOnlyMatch != null) {
                    // BungeeCord/Velocity server names are case-sensitive for
                    // Connect — a case-only match is a misconfiguration, and
                    // hops would fail against the configured spelling. Adopt
                    // the proxy's exact spelling so Connect still works.
                    plugin.getLogger().warning("[Network] network.server_name '" + serverName +
                            "' differs only in case from the proxy's '" + caseOnlyMatch +
                            "'. Proxies are case-sensitive — fix the config; using the proxy spelling until then.");
                    String wrongCase = serverName;
                    serverName = caseOnlyMatch;
                    // Remove the row heartbeats already wrote under the wrong-case
                    // name — the conditional delete only touches OUR instance.
                    final String stale = wrongCase;
                    plugin.scheduler().runAsync(() -> store.deregisterServer(stale, instanceId));
                } else if (!known) {
                    plugin.getLogger().warning("[Network] Proxy does not list a server named '" + serverName +
                            "'. Known servers: " + names + ". Fix network.server_name to match the proxy config.");
                }
            }
        } catch (Throwable t) {
            plugin.getLogger().log(java.util.logging.Level.FINE,
                    "[Network] Bad BungeeCord reply: " + t.getMessage());
        }
    }

    private String resolveBackend() {
        String configured = plugin.getConfig().getString("storage.type");
        if (configured == null || configured.isBlank()) {
            configured = plugin.getConfig().getString("storage.backend", "sqlite");
        }
        return configured == null ? "sqlite" : configured.trim().toLowerCase(Locale.ROOT);
    }
}
