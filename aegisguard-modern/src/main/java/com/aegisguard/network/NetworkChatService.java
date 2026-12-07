package com.aegisguard.network;

import com.aegisguard.util.Log;
import com.aegisguard.AegisGuard;
import com.aegisguard.network.NetworkModels.NetworkEvent;
import com.aegisguard.util.Safe;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Cross-server chat relay for plot / alliance / group / staff channels.
 *
 * <p>Publish side: after local delivery, the channel's send path appends a
 * {@code chat} row to {@code aegis_network_events} carrying the pre-formatted
 * label, sender, recipient UUID set, and text. Poll side: every second an async
 * task reads events past our cursor, skips our own origin, and delivers to the
 * matching online members on this backend — so relay works with zero players
 * online on either end (DB is the transport). There is deliberately no
 * plugin-message fast path: a DB row can only be written by a backend that
 * shares the database, so remote chat can never be spoofed by a client.</p>
 */
public final class NetworkChatService {

    /** Cap on a remote event payload — oversized rows never reach decode. */
    private static final int MAX_PAYLOAD_CHARS = 8192;
    private int skippedVersions;
    private long lastVersionWarnAt;

    /**
     * True when the payload's {@code v} field is absent (pre-versioning
     * producers) or not newer than {@link NetworkStore#PROTOCOL_VERSION}.
     * Handles both {@code k=v;...} chat payloads and {@code v=N|...} social
     * payloads.
     */
    private boolean versionSupported(String payload) {
        if (payload == null) return true;
        String v = null;
        if (payload.startsWith("v=")) {
            int end = payload.indexOf('|');
            if (end < 0) end = payload.indexOf(';');
            v = end < 0 ? payload.substring(2) : payload.substring(2, end);
        } else {
            v = decode(payload).get("v");
        }
        if (v == null) return true;
        try {
            return Integer.parseInt(v) <= NetworkStore.PROTOCOL_VERSION;
        } catch (NumberFormatException e) {
            return false;
        }
    }
    /** Cap on relayed chat text — a chat line never needs more. */
    private static final int MAX_TEXT_CHARS = 512;
    /** Dedupe ids kept for recent events (oldest evicted past the bound). */
    private static final int MAX_DELIVERED_IDS = 1024;

    private final AegisGuard plugin;
    private final Log log;
    private final AtomicLong cursor = new AtomicLong(-1L);
    private final Set<String> delivered = java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<>());
    private Object pollTask;
    private long lastPrune;

    public NetworkChatService(AegisGuard plugin) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "NetworkChat");
    }

    private NetworkService net() {
        return plugin.network();
    }

    private boolean ready() {
        NetworkService n = net();
        return n != null && n.isNetworked();
    }

    /** Channel relay (plot/alliance/group/staff chat) is separately toggleable. */
    private boolean chatRelayOn() {
        return ready() && plugin.getConfig().getBoolean("network.chat.relay_channels", true);
    }

    public void start() {
        if (!ready()) return;
        plugin.scheduler().runAsync(() -> {
            try {
                NetworkService n = net();
                // Resume where this backend stopped (#80.5). First-ever boot
                // starts at the table tail — replays would re-deliver stale chat.
                long saved = n == null ? -1L : n.store().loadEventCursor(n.serverName());
                cursor.set(saved >= 0 ? saved : maxEventId());
            } catch (Exception t) {
                cursor.set(0L);
            }
        });
        pollTask = plugin.scheduler().runAsyncRepeating(this::poll, 1L, 1L);
    }

    public void stop() {
        if (pollTask != null) {
            Safe.run(() -> plugin.scheduler().cancel(pollTask), "NetworkChatService.stop");
            pollTask = null;
        }
        delivered.clear();
    }

    // ------------------------------------------------------------------
    // Publish
    // ------------------------------------------------------------------

    /**
     * Relay a sent channel message to other servers. {@code members} are the
     * recipient UUIDs as resolved by the origin server (null → permission-based
     * delivery, used by staff chat).
     */
    public void relay(String channel, String label, Player speaker, Set<UUID> members, String message) {
        if (!chatRelayOn() || speaker == null || message == null || message.isEmpty()) return;
        NetworkService n = net();
        if (n == null) return;

        Map<String, String> fields = new HashMap<>();
        fields.put("v", String.valueOf(NetworkStore.PROTOCOL_VERSION));
        fields.put("mid", UUID.randomUUID().toString());
        fields.put("channel", channel);
        fields.put("label", label == null ? "" : label);
        fields.put("sender", speaker.getName());
        fields.put("text", message);
        if (members != null) {
            StringBuilder csv = new StringBuilder();
            for (UUID id : members) {
                if (id == null) continue;
                if (csv.length() > 0) csv.append(',');
                csv.append(id);
            }
            fields.put("members", csv.toString());
        }
        String payload = encode(fields);

        plugin.scheduler().runAsync(() -> n.store().publishEvent(n.serverName(), "chat", payload));
    }

    /**
     * Admin network broadcast — publishes a {@code broadcast} bus event that
     * every backend delivers to ALL online players. Deliberately independent
     * of {@code relay_channels}: it's a staff tool, not a chat channel.
     */
    public boolean broadcast(String senderName, String message) {
        if (!ready() || message == null || message.isBlank()) return false;
        NetworkService n = net();
        if (n == null) return false;
        Map<String, String> fields = new HashMap<>();
        fields.put("v", String.valueOf(NetworkStore.PROTOCOL_VERSION));
        fields.put("mid", UUID.randomUUID().toString());
        fields.put("sender", senderName == null ? "Network" : senderName);
        fields.put("text", message);
        String payload = encode(fields);
        plugin.scheduler().runAsync(() -> n.store().publishEvent(n.serverName(), "broadcast", payload));
        // The poll skips own-origin events — deliver locally ourselves.
        deliverBroadcast(payload);
        return true;
    }

    // ------------------------------------------------------------------
    // Poll + deliver
    // ------------------------------------------------------------------

    // AUTO_INCREMENT ids are allocated at INSERT start, not commit — under
    // interleaved lock mode (MySQL 8 default) a later id can become visible
    // first, and a max-id cursor would permanently skip the late committer.
    // The poll re-reads a trailing window and dedupes by event id.
    private static final int RE_READ_WINDOW = 200;
    private static final int SEEN_CAP = 4096;
    private final java.util.Set<Long> seenEventIds = java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<>());
    private volatile long lastLagWarnAt;

    private void poll() {
        if (!ready()) return;
        NetworkService n = net();
        if (n == null) return;
        long from = cursor.get();
        if (from < 0) return; // cursor init still in flight — don't replay the table
        try {
            List<NetworkEvent> events = n.store().eventsAfter(Math.max(0L, from - RE_READ_WINDOW));
            if (events.isEmpty()) {
                maybePrune();
                return;
            }
            if (events.size() >= 500) {
                long now = System.currentTimeMillis();
                if (now - lastLagWarnAt >= 60_000L) {
                    lastLagWarnAt = now;
                    log.warn("log_netchat_lag", "Poll read the 500-event limit — this backend is lagging the shared bus and could lose events to the prune horizon.");
                }
            }
            long max = from;
            for (NetworkEvent event : events) {
                max = Math.max(max, event.id());
                // Below-cursor ids that committed late arrive via the re-read
                // window and are legitimately new — dedupe is by seen-set only.
                if (!seenEventIds.add(event.id())) continue;
                if (seenEventIds.size() > SEEN_CAP) {
                    java.util.Iterator<Long> it = seenEventIds.iterator();
                    if (it.hasNext()) { it.next(); it.remove(); }
                }
                String origin = event.originServer();
                if (origin != null && origin.equalsIgnoreCase(n.serverName())) continue;
                // Protocol gate (#80.1): a payload stamped with a version newer
                // than we understand is skipped and counted, never misread.
                if (!versionSupported(event.payload())) { skippedVersions++; continue; }
                switch (event.kind()) {
                    case "chat" -> { if (chatRelayOn()) deliver(event.payload()); }
                    case "broadcast" -> deliverBroadcast(event.payload());
                    case "party" -> deliverParty(event.payload());
                    case "alliance", "group" -> {
                        if (plugin.networkSocial() != null) {
                            plugin.networkSocial().handleRemoteChange(event.kind(), event.payload());
                        }
                    }
                    default -> { }
                }
            }
            cursor.set(max);
            n.store().saveEventCursor(n.serverName(), max);
            if (skippedVersions > 0) {
                long now = System.currentTimeMillis();
                if (now - lastVersionWarnAt >= 300_000L) {
                    lastVersionWarnAt = now;
                    log.warn("log_netchat_version_skip", "Skipped {COUNT} bus events with a protocol version newer than v{VERSION} — update this backend.", "COUNT", String.valueOf(skippedVersions), "VERSION", String.valueOf(NetworkStore.PROTOCOL_VERSION));
                    skippedVersions = 0;
                }
            }
            maybePrune();
        } catch (Exception t) {
            log.fine("log_netchat_poll_failed", "poll failed: {ERROR}", t);
        }
    }

    private void deliver(String payload) {
        if (payload == null || payload.isEmpty() || payload.length() > MAX_PAYLOAD_CHARS) return;
        Map<String, String> fields = decode(payload);
        String channel = fields.get("channel");
        String label = sanitize(fields.get("label"), 32);
        String senderName = sanitize(fields.get("sender"), 24);
        String text = sanitize(fields.get("text"), MAX_TEXT_CHARS);
        if (channel == null || text == null || text.isEmpty()) return;

        // The poll can re-read an event after a cursor reset — dedupe on the
        // origin-issued message id.
        String mid = fields.get("mid");
        if (mid != null && !markDelivered(mid)) return;

        String memberCsv = fields.get("members");
        String ch = channel;
        String lbl = label == null || label.isBlank() ? channel : label;
        String sn = senderName == null ? "?" : senderName;

        // Roster membership resolves here; STAFF resolves per-player below.
        final Set<UUID> targets = new HashSet<>();
        if (memberCsv != null && !memberCsv.isEmpty()) {
            for (String part : memberCsv.split(",")) {
                try { targets.add(UUID.fromString(part.trim())); } catch (IllegalArgumentException ignored) { }
            }
        }
        boolean staffResolve = memberCsv == null && "STAFF".equalsIgnoreCase(ch);

        // Each player is checked + messaged on their own entity thread —
        // hasPermission/sendMessage are region-bound on Folia (same pattern
        // PlotChatService.broadcast uses).
        for (Player online : Bukkit.getOnlinePlayers()) {
            Player target = online;
            plugin.runMain(target, () -> {
                boolean wants = targets.contains(target.getUniqueId())
                        || (staffResolve && (target.hasPermission(com.aegisguard.chat.PlotChatService.PERM_STAFF)
                                || target.hasPermission("aegis.admin.staffchat")
                                || target.isOp()));
                if (!wants || !target.isOnline()) return;
                String line = plugin.plotChat() != null
                        ? plugin.plotChat().formatRelayed(ch, lbl, sn, text, target)
                        : "&8[&b" + lbl + "&8] &f" + sn + "&7: &f" + text;
                target.sendMessage(line);
            });
        }
    }

    /** Deliver a broadcast event to every online player on this backend. */
    private void deliverBroadcast(String payload) {
        if (payload == null || payload.length() > MAX_PAYLOAD_CHARS) return;
        Map<String, String> fields = decode(payload);
        String text = sanitize(fields.get("text"), MAX_TEXT_CHARS);
        if (text == null || text.isEmpty()) return;
        String mid = fields.get("mid");
        if (mid != null && !markDelivered(mid)) return;
        String senderName = sanitize(fields.get("sender"), 24);
        for (Player online : Bukkit.getOnlinePlayers()) {
            Player target = online;
            plugin.runMain(target, () -> {
                if (!target.isOnline()) return;
                String line = plugin.gui().tr(target, "network_broadcast",
                        "&8[&dNetwork&8] &f{TEXT}");
                target.sendMessage(line.replace("{SENDER}", senderName == null ? "Network" : senderName)
                        .replace("{TEXT}", text));
            });
        }
    }

    // ------------------------------------------------------------------
    // Party roster sync — non-chat events riding the same event bus.
    // ------------------------------------------------------------------

    /**
     * Publish a {@code party} bus event (roster snapshots). Callers pass raw
     * field map contents; the message id is stamped here for dedupe. Delivery
     * rides the DB poll only — roster sync doesn't need the Forward fast path.
     */
    public void publishParty(Map<String, String> fields) {
        if (!ready() || fields == null) return;
        NetworkService n = net();
        if (n == null) return;
        Map<String, String> safe = new HashMap<>(fields);
        safe.put("v", String.valueOf(NetworkStore.PROTOCOL_VERSION));
        safe.put("mid", UUID.randomUUID().toString());
        String payload = encode(safe);
        plugin.scheduler().runAsync(() -> n.store().publishEvent(n.serverName(), "party", payload));
    }

    /** Route a roster event to PartyService — never displayed as chat. */
    private void deliverParty(String payload) {
        if (!plugin.getConfig().getBoolean("party.network_sync", true)) return;
        if (payload == null || payload.length() > MAX_PAYLOAD_CHARS) return;
        Map<String, String> fields = decode(payload);
        String mid = fields.get("mid");
        if (mid != null && !markDelivered(mid)) return;
        // Roster fields land on the sidebar — scrub formatting injection here too.
        fields.replaceAll((key, value) -> sanitize(value, 1024));
        if (plugin.parties() != null) plugin.parties().applyRemoteRoster(fields);
    }

    /**
     * Dedupe: true when this message id is new. The set is insertion-ordered
     * and evicts only its oldest entry past {@link #MAX_DELIVERED_IDS} — a
     * full clear would un-dedupe everything seen recently.
     */
    private boolean markDelivered(String mid) {
        synchronized (delivered) {
            if (!delivered.add(mid)) return false;
            if (delivered.size() > MAX_DELIVERED_IDS) {
                java.util.Iterator<String> oldest = delivered.iterator();
                if (oldest.hasNext()) { oldest.next(); oldest.remove(); }
            }
            return true;
        }
    }

    /**
     * Remote-supplied display text: strip color/format injection markers and
     * control characters, then cap the length. A remote backend (or a leaked
     * DB credential) must never smuggle formatting into local chat.
     */
    private static String sanitize(String raw, int maxChars) {
        if (raw == null) return null;
        StringBuilder out = new StringBuilder(Math.min(raw.length(), maxChars));
        for (char c : raw.toCharArray()) {
            if (out.length() >= maxChars) break;
            if (c == '&' || c == '§' || Character.isISOControl(c)) continue;
            out.append(c);
        }
        return out.toString().trim();
    }

    // ------------------------------------------------------------------
    // Cursor + pruning
    // ------------------------------------------------------------------

    /**
     * Events behind the bus cursor right now — a rising lag means this backend
     * is losing ground on the shared bus (#80.6). Call off the main thread.
     */
    public long busLag() {
        try {
            long cur = cursor.get();
            return cur < 0 ? -1L : Math.max(0L, maxEventId() - cur);
        } catch (Exception t) {
            return -1L;
        }
    }

    private long maxEventId() throws Exception {
        try (var c = ((com.aegisguard.data.SQLDataStore) plugin.store()).getConnection();
             var s = c.createStatement();
             var rs = s.executeQuery("SELECT COALESCE(MAX(id),0) FROM aegis_network_events")) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    private void maybePrune() {
        long now = System.currentTimeMillis();
        if (now - lastPrune < 60_000L) return;
        lastPrune = now;
        Safe.run(() -> net().store().pruneEvents(300_000L), "NetworkChatService.maybePrune");
    }

    // ------------------------------------------------------------------
    // Tiny k=v; codec with \; escaping (matches settings-blob convention)
    // ------------------------------------------------------------------

    private String encode(Map<String, String> fields) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, String> e : fields.entrySet()) {
            if (out.length() > 0) out.append(';');
            out.append(e.getKey()).append('=').append(escape(e.getValue()));
        }
        return out.toString();
    }

    private Map<String, String> decode(String payload) {
        Map<String, String> out = new HashMap<>();
        if (payload == null) return out;
        StringBuilder cur = new StringBuilder();
        List<String> parts = new ArrayList<>();
        boolean esc = false;
        for (char c : payload.toCharArray()) {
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
}
