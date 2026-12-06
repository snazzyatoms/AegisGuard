package com.aegisguard.network;

import com.aegisguard.util.Log;
import com.aegisguard.AegisGuard;
import com.aegisguard.alliance.Alliance;
import com.aegisguard.groups.PlotGroup;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Alliance / group roster sync. When networked, the shared SQL tables are
 * authoritative for membership so a member on any backend can speak on the
 * channel; local YAML files stay as the offline cache.
 *
 * <p>Writes are revisioned compare-and-set: each entity's row carries a
 * {@code rev} counter and a push only lands when the writer's last-pulled rev
 * is current. A stale backend that saves every in-memory roster can no longer
 * revert another server's kicks, joins, or deletes — the conditional update
 * rejects it, and the conflict path re-pulls so local memory refreshes to the
 * authoritative row.</p>
 *
 * <p>Deletions leave tombstones so the boot-time "re-push local-only" import
 * can't resurrect an alliance or group deleted on another backend. Successful
 * writes and deletes publish {@code alliance}/{@code group} events on the
 * network event bus so peers refresh the one entity that changed instead of
 * waiting for a restart.</p>
 */
public final class NetworkSocialSync {

    /** Tombstones outlive every plausible backend restart window. */
    private static final long TOMBSTONE_TTL_MS = 30L * 86_400_000L;

    private final AegisGuard plugin;
    private final Log log;
    /** Last rev this backend observed per entity id — the compare-and-set basis. */
    private final Map<UUID, Long> allianceRevs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> groupRevs = new ConcurrentHashMap<>();
    /** Hash of the last successfully pushed snapshot — skips unchanged save() pushes. */
    private final Map<UUID, Integer> alliancePushHash = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> groupPushHash = new ConcurrentHashMap<>();
    /** Ids deleted on any backend — local rows and re-pushes must not resurrect them. */
    private final Set<UUID> allianceTombstones = ConcurrentHashMap.newKeySet();
    private final Set<UUID> groupTombstones = ConcurrentHashMap.newKeySet();

    public NetworkSocialSync(AegisGuard plugin) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "NetworkSocial");
    }

    private NetworkService net() {
        return plugin.network();
    }

    private boolean ready() {
        NetworkService n = net();
        return n != null && n.isNetworked();
    }

    private static int snapshotHash(String name, UUID leader, String title, long createdAt, Set<UUID> members) {
        int h = name != null ? name.hashCode() : 0;
        h = 31 * h + (leader != null ? leader.hashCode() : 0);
        h = 31 * h + (title != null ? title.hashCode() : 0);
        h = 31 * h + Long.hashCode(createdAt);
        h = 31 * h + (members != null ? members.hashCode() : 0);
        return h;
    }

    // ------------------------------------------------------------------
    // Write-through (call after local mutations; async)
    // ------------------------------------------------------------------

    public void pushAlliance(Alliance alliance) {
        if (!ready() || alliance == null) return;
        var store = net().store();
        var id = alliance.getId();
        var name = alliance.getName();
        var leader = alliance.getLeaderId();
        var title = alliance.rawChatTitle();
        var created = alliance.getCreatedAt();
        var members = Set.copyOf(alliance.getMemberIds());
        int hash = snapshotHash(name, leader, title, created, members);
        plugin.scheduler().runAsync(() -> {
            if (allianceTombstones.contains(id)) return;
            // save() pushes every entity — skip ones identical to our last write.
            if (alliancePushHash.getOrDefault(id, -1) == hash) return;
            long expectedRev = allianceRevs.getOrDefault(id, 0L);
            NetworkStore.SaveResult result =
                    store.syncAlliance(id, name, leader, title, created, members, expectedRev);
            if (result == NetworkStore.SaveResult.WROTE) {
                allianceRevs.put(id, expectedRev + 1);
                alliancePushHash.put(id, hash);
                publish("alliance", id + "|" + (expectedRev + 1));
            } else if (result == NetworkStore.SaveResult.CONFLICT) {
                // Our copy was stale — refresh to the authoritative row.
                repullAlliance(id);
            }
        });
    }

    public void deleteAlliance(UUID allianceId) {
        if (!ready() || allianceId == null) return;
        var store = net().store();
        allianceTombstones.add(allianceId);
        allianceRevs.remove(allianceId);
        alliancePushHash.remove(allianceId);
        plugin.scheduler().runAsync(() -> {
            store.deleteAlliance(allianceId);
            publish("alliance", allianceId + "|deleted");
        });
    }

    public void pushGroup(PlotGroup group) {
        if (!ready() || group == null) return;
        var store = net().store();
        var id = group.getId();
        var name = group.getName();
        var leader = group.getLeader();
        var title = group.getChatTitle();
        var created = group.getCreatedAt();
        var members = Set.copyOf(group.getMembers().keySet());
        int hash = snapshotHash(name, leader, title, created, members);
        plugin.scheduler().runAsync(() -> {
            if (groupTombstones.contains(id)) return;
            if (groupPushHash.getOrDefault(id, -1) == hash) return;
            long expectedRev = groupRevs.getOrDefault(id, 0L);
            NetworkStore.SaveResult result =
                    store.syncGroup(id, name, leader, title, created, members, expectedRev);
            if (result == NetworkStore.SaveResult.WROTE) {
                groupRevs.put(id, expectedRev + 1);
                groupPushHash.put(id, hash);
                publish("group", id + "|" + (expectedRev + 1));
            } else if (result == NetworkStore.SaveResult.CONFLICT) {
                repullGroup(id);
            }
        });
    }

    public void deleteGroup(UUID groupId) {
        if (!ready() || groupId == null) return;
        var store = net().store();
        groupTombstones.add(groupId);
        groupRevs.remove(groupId);
        groupPushHash.remove(groupId);
        plugin.scheduler().runAsync(() -> {
            store.deleteGroup(groupId);
            publish("group", groupId + "|deleted");
        });
    }

    private void publish(String kind, String payload) {
        NetworkService n = net();
        if (n == null || n.store() == null) return;
        // Protocol stamp — mixed-version backends skip shapes they can't parse.
        n.store().publishEvent(n.serverName(), kind,
                "v=" + com.aegisguard.network.NetworkStore.PROTOCOL_VERSION + "|" + payload);
    }

    // ------------------------------------------------------------------
    // Pull on boot (after local YAML load)
    // ------------------------------------------------------------------

    /** Merge network alliances into memory; re-push local-only ones. */
    public void pullAlliances(com.aegisguard.alliance.AllianceManager manager) {
        if (!ready() || manager == null) return;
        plugin.scheduler().runAsync(() -> {
            try {
                var store = net().store();
                store.pruneTombstones(TOMBSTONE_TTL_MS);
                Set<UUID> tombs = store.loadTombstones("alliance");
                if (tombs != null) {
                    allianceTombstones.clear();
                    allianceTombstones.addAll(tombs);
                }
                var rows = store.loadAlliances();
                if (rows == null) return; // load failed — never treat an error as "empty table" and re-push
                Set<UUID> remoteIds = new java.util.HashSet<>();
                for (Object[] row : rows) {
                    UUID id = (UUID) row[0];
                    remoteIds.add(id);
                    if (allianceTombstones.contains(id)) {
                        manager.dropNetworkAlliance(id);
                        continue;
                    }
                    String name = (String) row[1];
                    UUID leader = (UUID) row[2];
                    String title = (String) row[3];
                    long created = (Long) row[4];
                    long rev = row.length > 5 ? (Long) row[5] : 0L;
                    Set<UUID> members = store.loadAllianceMembers(id);
                    manager.mergeNetworkAlliance(id, name, leader, title, created, members);
                    allianceRevs.put(id, rev);
                }
                // Mirrors for ids deleted while we were offline also dissolve.
                for (Alliance alliance : manager.alliances()) {
                    if (alliance != null && allianceTombstones.contains(alliance.getId())) {
                        manager.dropNetworkAlliance(alliance.getId());
                    }
                }
                // Re-push locals that never made it to the network table.
                for (Alliance alliance : manager.alliances()) {
                    if (alliance == null) continue;
                    if (!remoteIds.contains(alliance.getId())
                            && !allianceTombstones.contains(alliance.getId())) {
                        pushAlliance(alliance);
                    }
                }
            } catch (Throwable t) {
                log.fine("log_netsocial_alliance_pull_failed", "alliance pull failed: {ERROR}", t);
            }
        });
    }

    public void pullGroups(com.aegisguard.groups.GroupManager manager) {
        if (!ready() || manager == null) return;
        plugin.scheduler().runAsync(() -> {
            try {
                var store = net().store();
                Set<UUID> tombs = store.loadTombstones("group");
                if (tombs != null) {
                    groupTombstones.clear();
                    groupTombstones.addAll(tombs);
                }
                var rows = store.loadGroups();
                if (rows == null) return; // load failed — never treat an error as "empty table" and re-push
                Set<UUID> remoteIds = new java.util.HashSet<>();
                for (Object[] row : rows) {
                    UUID id = (UUID) row[0];
                    remoteIds.add(id);
                    if (groupTombstones.contains(id)) {
                        manager.dropNetworkGroup(id);
                        continue;
                    }
                    String name = (String) row[1];
                    UUID leader = (UUID) row[2];
                    String title = (String) row[3];
                    long created = (Long) row[4];
                    long rev = row.length > 5 ? (Long) row[5] : 0L;
                    Set<UUID> members = store.loadGroupMembers(id);
                    manager.mergeNetworkGroup(id, name, leader, title, created, members);
                    groupRevs.put(id, rev);
                }
                for (PlotGroup group : manager.groups()) {
                    if (group != null && groupTombstones.contains(group.getId())) {
                        manager.dropNetworkGroup(group.getId());
                    }
                }
                for (PlotGroup group : manager.groups()) {
                    if (group == null) continue;
                    if (!remoteIds.contains(group.getId())
                            && !groupTombstones.contains(group.getId())) {
                        pushGroup(group);
                    }
                }
            } catch (Throwable t) {
                log.fine("log_netsocial_group_pull_failed", "group pull failed: {ERROR}", t);
            }
        });
    }

    // ------------------------------------------------------------------
    // Live propagation — event bus entries carrying "id|rev" or "id|deleted"
    // ------------------------------------------------------------------

    /** Handle an alliance/group event published by a peer backend. */
    public void handleRemoteChange(String kind, String payload) {
        if (!ready() || kind == null || payload == null) return;
        // Strip the protocol stamp (v=N|...) before parsing the entity id.
        if (payload.startsWith("v=")) {
            int sep = payload.indexOf('|');
            if (sep < 0) return;
            payload = payload.substring(sep + 1);
        }
        String[] parts = payload.split("\\|", 2);
        UUID id;
        try {
            id = UUID.fromString(parts[0]);
        } catch (IllegalArgumentException e) {
            return;
        }
        if ("alliance".equals(kind)) {
            if ("deleted".equals(parts.length > 1 ? parts[1] : "")) {
                allianceTombstones.add(id);
                allianceRevs.remove(id);
                alliancePushHash.remove(id);
                com.aegisguard.alliance.AllianceManager m = plugin.alliances();
                if (m != null) m.dropNetworkAlliance(id);
                return;
            }
            repullAlliance(id);
        } else if ("group".equals(kind)) {
            if ("deleted".equals(parts.length > 1 ? parts[1] : "")) {
                groupTombstones.add(id);
                groupRevs.remove(id);
                groupPushHash.remove(id);
                com.aegisguard.groups.GroupManager m = plugin.groups();
                if (m != null) m.dropNetworkGroup(id);
                return;
            }
            repullGroup(id);
        }
    }

    private void repullAlliance(UUID id) {
        var store = net().store();
        com.aegisguard.alliance.AllianceManager m = plugin.alliances();
        if (store == null || m == null) return;
        Object[] row = store.loadAlliance(id);
        if (row == null) return; // absent row or read failure — nothing to merge
        String name = (String) row[1];
        UUID leader = (UUID) row[2];
        String title = (String) row[3];
        long created = (Long) row[4];
        long rev = row.length > 5 ? (Long) row[5] : 0L;
        Set<UUID> members = store.loadAllianceMembers(id);
        m.mergeNetworkAlliance(id, name, leader, title, created, members);
        allianceRevs.put(id, rev);
        alliancePushHash.put(id, snapshotHash(name, leader, title, created, members));
    }

    private void repullGroup(UUID id) {
        var store = net().store();
        com.aegisguard.groups.GroupManager m = plugin.groups();
        if (store == null || m == null) return;
        Object[] row = store.loadGroup(id);
        if (row == null) return;
        String name = (String) row[1];
        UUID leader = (UUID) row[2];
        String title = (String) row[3];
        long created = (Long) row[4];
        long rev = row.length > 5 ? (Long) row[5] : 0L;
        Set<UUID> members = store.loadGroupMembers(id);
        m.mergeNetworkGroup(id, name, leader, title, created, members);
        groupRevs.put(id, rev);
        groupPushHash.put(id, snapshotHash(name, leader, title, created, members));
    }
}
