package com.aegisguard.network;

import com.aegisguard.util.Vars;
import com.aegisguard.AegisGuard;
import com.aegisguard.beacon.BeaconCharges;
import com.aegisguard.beacon.BeaconService;
import com.aegisguard.beacon.TeleportBeacon;
import com.aegisguard.data.Plot;
import com.aegisguard.economy.Payouts;
import com.aegisguard.network.NetworkModels.NetworkArrival;
import com.aegisguard.network.NetworkModels.NetworkArrival.ArrivalKind;
import com.aegisguard.travel.SafeTravelResult;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.UUID;

/**
 * Cross-server travel. The sender writes a pending arrival row and asks the
 * proxy to Connect the player to the target backend; that backend consumes the
 * row on join and lands the player honoring the destination's arrival rules
 * (classic → safe travel to spawn; beacon-arrival → public pad).
 *
 * <p>Everything is DB-backed so it works with zero players online on the
 * target; plugin messages only carry the player.</p>
 */
public final class NetworkTravelService {

    private final AegisGuard plugin;

    public NetworkTravelService(AegisGuard plugin) {
        this.plugin = plugin;
    }

    private NetworkService net() {
        return plugin.network();
    }

    private boolean ready() {
        NetworkService n = net();
        return n != null && n.isNetworked()
                && plugin.getConfig().getBoolean("network.travel.cross_server_travel", true);
    }

    // ------------------------------------------------------------------
    // Send side
    // ------------------------------------------------------------------

    /**
     * Hop the player to {@code targetServer} to land at {@code plot}'s arrival
     * point. Returns true when the proxy hop was requested.
     */
    public boolean sendToPlot(Player player, Plot plot, String targetServer) {
        if (!ready() || player == null || plot == null || targetServer == null) return false;
        if (!preHopGuard(player)) return false;
        if (!net().isServerOnline(targetServer)) {
            send(player, "visit_fail_server_offline", "&cThat server is currently offline.");
            return false;
        }

        long now = System.currentTimeMillis();
        long ttl = Math.max(15L, plugin.getConfig().getLong("network.arrival_ttl_seconds", 90L)) * 1000L;
        Location dest = plot.getSpawnLocation() != null
                ? plot.getSpawnLocation()
                : safeCenter(plot);
        NetworkArrival arrival = new NetworkArrival(
                player.getUniqueId(),
                targetServer,
                plot.isServerWarp() ? ArrivalKind.SERVER_WARP : ArrivalKind.PLOT_SPAWN,
                plot.getPlotId(),
                null,
                dest != null && dest.getWorld() != null ? dest.getWorld().getName() : plot.getWorld(),
                dest != null ? dest.getX() : 0,
                dest != null ? dest.getY() : 0,
                dest != null ? dest.getZ() : 0,
                player.getLocation().getYaw(),
                player.getLocation().getPitch(),
                now, now + ttl);

        commitArrivalAndHop(player, arrival, targetServer,
                "network_sending_to_server", "&7Sending you to &b{SERVER}&7...");
        return true;
    }

    /**
     * Pre-hop guard shared by every player-initiated send path. Proxy hops are
     * not PlayerTeleportEvents, so without this they bypass arena containment,
     * combat tag and the travel cooldown entirely — and the destination lands
     * arrivals with player guards off, so the source is the only checkpoint.
     * System-initiated moves (sendHomeFromArena after a run) deliberately skip
     * this, same as kick/ban travels do.
     */
    private boolean preHopGuard(Player player) {
        if (plugin.arena() != null
                && plugin.arena().getRunForPlayer(player.getUniqueId()) != null) {
            send(player, "arena_already_in_run", "&cYou are already in an arena run.");
            return false;
        }
        if (plugin.safeTravel() != null) {
            SafeTravelResult denied = plugin.safeTravel().checkNetworkHop(player,
                    com.aegisguard.travel.SafeTravelService.Kind.VISIT);
            if (denied != null && !denied.isSuccess()) return false;
        }
        return true;
    }

    /**
     * Shared hop tail: commit the arrival row, and only then send the proxy
     * Connect. A failed write keeps the player here with an honest message
     * (they'd otherwise land at the destination's default spawn); a refused
     * Connect deletes the row so the next arrival here isn't hijacked by a
     * stale handoff.
     */
    private void commitArrivalAndHop(Player player, NetworkArrival arrival, String targetServer,
                                     String sendingKey, String sendingFallback) {
        plugin.scheduler().runAsync(() -> {
            if (!net().store().writeArrival(arrival)) {
                plugin.scheduler().runEntity(player, () ->
                        send(player, "network_travel_write_failed",
                                "&cThe network did not confirm your trip — you were not moved. Please try again."),
                        null);
                return;
            }
            plugin.scheduler().runEntity(player, () -> {
                if (!net().sendToServer(player, targetServer)) {
                    plugin.scheduler().runAsync(() ->
                            net().store().deleteArrival(player.getUniqueId()));
                    send(player, "visit_fail_server_offline", "&cCould not reach that server.");
                    return;
                }
                send(player, sendingKey, sendingFallback,
                        Vars.of("SERVER", serverLabel(targetServer)));
                if (plugin.safeTravel() != null) plugin.safeTravel().recordNetworkHop(player);
                player.closeInventory();
            }, null);
        });
    }

    /**
     * Hop the player to {@code targetServer} to join arena {@code arenaId}
     * there. The arrival payload carries the arena id and this backend's name
     * so the host can auto-join the player and route them home afterwards.
     */
    public boolean sendToArenaJoin(Player player, String targetServer, String arenaId) {
        if (!ready() || player == null || targetServer == null || targetServer.isBlank()
                || arenaId == null || arenaId.isBlank()) return false;
        // A player mid-run on this backend can't join another arena elsewhere —
        // hopping would orphan their slot here. preHopGuard covers it plus
        // combat/cooldown.
        if (!preHopGuard(player)) return false;
        if (!net().isServerOnline(targetServer)) {
            send(player, "visit_fail_server_offline", "&cThat server is currently offline.");
            return false;
        }
        long now = System.currentTimeMillis();
        long ttl = Math.max(15L, plugin.getConfig().getLong("network.arrival_ttl_seconds", 90L)) * 1000L;
        String payload = arenaId + "|" + (net().serverName() == null ? "" : net().serverName());
        NetworkArrival arrival = new NetworkArrival(
                player.getUniqueId(), targetServer, ArrivalKind.ARENA_JOIN,
                null, null, null, 0, 0, 0,
                player.getLocation().getYaw(), player.getLocation().getPitch(),
                now, now + ttl, payload);
        commitArrivalAndHop(player, arrival, targetServer,
                "arena_network_travel", "&7Bearing thee to the arena upon &b{SERVER}&7...");
        return true;
    }

    /**
     * Hop the player to the arena staging zone on {@code targetServer} —
     * the arena-gate beacon target {@code rarena:<server>:hub}. The arrival
     * payload carries only the origin backend so the host can route the
     * player home when staging is unset there.
     */
    public boolean sendToArenaHub(Player player, String targetServer) {
        if (!ready() || player == null || targetServer == null || targetServer.isBlank()) return false;
        if (!preHopGuard(player)) return false;
        if (!net().isServerOnline(targetServer)) {
            send(player, "visit_fail_server_offline", "&cThat server is currently offline.");
            return false;
        }
        long now = System.currentTimeMillis();
        long ttl = Math.max(15L, plugin.getConfig().getLong("network.arrival_ttl_seconds", 90L)) * 1000L;
        String payload = "|" + (net().serverName() == null ? "" : net().serverName());
        NetworkArrival arrival = new NetworkArrival(
                player.getUniqueId(), targetServer, ArrivalKind.ARENA_STAGING,
                null, null, null, 0, 0, 0,
                player.getLocation().getYaw(), player.getLocation().getPitch(),
                now, now + ttl, payload);
        commitArrivalAndHop(player, arrival, targetServer,
                "arena_network_travel", "&7Bearing thee to the arena upon &b{SERVER}&7...");
        return true;
    }

    /**
     * Route an arena participant home after a cross-server run. Tries their
     * origin backend first; when it went offline mid-run, falls back to
     * {@code network.arena_return.fallback_server}, then the configured hub.
     * Returns false when nothing reachable exists — the caller should land the
     * player at the arena's local exit spawn instead of stranding them.
     */
    public boolean sendHomeFromArena(Player player, String originServer) {
        if (!ready() || player == null) return false;
        String me = net().serverName();
        if (originServer != null && !originServer.isBlank()
                && !originServer.equalsIgnoreCase(me)
                && net().isServerOnline(originServer)) {
            // enforceGuards=false — this is a system-initiated return after the
            // run ended; the player is still run-linked and may be combat-tagged
            // from the fight, neither of which should strand them here.
            return sendToServer(player, originServer, ArrivalKind.WORLD_SPAWN, null, null,
                    0, 0, 0, player.getLocation().getYaw(), player.getLocation().getPitch(), false);
        }
        for (String key : new String[] {
                "network.arena_return.fallback_server", "network.hub.server" }) {
            String target = plugin.getConfig().getString(key, "");
            if (target != null && !target.isBlank() && !target.equalsIgnoreCase(me)
                    && net().isServerOnline(target)
                    && sendToServer(player, target, ArrivalKind.WORLD_SPAWN, null, null,
                            0, 0, 0, player.getLocation().getYaw(), player.getLocation().getPitch(), false)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Plain server hop — hub command, servers picker, join redirect. Writes a
     * WORLD_SPAWN arrival so the destination lands the player at world spawn
     * deterministically instead of wherever they last stood there.
     */
    public boolean sendToServer(Player player, String targetServer) {
        if (player == null) return false;
        return sendToServer(player, targetServer, ArrivalKind.WORLD_SPAWN, null, null,
                0, 0, 0, player.getLocation().getYaw(), player.getLocation().getPitch());
    }

    /**
     * Full form — callers may pin a landing world/coords inside the arrival
     * (e.g. a configured hub point). Blank world lands at the destination's
     * default spawn.
     */
    private boolean sendToServer(Player player, String targetServer, ArrivalKind kind,
                                 UUID plotId, String world, double x, double y, double z,
                                 float yaw, float pitch) {
        return sendToServer(player, targetServer, kind, plotId, world, x, y, z, yaw, pitch, true);
    }

    private boolean sendToServer(Player player, String targetServer, ArrivalKind kind,
                                 UUID plotId, String world, double x, double y, double z,
                                 float yaw, float pitch, boolean enforceGuards) {
        if (!ready() || player == null || targetServer == null || targetServer.isBlank()) return false;
        if (enforceGuards && !preHopGuard(player)) return false;
        if (!net().isServerOnline(targetServer)) {
            send(player, "visit_fail_server_offline", "&cThat server is currently offline.");
            return false;
        }
        long now = System.currentTimeMillis();
        long ttl = Math.max(15L, plugin.getConfig().getLong("network.arrival_ttl_seconds", 90L)) * 1000L;
        NetworkArrival arrival = new NetworkArrival(
                player.getUniqueId(), targetServer,
                kind != null ? kind : ArrivalKind.WORLD_SPAWN,
                plotId, null, world, x, y, z, yaw, pitch,
                now, now + ttl);
        commitArrivalAndHop(player, arrival, targetServer,
                "network_sending_to_server", "&7Sending you to &b{SERVER}&7...");
        return true;
    }

    /**
     * Hub hop: send the player to the configured {@code network.hub.server},
     * landing at the configured hub world/coords or that server's world spawn.
     * Returns false when networking is off, no hub is configured, or the player
     * is already on the hub — callers then fall back to local world spawn.
     */
    public boolean sendToHub(Player player) {
        if (!ready() || player == null) return false;
        String hub = plugin.getConfig().getString("network.hub.server", "");
        if (hub == null || hub.isBlank()) return false;
        if (hub.equalsIgnoreCase(net().serverName())) return false;
        String world = plugin.getConfig().getString("network.hub.world", "");
        if (world == null || world.isBlank()) world = null;
        return sendToServer(player, hub, ArrivalKind.WORLD_SPAWN, null, world,
                plugin.getConfig().getDouble("network.hub.x", 0.0),
                plugin.getConfig().getDouble("network.hub.y", 0.0),
                plugin.getConfig().getDouble("network.hub.z", 0.0), 0f, 0f);
    }

    /**
     * Remote pad hop: a pad on this backend linked to a pad owned by another
     * server. The shared row carries coords + owning plot so the destination
     * can land the player and re-check plot entry rules.
     */
    public boolean sendToPad(Player player, NetworkStore.RemoteBeacon pad) {
        return sendToPad(player, pad, null);
    }

    /**
     * Remote pad hop carrying the fee already charged at departure. The fee rides
     * inside the arrival payload so the destination backend can settle it: pay the
     * entitled (origin-plot) owner on success, refund the traveler on failure.
     */
    public boolean sendToPad(Player player, NetworkStore.RemoteBeacon pad,
                             BeaconCharges.TripCost paid) {
        if (!ready() || player == null || pad == null
                || pad.server() == null || pad.server().isBlank()) return false;
        if (!preHopGuard(player)) return false;
        if (!net().isServerOnline(pad.server())) {
            send(player, "visit_fail_server_offline", "&cThat server is currently offline.");
            return false;
        }
        long now = System.currentTimeMillis();
        long ttl = Math.max(15L, plugin.getConfig().getLong("network.arrival_ttl_seconds", 90L)) * 1000L;
        NetworkArrival arrival = new NetworkArrival(
                player.getUniqueId(), pad.server(), ArrivalKind.BEACON_PAD,
                pad.plotId(), pad.beaconId(), pad.world(),
                pad.x(), pad.y() + 1.0, pad.z(), pad.yaw(), pad.pitch(),
                now, now + ttl, encodePadFee(paid));
        commitArrivalAndHop(player, arrival, pad.server(),
                "network_sending_to_server", "&7Sending you to &b{SERVER}&7...");
        return true;
    }

    // ------------------------------------------------------------------
    // Cross-server fee settlement — the charged amount travels inside the
    // BEACON_PAD arrival payload as "padfee:<vault>:<blocks>:<payeeUuid|->"
    // ------------------------------------------------------------------

    static String encodePadFee(BeaconCharges.TripCost cost) {
        if (cost == null || cost.isFree()) return null;
        return "padfee:" + cost.vault() + ":" + cost.claimBlocks() + ":"
                + (cost.payOwner() == null ? "-" : cost.payOwner());
    }

    public static BeaconCharges.TripCost decodePadFee(String payload) {
        if (payload == null || !payload.startsWith("padfee:")) return null;
        try {
            String[] parts = payload.substring("padfee:".length()).split(":");
            double vault = Double.parseDouble(parts[0]);
            long blocks = Long.parseLong(parts[1]);
            UUID payee = parts.length > 2 && !"-".equals(parts[2]) ? UUID.fromString(parts[2]) : null;
            if (vault <= 0.0D && blocks <= 0L) return null;
            return new BeaconCharges.TripCost(vault, blocks, payee);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Refund a paid pad fee to an offline player (expired/abandoned arrivals). */
    public void refundPadFeeOffline(UUID playerId, BeaconCharges.TripCost fee) {
        if (playerId == null || fee == null || fee.isFree()) return;
        if (fee.vault() > 0.0D) {
            Payouts.payOrQueue(plugin, playerId, fee.vault(), "Expired network pad fee refund");
        }
        if (fee.claimBlocks() > 0L && plugin.getClaimBlockManager() != null) {
            plugin.getClaimBlockManager().refund(playerId, fee.claimBlocks());
        }
    }

    // ------------------------------------------------------------------
    // Land side — consume pending arrival on join
    // ------------------------------------------------------------------

    /**
     * Called from the join listener (already on an entity-safe task). Reads and
     * deletes the player's pending arrival and routes them to the destination.
     */
    public void handleJoin(Player player) {
        if (!ready() || player == null) return;
        UUID id = player.getUniqueId();
        plugin.scheduler().runAsync(() -> {
            NetworkArrival arrival = net().store().consumeArrival(id, net().serverName());
            if (arrival == null) return;
            if (arrival.isExpiredAt(net().networkNow())) {
                // A paid pad hop that outlived its TTL still owes the traveler
                // the departure fee — the destination never delivered it.
                BeaconCharges.TripCost expiredFee = decodePadFee(arrival.payload());
                if (expiredFee != null) refundPadFeeOffline(id, expiredFee);
                return;
            }
            // A foreign-target arrival is left in the table for the correct
            // backend — nothing to do here.
            if (net().serverName() != null
                    && !net().serverName().equalsIgnoreCase(arrival.targetServer())) {
                return;
            }
            plugin.scheduler().runEntity(player, () -> land(player, arrival), null);
        });
    }

    private void land(Player player, NetworkArrival arrival) {
        if (player == null || !player.isOnline() || arrival == null) return;

        if (arrival.kind() == ArrivalKind.BEACON_PAD) {
            landOnPad(player, arrival);
            return;
        }

        if (arrival.kind() == ArrivalKind.ARENA_JOIN) {
            landInArena(player, arrival);
            return;
        }

        if (arrival.kind() == ArrivalKind.ARENA_STAGING) {
            landInArenaStaging(player, arrival);
            return;
        }

        if (arrival.kind() == ArrivalKind.WORLD_SPAWN) {
            landAtWorldSpawn(player, arrival);
            return;
        }

        Plot plot = arrival.plotId() != null ? plugin.store().getPlotById(arrival.plotId()) : null;
        if (plot == null) {
            send(player, "network_arrival_gone", "&cThat destination no longer exists.");
            return;
        }

        // Same rules as local travel: lockdown + entry checks, then the plot's
        // chosen arrival mode (beacon pad vs classic spawn).
        if (plot.isLockdownActive() && !plugin.isAdmin(player) && !plot.canManage(player, plugin)) {
            send(player, "beacon_lockdown", "&cThat plot is in lockdown.");
            return;
        }
        if (plugin.protection() != null && !plugin.protection().canEnterPlot(player, plot)) {
            send(player, "beacon_cannot_enter", "&cYou cannot enter that plot.");
            return;
        }

        BeaconService beacons = plugin.beacons();
        if (beacons != null && beacons.isEnabled()
                && beacons.requiresBeaconArrival(player, plot)) {
            if (beacons.handlePublicListingTravel(player, plot, TeleportBeacon.Purpose.SPAWN)) {
                return;
            }
        }

        Location target = plot.getSpawnLocation() != null ? plot.getSpawnLocation() : safeCenter(plot);
        if (target == null || target.getWorld() == null) {
            send(player, "visit_fail_no_spawn", "&cThis destination has no valid spawn set.");
            return;
        }
        // Player guards OFF — cooldown/confirmation/combat checks ran on the
        // source backend when the player chose to travel. Re-checking them here
        // would eat the consumed arrival and strand the player at vanilla spawn.
        SafeTravelResult result = plugin.safeTravel().travel(player, target,
                com.aegisguard.travel.SafeTravelService.Kind.VISIT, false);
        if (result.isSuccess()) {
            send(player, "visit_teleport_success", "&aTeleported.");
            if (plugin.effects() != null) plugin.effects().playTeleport(player);
        }
    }

    /**
     * WORLD_SPAWN arrival: land at this backend's designated hub point —
     * {@code network.hub.world/x/y/z} when configured, else the arrival's
     * world (or the server's main world) spawn. No plot needed.
     */
    private void landAtWorldSpawn(Player player, NetworkArrival arrival) {
        Location target = null;

        String hubWorld = plugin.getConfig().getString("network.hub.world", "");
        String hubServer = plugin.getConfig().getString("network.hub.server", "");
        boolean isHub = hubServer != null && net().serverName() != null
                && hubServer.equalsIgnoreCase(net().serverName());
        // y==0 means the coords were never configured — a hub point at bedrock
        // level is a config mistake, so treat unset/0,0,0 as "use world spawn".
        if (isHub && hubWorld != null && !hubWorld.isBlank()
                && plugin.getConfig().getDouble("network.hub.y", 0.0) != 0.0) {
            org.bukkit.World w = org.bukkit.Bukkit.getWorld(hubWorld);
            if (w != null) {
                target = new Location(w,
                        plugin.getConfig().getDouble("network.hub.x"),
                        plugin.getConfig().getDouble("network.hub.y"),
                        plugin.getConfig().getDouble("network.hub.z"));
            }
        }

        if (target == null) {
            org.bukkit.World w = arrival.world() != null && !arrival.world().isBlank()
                    ? org.bukkit.Bukkit.getWorld(arrival.world())
                    : null;
            if (w == null && !org.bukkit.Bukkit.getWorlds().isEmpty()) {
                w = org.bukkit.Bukkit.getWorlds().get(0);
            }
            if (w != null) target = w.getSpawnLocation();
        }

        if (target == null) return; // no worlds loaded — vanilla spawn stands
        SafeTravelResult result = plugin.safeTravel().travel(player, target,
                com.aegisguard.travel.SafeTravelService.Kind.SPAWN, false);
        if (result.isSuccess() && plugin.effects() != null) {
            plugin.effects().playTeleport(player);
        }
    }

    /**
     * ARENA_JOIN arrival: hand the player to this backend's arena service.
     * Payload format: {@code arenaId|originServer} — the origin lets the host
     * route the player home when their run ends. When the arena is missing or
     * refuses the join, the player is sent back rather than stranded.
     */
    private void landInArena(Player player, NetworkArrival arrival) {
        String payload = arrival.payload();
        String arenaId = payload;
        String origin = null;
        int sep = payload != null ? payload.lastIndexOf('|') : -1;
        if (sep >= 0) {
            arenaId = payload.substring(0, sep);
            origin = payload.substring(sep + 1);
        }
        if (arenaId == null || arenaId.isBlank()) {
            send(player, "arena_unavailable", "&cArenas are unavailable.");
            return;
        }
        var arenaService = plugin.arena();
        if (arenaService == null || !arenaService.isEnabled()) {
            send(player, "arena_unavailable", "&cArenas are unavailable.");
            // Don't strand them on a server with no arenas — send them home.
            sendHomeFromArena(player, origin);
            return;
        }
        arenaService.joinRemote(player, arenaId, origin);
    }

    /**
     * ARENA_STAGING arrival: deliver the player to this backend's arena
     * staging zone. When staging isn't configured here, send them back to
     * their origin rather than leaving them at world spawn.
     */
    private void landInArenaStaging(Player player, NetworkArrival arrival) {
        String payload = arrival.payload();
        String origin = null;
        int sep = payload != null ? payload.lastIndexOf('|') : -1;
        if (sep >= 0) origin = payload.substring(sep + 1);
        var staging = plugin.arenaStaging();
        if (staging != null && staging.sendToStaging(player)) return;
        send(player, "arena_staging_unset", "&cThe arena staging zone is not set on this server.");
        sendHomeFromArena(player, origin);
    }

    private void landOnPad(Player player, NetworkArrival arrival) {
        BeaconService beacons = plugin.beacons();
        // The departure backend already charged the origin pad's fee — it rides
        // in the arrival payload and must never be charged a second time here.
        BeaconCharges.TripCost paid = decodePadFee(arrival.payload());
        TeleportBeacon pad = beacons != null && arrival.beaconId() != null
                ? beacons.store().get(arrival.beaconId()) : null;
        if (pad == null || !pad.isEnabled()) {
            // Pad gone between link and landing — the pad trip can't settle, so
            // the prepaid fee goes back to the traveler (refundPadFeeOffline
            // also covers plugin.beacons() being null here — no NPE).
            if (paid != null) refundPadFeeOffline(player.getUniqueId(), paid);
            // Fall back to the pad coords recorded in the arrival so the
            // player still lands near it rather than being stranded.
            if (arrival.world() != null) {
                org.bukkit.World w = org.bukkit.Bukkit.getWorld(arrival.world());
                if (w != null) {
                    plugin.safeTravel().travel(player,
                            new Location(w, arrival.x(), arrival.y(), arrival.z(),
                                    arrival.yaw(), arrival.pitch()),
                            com.aegisguard.travel.SafeTravelService.Kind.VISIT, false);
                    return;
                }
            }
            send(player, "beacon_pad_gone", "&cThe destination pad is missing or broken.");
            return;
        }
        Plot plot = arrival.plotId() != null ? plugin.store().getPlotById(arrival.plotId()) : null;
        if (plot != null && plugin.protection() != null && !plugin.protection().canEnterPlot(player, plot)) {
            if (paid != null && beacons != null) beacons.charges().refund(player, paid);
            send(player, "beacon_cannot_enter", "&cYou cannot enter that plot.");
            return;
        }
        beacons.executeTrip(player, null, pad, true, paid);
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private Location safeCenter(Plot plot) {
        try {
            return plot.getCenter(plugin);
        } catch (Throwable t) {
            return null;
        }
    }

    private String serverLabel(String targetServer) {
        var srv = net().findServer(targetServer);
        return srv != null ? srv.label() : targetServer;
    }

    private void send(Player player, String key, String fallback) {
        send(player, key, fallback, null);
    }

    private void send(Player player, String key, String fallback, java.util.Map<String, String> vars) {
        try {
            String msg = plugin.gui() != null
                    ? plugin.gui().tr(player, key, fallback, vars)
                    : fallback;
            player.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', msg));
        } catch (Throwable t) {
            player.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', fallback));
        }
    }
}
