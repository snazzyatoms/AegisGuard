package com.aegisguard.network;

import com.aegisguard.util.Log;
import com.aegisguard.AegisGuard;
import com.aegisguard.claimblocks.ClaimBlockData;
import com.aegisguard.notify.PlayerNotificationSettings;
import com.aegisguard.util.Safe;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Shared per-player data across the network: claim-block balances and
 * preference settings travel with the player via {@code aegis_player_data}.
 *
 * <p>A player can only be online on one backend at a time, so the hosting
 * server owns that player's row — writes replace the whole blob and readers
 * pull on join. Keys use a {@code key=value;} blob with backslash escaping.</p>
 */
public final class NetworkPlayerDataService {

    private final AegisGuard plugin;
    private final Log log;
    /** In-memory blob cache for the players currently hosted on this backend. */
    private final Map<UUID, Map<String, String>> cache = new ConcurrentHashMap<>();
    private final Map<UUID, Long> pendingPush = new ConcurrentHashMap<>();
    private final Map<UUID, String> lastPushedBlob = new ConcurrentHashMap<>();
    /**
     * Players whose shared row was pulled this session — i.e. the players this
     * backend OWNS. Writes are only allowed for these ids: pushing stale local
     * data for a player hosted on another server would clobber live rows when
     * bulk save loops (e.g. ClaimBlockManager.save()) push every cached id.
     */
    private final Set<UUID> pullReady = ConcurrentHashMap.newKeySet();
    /** Row version observed at pull — writes are version-conditional on it. */
    private final Map<UUID, Long> rowVersion = new ConcurrentHashMap<>();
    private Object flushTask;

    public NetworkPlayerDataService(AegisGuard plugin) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "NetworkData");
    }

    private NetworkService net() {
        return plugin.network();
    }

    public boolean ready() {
        NetworkService n = net();
        return n != null && n.isNetworked()
                && plugin.getConfig().getBoolean("network.shared_player_data.enabled", true);
    }

    /** Periodic flush of queued pushes (2s). */
    public void start() {
        if (!ready()) return;
        flushTask = plugin.scheduler().runAsyncRepeating(this::flushPending, 2L, 2L);
    }

    public void stop() {
        if (flushTask != null) {
            Safe.run(() -> plugin.scheduler().cancel(flushTask), "NetworkPlayerDataService.stop");
            flushTask = null;
        }
        shutdownFlush();
        flushPending();
        cache.clear();
        pendingPush.clear();
        lastPushedBlob.clear();
        pullReady.clear();
    }

    /**
     * Final synchronous write of every locally-tracked player while the SQL pool
     * is still open — onDisable saves claim blocks after this service's flush
     * loop stops, so late pushes would otherwise be dropped.
     */
    private void shutdownFlush() {
        if (!ready()) return;
        try {
            // Only rows this backend owns — players whose shared row was pulled
            // this session. Bulk-flushing every cached id would clobber live
            // rows owned by other backends.
            for (UUID id : pullReady) {
                Map<String, String> fields = cache.computeIfAbsent(id, k -> new ConcurrentHashMap<>());
                collect(id, fields);
                if (!fields.isEmpty()) {
                    String blob = encode(fields);
                    if (saveConditional(id, blob)) lastPushedBlob.put(id, blob);
                }
            }
        } catch (Exception t) {
            log.fine("log_netdata_flush_failed", "shutdown flush failed: {ERROR}", t);
        }
    }

    // ------------------------------------------------------------------
    // Pull on join
    // ------------------------------------------------------------------

    /** Load the shared row for a joining player and apply it locally. */
    public void pullOnJoin(Player player) {
        pullOnJoin(player, 1);
    }

    private void pullOnJoin(Player player, int attempt) {
        if (!ready() || player == null) return;
        UUID id = player.getUniqueId();
        plugin.scheduler().runAsync(() -> {
            String blob;
            try {
                NetworkStore.PlayerDataRow row = net().store().loadPlayerDataRow(id);
                if (row != null) {
                    // Server-switch window: the destination sees the join before
                    // the source's quit-flush lands. If another online backend
                    // still owns this row and it was JUST written, wait a beat
                    // and re-read once — bounded, so a dead row can't stall us.
                    String owner = readField(row.data(), "last_server");
                    boolean foreign = owner != null && net().serverName() != null
                            && !owner.equalsIgnoreCase(net().serverName());
                    boolean fresh = net().networkNow() - row.updatedAt() < 2_000L;
                    if (foreign && fresh && net().isServerOnline(owner)) {
                        try { Thread.sleep(800L); } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                        }
                        NetworkStore.PlayerDataRow again = net().store().loadPlayerDataRow(id);
                        if (again != null) row = again;
                    }
                    rowVersion.put(id, row.version());
                    blob = row.data();
                } else {
                    rowVersion.put(id, 0L);
                    blob = null;
                }
            } catch (java.sql.SQLException e) {
                // Fail CLOSED: no pullReady mark, no last_server write, no hub
                // redirect — a transient read error must not cause a REPLACE
                // of the player's live row with near-empty defaults. Retry with
                // backoff while the player stays read-only for shared data.
                if (player.isOnline() && attempt < 6) {
                    log.warn("log_netdata_pull_retry", "shared-data pull failed for {PLAYER} (attempt {ATTEMPT}) — retrying: {ERROR}", e, "PLAYER", String.valueOf(id), "ATTEMPT", String.valueOf(attempt));
                    plugin.scheduler().runGlobalLater(
                            () -> { if (player.isOnline()) pullOnJoin(player, attempt + 1); },
                            20L * 5L * attempt);
                } else {
                    log.warn("log_netdata_pull_gave_up", "shared-data pull failed for {PLAYER} — giving up; this backend stays read-only for that player's shared data.", "PLAYER", String.valueOf(id));
                }
                return;
            }
            try {
                boolean newToNetwork = blob == null || blob.isEmpty();
                if (!newToNetwork) {
                    Map<String, String> fields = decode(blob);
                    cache.put(id, new ConcurrentHashMap<>(fields));
                    applyLocal(player, fields);
                }
                // Mark only after the pull resolves — writes before ownership is
                // proven could overwrite a live row with unloaded defaults.
                pullReady.add(id);
                // Record which backend hosts this player — powers admin
                // "find" lookups through the shared row.
                set(id, "last_server", net().serverName());
                // First-network-join hub redirect: no shared row means the
                // player has never been on any AegisGuard backend. Off by
                // default; a short delay lets the proxy finish the join
                // handshake before the Connect message goes out. Loops are
                // impossible — sendToHub is a no-op on the hub server itself.
                if (newToNetwork
                        && plugin.getConfig().getBoolean("network.hub.redirect_new_players", false)) {
                    plugin.scheduler().runEntityLater(player, () -> {
                        if (player.isOnline() && plugin.networkTravel() != null) {
                            plugin.networkTravel().sendToHub(player);
                        }
                    }, null, 40L);
                }
            } catch (Exception t) {
                log.fine("log_netdata_pull_failed", "pull failed for {PLAYER}: {ERROR}", t, "PLAYER", String.valueOf(id));
            }
        });
    }

    /** Apply pulled fields — hop to the player's entity thread so ledger writes can't race playtime earning. */
    private void applyLocal(Player player, Map<String, String> fields) {
        if (player == null || !player.isOnline()) return;
        plugin.runMain(player, () -> applyLocalInline(player, fields));
    }

    private void applyLocalInline(Player player, Map<String, String> fields) {
        try {
            if (plugin.getClaimBlockManager() != null && fields.containsKey("claim.earned")) {
                ClaimBlockData data = plugin.getClaimBlockManager().getOrCreate(player.getUniqueId());
                data.setEarnedBlocks(parseLong(fields.get("claim.earned")));
                data.setBoughtBlocks(parseLong(fields.get("claim.bought")));
                data.setBonusBlocks(parseLong(fields.get("claim.bonus")));
                data.setGiftedBlocks(parseLong(fields.get("claim.gifted")));
                data.setSpentBlocks(parseLong(fields.get("claim.spent")));
                data.setClaimedStarter(Boolean.parseBoolean(fields.getOrDefault("claim.starter", "false")));
                data.setPlaytimeEarningEnabled(Boolean.parseBoolean(fields.getOrDefault("claim.playtime", "true")));
                data.setLandSpendReconciled(Boolean.parseBoolean(fields.getOrDefault("claim.reconciled", "true")));
                String lots = fields.get("claim.lots");
                if (lots != null && !lots.isEmpty()) {
                    data.deserializeLots(java.util.Arrays.asList(lots.split(",")));
                }
            }
        } catch (Exception t) {
            log.fine("log_netdata_claim_apply_failed", "claim apply failed: {ERROR}", t);
        }

        Safe.run(() -> {
            String rewarded = fields.get("claim.level_rewarded");
            if (rewarded != null && !rewarded.isBlank() && plugin.levelBonusLedger() != null) {
                plugin.levelBonusLedger().absorb(player.getUniqueId(), (int) parseLong(rewarded));
            }
        }, "NetworkPlayerDataService.applyLevelBonus");

        Safe.run(() -> {
            String style = fields.get("pref.style");
            if (style != null && !style.isBlank() && plugin.codex() != null) {
                String applied = style;
                plugin.runMain(player, () -> plugin.codex().setPlayerStyle(player, applied));
            }
        }, "NetworkPlayerDataService.applyStyle");

        try {
            if (plugin.notifications() != null) {
                PlayerNotificationSettings settings = plugin.notifications().getSettings(player.getUniqueId());
                boolean touched = false;
                String mode = fields.get("notify.mode");
                if (mode != null && !mode.isBlank()) {
                    settings.setMode(com.aegisguard.notify.NotificationMode.fromString(mode));
                    touched = true;
                }
                if (fields.containsKey("notify.greetings")) {
                    settings.setGreetingsEnabled(Boolean.parseBoolean(fields.get("notify.greetings")));
                    touched = true;
                }
                if (fields.containsKey("notify.admin_updates")) {
                    settings.setAdminUpdatesEnabled(Boolean.parseBoolean(fields.get("notify.admin_updates")));
                    touched = true;
                }
                String arrival = fields.get("notify.arrival");
                if (arrival != null && !arrival.isBlank()) {
                    settings.setPreferredArrival(
                            PlayerNotificationSettings.ArrivalPreference.parse(arrival));
                    touched = true;
                }
                if (touched) plugin.notifications().updateSettings(settings);
            }
        } catch (Exception t) {
            log.fine("log_netdata_notify_apply_failed", "notify apply failed: {ERROR}", t);
        }
    }

    public void evictOnQuit(UUID playerId) {
        if (playerId == null) return;
        pendingPush.remove(playerId);
        cache.remove(playerId);
        lastPushedBlob.remove(playerId);
        rowVersion.remove(playerId);
        // No longer hosted here — later bulk saves must not rewrite this row.
        pullReady.remove(playerId);
    }

    // ------------------------------------------------------------------
    // Push on change
    // ------------------------------------------------------------------

    /** Queue the player's claim-block + preference state for a network write. */
    public void push(UUID playerId) {
        if (!ready() || playerId == null || !pullReady.contains(playerId)) return;
        Map<String, String> fields = cache.computeIfAbsent(playerId, k -> new ConcurrentHashMap<>());
        collect(playerId, fields);
        // Skip the queue when nothing changed since the last write — the bulk
        // save path calls this for every cached player.
        String blob = encode(fields);
        if (blob.equals(lastPushedBlob.get(playerId))) return;
        pendingPush.put(playerId, System.currentTimeMillis());
    }

    private void collect(UUID playerId, Map<String, String> fields) {
        Safe.run(() -> {
            NetworkService n = net();
            if (n != null) fields.putIfAbsent("last_server", n.serverName());
        }, "NetworkPlayerDataService.collectServerName");
        Safe.run(() -> {
            if (plugin.getClaimBlockManager() != null) {
                // getCached, not getOrCreate — fabricating an empty ledger here
                // would write zeros over a live shared row.
                ClaimBlockData data = plugin.getClaimBlockManager().getCached(playerId);
                if (data != null) {
                    fields.put("claim.earned", String.valueOf(data.getEarnedBlocks()));
                    fields.put("claim.bought", String.valueOf(data.getBoughtBlocks()));
                    fields.put("claim.bonus", String.valueOf(data.getBonusBlocks()));
                    fields.put("claim.gifted", String.valueOf(data.getGiftedBlocks()));
                    fields.put("claim.spent", String.valueOf(data.getSpentBlocks()));
                    fields.put("claim.starter", String.valueOf(data.hasClaimedStarter()));
                    fields.put("claim.playtime", String.valueOf(data.isPlaytimeEarningEnabled()));
                    fields.put("claim.reconciled", String.valueOf(data.isLandSpendReconciled()));
                    List<String> lots = data.serializeLots();
                    fields.put("claim.lots", lots == null ? "" : String.join(",", lots));
                }
            }
        }, "NetworkPlayerDataService.collectClaim");

        Safe.run(() -> {
            if (plugin.levelBonusLedger() != null) {
                // Once-per-player level bonus must hold across backends — take
                // the max of the local mark and the row's, never regress it.
                int local = plugin.levelBonusLedger().peekMaxRewarded(playerId);
                int remote = (int) parseLong(fields.get("claim.level_rewarded"));
                int best = Math.max(local, remote);
                if (best > 0) fields.put("claim.level_rewarded", String.valueOf(best));
            }
        }, "NetworkPlayerDataService.collectLevelBonus");

        Safe.run(() -> {
            if (plugin.notifications() != null) {
                PlayerNotificationSettings s = plugin.notifications().getSettings(playerId);
                fields.put("notify.mode", String.valueOf(s.getMode()));
                fields.put("notify.greetings", String.valueOf(s.isGreetingsEnabled()));
                fields.put("notify.admin_updates", String.valueOf(s.isAdminUpdatesEnabled()));
                fields.put("notify.arrival", String.valueOf(s.getPreferredArrival()));
            }
        }, "NetworkPlayerDataService.collectNotify");

        Safe.run(() -> {
            if (plugin.codex() != null) {
                Player online = plugin.getServer().getPlayer(playerId);
                if (online != null) {
                    String style = plugin.codex().getPlayerStyle(online);
                    if (style != null && !style.isBlank()) fields.put("pref.style", style);
                }
            }
        }, "NetworkPlayerDataService.collectStyle");
    }

    /** Immediately update one preference key + queue the write. */
    public void set(UUID playerId, String key, String value) {
        if (!ready() || playerId == null || key == null || !pullReady.contains(playerId)) return;
        cache.computeIfAbsent(playerId, k -> new ConcurrentHashMap<>())
                .put(key, value == null ? "" : value);
        pendingPush.put(playerId, System.currentTimeMillis());
    }

    private void flushPending() {
        if (!ready() || pendingPush.isEmpty()) return;
        Map<UUID, Long> batch = new HashMap<>(pendingPush);
        pendingPush.keySet().removeAll(batch.keySet());
        for (UUID id : batch.keySet()) {
            if (!pullReady.contains(id)) continue;
            Map<String, String> fields = cache.get(id);
            if (fields == null) continue;
            String blob = encode(fields);
            try {
                if (saveConditional(id, blob)) lastPushedBlob.put(id, blob);
            } catch (Exception t) {
                log.fine("log_netdata_push_failed", "push failed for {PLAYER}: {ERROR}", t, "PLAYER", String.valueOf(id));
            }
        }
    }

    /**
     * Version-conditional write. On {@code CONFLICT} a newer row landed after
     * our pull (e.g. the source backend's quit flush): take that row as truth
     * — never overwrite it — then re-queue so our pending fields merge on top.
     */
    private boolean saveConditional(UUID id, String blob) {
        long expected = rowVersion.getOrDefault(id, 0L);
        NetworkStore.SaveResult result;
        try {
            result = net().store().savePlayerData(id, blob, expected);
        } catch (Exception t) {
            result = NetworkStore.SaveResult.FAILED;
        }
        switch (result) {
            case WROTE -> {
                rowVersion.put(id, expected + 1);
                return true;
            }
            case CONFLICT -> {
                try {
                    NetworkStore.PlayerDataRow row = net().store().loadPlayerDataRow(id);
                    if (row != null) {
                        rowVersion.put(id, row.version());
                        Map<String, String> remote = decode(row.data());
                        cache.put(id, new ConcurrentHashMap<>(remote));
                        Player online = plugin.getServer().getPlayer(id);
                        if (online != null) applyLocal(online, remote);
                    }
                } catch (java.sql.SQLException ignored) { }
                // Re-stamp our hosting field and retry the merge on the next flush.
                Map<String, String> merged = cache.computeIfAbsent(id, k -> new ConcurrentHashMap<>());
                merged.put("last_server", net().serverName());
                pendingPush.put(id, System.currentTimeMillis());
                return false;
            }
            default -> {
                pendingPush.put(id, System.currentTimeMillis()); // transient — retry next flush
                return false;
            }
        }
    }

    /** Flush a single player immediately (e.g. before a proxy hop). */
    public void pushNow(UUID playerId) {
        if (!ready() || playerId == null || !pullReady.contains(playerId)) return;
        Map<String, String> fields = cache.computeIfAbsent(playerId, k -> new ConcurrentHashMap<>());
        collect(playerId, fields);
        String blob = encode(fields);
        plugin.scheduler().runAsync(() -> {
            Safe.run(() -> {
                if (saveConditional(playerId, blob)) lastPushedBlob.put(playerId, blob);
            }, "NetworkPlayerDataService.pushNow");
        });
    }

    // ------------------------------------------------------------------
    // Blob codec (key=value; with backslash escaping)
    // ------------------------------------------------------------------

    private String encode(Map<String, String> fields) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, String> e : fields.entrySet()) {
            if (out.length() > 0) out.append(';');
            out.append(e.getKey()).append('=').append(escape(e.getValue()));
        }
        return out.toString();
    }

    /** Read one field from a shared-data blob (admin "find" lookups etc.). */
    public String readField(String blob, String key) {
        if (blob == null || key == null) return null;
        return decode(blob).get(key);
    }

    private Map<String, String> decode(String blob) {
        Map<String, String> out = new HashMap<>();
        if (blob == null) return out;
        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean esc = false;
        for (char c : blob.toCharArray()) {
            if (esc) { cur.append(c); esc = false; continue; }
            if (c == '\\') { esc = true; continue; }
            if (c == ';') { parts.add(cur.toString()); cur.setLength(0); continue; }
            cur.append(c);
        }
        parts.add(cur.toString());
        for (String part : parts) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            out.put(part.substring(0, eq), part.substring(eq + 1));
        }
        return out;
    }

    private String escape(String value) {
        if (value == null) return "";
        return value.replace("\\", "\\\\").replace(";", "\\;");
    }

    private long parseLong(String raw) {
        try { return Long.parseLong(raw); } catch (Exception t) { return 0L; }
    }
}
