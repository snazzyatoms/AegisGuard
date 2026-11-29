package com.aegisguard.groups;

import com.aegisguard.AegisGuard;
import com.aegisguard.arena.ArenaParty;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Owns general-purpose parties and presents a unified view of "the group this
 * player is in right now" — a general party, or an arena party while grouped
 * for a run. The sidebar renders that view; arena logic stays untouched.
 *
 * <p>Membership survives relogs (members show as offline) so a party feels
 * like a real group, not a session lease. Explicit leave/kick, or the last
 * member going away, ends a party.
 */
public final class PartyService implements Listener {

    public enum JoinResult { JOINED, NO_INVITE, PARTY_FULL, ALREADY_IN_PARTY }

    private final AegisGuard plugin;
    private final Map<UUID, Party> partyByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Party> parties = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastInviteAt = new ConcurrentHashMap<>();
    private final PartyRosterStore roster;
    /** Set once shutdown begins so a late async flush cannot write an emptied roster. */
    private volatile boolean closed;
    /** Presence learned from remote rosters: memberId → where they are. */
    private final Map<UUID, RemoteMember> remotePresence = new ConcurrentHashMap<>();
    /** Last entity-thread-captured location per online member (tracker never reads
     *  another entity's state off its own region). */
    private final Map<UUID, org.bukkit.Location> lastPositions = new ConcurrentHashMap<>();
    private final Map<UUID, String> memberNames = new ConcurrentHashMap<>();
    /** Hearts captured on the member's own entity thread. Absent until the first snapshot. */
    private final Map<UUID, Double> memberHealth = new ConcurrentHashMap<>();
    /** Skin URL per member, captured on the member's entity thread (for the party map). */
    private final Map<UUID, String> memberSkins = new ConcurrentHashMap<>();
    /** Per-player preferences: see the tracker / hide own position. */
    private final Map<UUID, Boolean> trackPref = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> hidePref = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastPingAt = new ConcurrentHashMap<>();
    private volatile Object syncTicker;
    private volatile Object trackerTicker;
    private PartySidebarService sidebar;

    /** What the sidebar needs about a member who lives on another backend. */
    public record RemoteMember(String name, String server, boolean online, long seenAt) { }

    public PartyService(AegisGuard plugin) {
        this.plugin = plugin;
        this.roster = new PartyRosterStore(
                new java.io.File(plugin.getDataFolder(), "parties.yml"), rosterNotices());
        applyLoaded(roster.load());
    }

    private PartyRosterStore.Notices rosterNotices() {
        return new PartyRosterStore.Notices() {
            @Override
            public void severe(String key, String fallback, Throwable error, String... kv) {
                if (error == null) plugin.console().severe(key, fallback, kv);
                else plugin.console().severe(key, fallback, error, kv);
            }

            @Override
            public void warning(String key, String fallback, String... kv) {
                plugin.console().warning(key, fallback, kv);
            }
        };
    }

    public void setSidebar(PartySidebarService sidebar) { this.sidebar = sidebar; }

    private boolean networkSyncOn() {
        return enabled() && plugin.getConfig().getBoolean("party.network_sync", true)
                && plugin.network() != null && plugin.network().isNetworked()
                && plugin.networkChat() != null;
    }

    /** Periodic roster republication — self-heals backends that joined late. */
    public void start() {
        if (syncTicker == null) {
            long period = Math.max(20L, plugin.getConfig().getLong("party.sync_interval_seconds", 60L));
            syncTicker = plugin.scheduler().runAsyncRepeating(() -> {
                if (!networkSyncOn()) return;
                for (Party party : parties.values()) {
                    // Mirrors with no local member belong to their origin
                    // backend — republishing them echoes a stale roster.
                    if (hasLocalMember(party)) publishRoster(party);
                }
            }, period, period);
        }
        if (trackerTicker == null) {
            long ticks = Math.max(10L, plugin.getConfig().getLong("party.tracker_interval_ticks", 40L));
            trackerTicker = plugin.scheduler().runGlobalRepeating(this::trackerTick, ticks, ticks);
        }
    }

    public boolean enabled() {
        return plugin.getConfig().getBoolean("party.enabled", true);
    }

    public int maxSize() {
        return Math.max(2, plugin.getConfig().getInt("party.max_size", 8));
    }

    public long inviteTtlMillis() {
        return Math.max(10L, plugin.getConfig().getLong("party.invite_expire_seconds", 60L)) * 1000L;
    }

    // ------------------------------------------------------------------
    // Lifecycle

    public Party createParty(Player leader, String name) {
        if (leader == null) return null;
        Party existing = partyByPlayer.get(leader.getUniqueId());
        if (existing != null) return existing;
        Party party = new Party(leader.getUniqueId(), cleanName(name, leader.getName()));
        parties.put(party.getPartyId(), party);
        partyByPlayer.put(leader.getUniqueId(), party);
        refreshSidebar();
        saveAsync();
        publishRoster(party);
        return party;
    }

    /** First non-null of the player's general party, else their arena party view. */
    public Party partyOf(UUID playerId) {
        return partyByPlayer.get(playerId);
    }

    /** Unified snapshot for the sidebar: general party, else arena party. */
    public PartyView viewFor(UUID playerId) {
        Party party = partyByPlayer.get(playerId);
        if (party != null) {
            return new PartyView(title(party), party.getLeaderId(), party.getMembers());
        }
        if (plugin.arena() != null) {
            ArenaParty arena = plugin.arena().getParty(playerId);
            if (arena != null && arena.size() > 1) {
                return new PartyView("Arena Party", arena.getLeaderId(), arena.getMembers());
            }
        }
        return null;
    }

    public boolean invite(Player inviter, Player target) {
        if (inviter == null || target == null || inviter.equals(target)) return false;
        Party party = partyOf(inviter.getUniqueId());
        if (party == null) party = createParty(inviter, null);
        if (party == null) return false;
        if (!party.isLeader(inviter.getUniqueId())) return false;
        if (party.size() >= maxSize() || party.isMember(target.getUniqueId())) return false;
        long now = System.currentTimeMillis();
        Long last = lastInviteAt.get(inviter.getUniqueId());
        if (last != null && now - last < 3000L) return false;
        lastInviteAt.put(inviter.getUniqueId(), now);
        party.invite(target.getUniqueId(), now + inviteTtlMillis());
        return true;
    }

    public JoinResult join(Player player) {
        if (player == null) return JoinResult.NO_INVITE;
        if (partyByPlayer.containsKey(player.getUniqueId())) return JoinResult.ALREADY_IN_PARTY;
        for (Party party : parties.values()) {
            party.purgeExpiredInvites();
            if (!party.hasInvite(player.getUniqueId())) continue;
            if (party.size() >= maxSize()) return JoinResult.PARTY_FULL;
            if (party.acceptInvite(player.getUniqueId())) {
                partyByPlayer.put(player.getUniqueId(), party);
                refreshSidebar();
                saveAsync();
                publishRoster(party);
                return JoinResult.JOINED;
            }
        }
        return JoinResult.NO_INVITE;
    }

    /** Declines a pending invite; returns true if one existed. */
    public boolean decline(Player player) {
        if (player == null) return false;
        boolean had = false;
        for (Party party : parties.values()) {
            if (party.hasInvite(player.getUniqueId())) {
                party.declineInvite(player.getUniqueId());
                had = true;
            }
        }
        return had;
    }

    /** Explicit leave or kick. Returns the affected party (may be disbanded). */
    public Party removeMember(UUID playerId) {
        Party party = partyByPlayer.remove(playerId);
        if (party == null) return null;
        party.removeMember(playerId);
        // Cached member state is only meaningful while grouped — drop it so the
        // caches stay bounded by current party size, not everyone ever grouped.
        memberNames.remove(playerId);
        memberHealth.remove(playerId);
        memberSkins.remove(playerId);
        lastPositions.remove(playerId);
        if (party.isEmpty()) {
            parties.remove(party.getPartyId());
        }
        // Arena bridge: a member who leaves, is kicked, or is disbanded mid-run
        // must come out of the run too — same path as /ag arena leave.
        if (plugin.arena() != null) {
            com.aegisguard.arena.ArenaRun run = plugin.arena().getRunForPlayer(playerId);
            Player online = Bukkit.getPlayer(playerId);
            if (run != null && online != null && online.isOnline()) {
                plugin.arena().eliminate(online, run, "leave");
            }
        }
        refreshSidebar();
        saveAsync();
        publishRoster(party);
        return party;
    }

    public boolean kick(Player leader, UUID targetId) {
        Party party = partyOf(leader == null ? null : leader.getUniqueId());
        if (party == null || !party.isLeader(leader.getUniqueId())) return false;
        if (leader.getUniqueId().equals(targetId) || !party.isMember(targetId)) return false;
        removeMember(targetId);
        return true;
    }

    public boolean promote(Player leader, UUID targetId) {
        Party party = partyOf(leader == null ? null : leader.getUniqueId());
        if (party == null || !party.isLeader(leader.getUniqueId())) return false;
        if (targetId == null || !party.isMember(targetId)) return false;
        party.setLeaderId(targetId);
        refreshSidebar();
        saveAsync();
        publishRoster(party);
        return true;
    }

    // ------------------------------------------------------------------
    // Network roster sync — mirrors of parties that span backends.
    // ------------------------------------------------------------------

    /**
     * Publish this party's full roster to the network event bus. An empty
     * member list IS published — that is the disband signal that dissolves
     * remote mirrors.
     */
    public void publishRoster(Party party) {
        if (party == null || !networkSyncOn()) return;
        Map<String, String> fields = new java.util.HashMap<>();
        fields.put("party", party.getPartyId().toString());
        fields.put("title", party.getName() == null ? "" : party.getName());
        fields.put("leader", party.getLeaderId() == null ? "" : party.getLeaderId().toString());
        fields.put("origin", plugin.network().serverName());
        StringBuilder csv = new StringBuilder();
        for (UUID m : party.getMembers()) {
            if (csv.length() > 0) csv.append(',');
            String name = displayName(m);
            boolean on = Bukkit.getPlayer(m) != null;
            csv.append(m).append('~').append(name).append('~').append(on ? 1 : 0);
        }
        fields.put("members", csv.toString());
        plugin.networkChat().publishParty(fields);
    }

    /**
     * Whether any member of this party has been online here — online now or
     * still in the local name cache. Pure remote mirrors (whose members never
     * touched this backend) return false.
     */
    private boolean hasLocalMember(Party party) {
        for (UUID id : party.getMembers()) {
            if (Bukkit.getPlayer(id) != null || memberNames.containsKey(id)) return true;
        }
        return false;
    }

    /**
     * Merge a roster event from another backend. Full-replace semantics per
     * party: the publisher's view wins for that party id; concurrent adds on
     * two backends self-heal on the next republication. A local mirror is
     * materialized whenever a roster names an online player here, so chat,
     * leave, and the sidebar all just work.
     */
    public void applyRemoteRoster(Map<String, String> fields) {
        if (fields == null || !enabled()) return;
        UUID partyId, leaderId = null;
        try {
            partyId = UUID.fromString(String.valueOf(fields.get("party")));
            String rawLeader = fields.get("leader");
            if (rawLeader != null && !rawLeader.isBlank()) {
                leaderId = UUID.fromString(rawLeader);
            }
        } catch (Throwable t) { return; }
        String title = fields.get("title");
        String origin = fields.get("origin");

        Set<UUID> memberIds = new java.util.HashSet<>();
        String csv = fields.get("members");
        if (csv != null) {
            for (String entry : csv.split(",")) {
                String[] parts = entry.split("~");
                try {
                    UUID id = UUID.fromString(parts[0]);
                    String name = parts.length > 1 ? parts[1] : "?";
                    boolean on = parts.length > 2 && "1".equals(parts[2]);
                    memberIds.add(id);
                    remotePresence.put(id, new RemoteMember(name, origin, on, System.currentTimeMillis()));
                } catch (Throwable ignored) { }
            }
        }
        if (memberIds.isEmpty()) {
            // Empty roster = the origin disbanded it: dissolve the mirror.
            Party removed = parties.remove(partyId);
            if (removed != null) {
                for (UUID id : new java.util.HashSet<>(removed.getMembers())) {
                    partyByPlayer.remove(id, removed);
                }
                refreshSidebar();
            }
            return;
        }

        Party mirror = parties.get(partyId);
        boolean anyLocalOnline = memberIds.stream().anyMatch(id -> Bukkit.getPlayer(id) != null);
        if (mirror == null && anyLocalOnline && leaderId != null) {
            mirror = new Party(leaderId, title, partyId);
            parties.put(partyId, mirror);
        }
        if (mirror == null) return;
        mirror.setName(title);
        if (leaderId != null) mirror.setLeaderId(leaderId);
        for (UUID id : new java.util.HashSet<>(mirror.getMembers())) {
            if (!memberIds.contains(id)) {
                mirror.removeMember(id);
                partyByPlayer.remove(id, mirror);
            }
        }
        for (UUID id : memberIds) {
            // A player already in a different local party keeps their local
            // membership — the remote roster does not steal routing.
            Party current = partyByPlayer.get(id);
            if (current != null && !current.getPartyId().equals(partyId)) continue;
            mirror.addMember(id);
            partyByPlayer.put(id, mirror);
        }
        remotePresence.entrySet().removeIf(e ->
                !memberIds.contains(e.getKey()) && e.getValue().seenAt() < System.currentTimeMillis() - 300_000L);
        refreshSidebar();
    }

    /** Remote presence for the sidebar: name/server for members not online here. */
    public RemoteMember remoteStatus(UUID memberId) {
        return memberId == null ? null : remotePresence.get(memberId);
    }

    /** Cached display name, then the offline profile. Never reads a live entity. */
    public String displayName(UUID id) {
        if (id == null) return "?";
        String cached = memberNames.get(id);
        if (cached != null && !cached.isBlank()) return cached;
        RemoteMember known = remotePresence.get(id);
        if (known != null && known.name() != null && !known.name().isBlank() && !"?".equals(known.name())) {
            return known.name();
        }
        try {
            String name = Bukkit.getOfflinePlayer(id).getName();
            return name == null || name.isBlank() ? "?" : name;
        } catch (Throwable t) {
            return "?";
        }
    }

    // ------------------------------------------------------------------
    // Rally — leader plants a point, members teleport to it on their own call.

    /** Leader plants the party's rally point at their feet. */
    public Party plantRally(Player leader) {
        Party party = partyOf(leader == null ? null : leader.getUniqueId());
        if (party == null || !party.isLeader(leader.getUniqueId())) return null;
        long ttl = Math.max(15L, plugin.getConfig().getLong("party.rally_expire_seconds", 120L)) * 1000L;
        party.rally(leader.getLocation(), System.currentTimeMillis() + ttl);
        return party;
    }

    /** Active rally point for the player's party (null if none/expired). */
    public Location rallyPointFor(UUID playerId) {
        Party party = partyOf(playerId);
        return party == null ? null : party.rallyPoint();
    }

    // ------------------------------------------------------------------
    // Live tracker — MMO-style compass HUD plus a shared ping marker.
    // Positions are only ever read on each member's own entity thread and
    // cached; the HUD composes from that cache, so no off-region access.

    public boolean trackingEnabled() {
        return enabled() && plugin.getConfig().getBoolean("party.tracking_enabled", true);
    }

    public boolean showsTracker(UUID playerId) {
        Boolean pref = trackPref.get(playerId);
        return pref == null || pref;
    }

    /** Whether this member hides their position from the party tracker + sidebar distance. */
    public boolean isHidden(UUID playerId) {
        Boolean pref = hidePref.get(playerId);
        return pref != null && pref;
    }

    /**
     * Last entity-thread-captured position of a member, or null when offline, unreported,
     * or hidden. Reading this never touches another entity off its region.
     */
    public org.bukkit.Location positionOf(UUID playerId) {
        return playerId == null ? null : lastPositions.get(playerId);
    }

    /** Cached display name captured on the member's own thread (null if never seen). */
    public String nameOf(UUID playerId) {
        return playerId == null ? null : memberNames.get(playerId);
    }

    /** Cached health (0–20 scale) captured on the member's own thread, or null if not yet seen. */
    public Double healthOf(UUID playerId) {
        return playerId == null ? null : memberHealth.get(playerId);
    }

    /** Cached skin URL captured on the member's own thread (null if never seen). */
    public String skinUrlOf(UUID playerId) {
        return playerId == null ? null : memberSkins.get(playerId);
    }

    public boolean toggleTrack(UUID playerId) {
        boolean next = !showsTracker(playerId);
        trackPref.put(playerId, next);
        saveAsync();
        return next;
    }

    public boolean toggleHide(UUID playerId) {
        boolean next = !isHidden(playerId);
        hidePref.put(playerId, next);
        if (next) lastPositions.remove(playerId);
        saveAsync();
        return next;
    }

    private void trackerTick() {
        boolean tracking = trackingEnabled();
        for (Party party : parties.values()) {
            if (tracking) {
                org.bukkit.Location ping = party.pingPoint();
                if (ping != null && ping.getWorld() != null
                        && plugin.getConfig().getBoolean("party.ping_beam", true)) {
                    plugin.scheduler().runAt(ping, () -> spawnPingBeam(ping));
                }
            }
            for (UUID id : party.getMembers()) {
                Player member = Bukkit.getPlayer(id);
                if (member == null) continue;
                plugin.scheduler().runEntity(member, () -> tickMember(party, member, tracking), () -> { });
            }
        }
    }

    /**
     * Snapshots name, health, skin, and position. Caller must be on {@code member}'s entity thread.
     * The sidebar and party map read only these caches for anyone except the viewer.
     */
    public void captureMember(Player member) {
        if (member == null) return;
        memberNames.put(member.getUniqueId(), member.getName());
        memberHealth.put(member.getUniqueId(), member.getHealth());
        try {
            java.net.URL skin = member.getPlayerProfile().getTextures().getSkin();
            if (skin != null) memberSkins.put(member.getUniqueId(), skin.toString());
        } catch (Throwable ignored) { }
        if (!isHidden(member.getUniqueId())) {
            lastPositions.put(member.getUniqueId(), member.getLocation().clone());
        }
    }

    /** Runs on the member's own entity thread. Position capture always runs (the sidebar
     *  distance and party map both read the cache); only the HUD honors the toggle. */
    private void tickMember(Party party, Player member, boolean tracking) {
        captureMember(member);
        if (!tracking || !showsTracker(member.getUniqueId())) return;
        String hud = trackerHud(party, member);
        if (hud != null) com.aegisguard.util.Text.actionBar(member, hud);
    }

    private String trackerHud(Party party, Player viewer) {
        org.bukkit.Location from = viewer.getLocation();
        record Entry(double distance, String text) { }
        List<Entry> entries = new ArrayList<>();
        for (UUID otherId : party.getMembers()) {
            if (otherId.equals(viewer.getUniqueId()) || isHidden(otherId)) continue;
            org.bukkit.Location target = lastPositions.get(otherId);
            String name = memberNames.get(otherId);
            if (target == null || name == null) continue;
            boolean sameWorld = target.getWorld() != null && target.getWorld().equals(from.getWorld());
            double distance = sameWorld ? from.distance(target) : Double.MAX_VALUE;
            entries.add(new Entry(distance, "§f" + name + "§7" + (sameWorld
                    ? " " + compassArrow(from, target) + " " + (int) Math.round(distance) + "m"
                    : " " + hudKey(viewer, "party_hud_other_realm", "&8·other realm"))));
        }
        org.bukkit.Location ping = party.pingPoint();
        if (ping != null && ping.getWorld() != null && ping.getWorld().equals(from.getWorld())) {
            double distance = from.distance(ping);
            entries.add(new Entry(distance, hudKey(viewer, "party_hud_ping", "&d◎ ping")
                    + "§7 " + compassArrow(from, ping) + " " + (int) Math.round(distance) + "m"));
        }
        if (entries.isEmpty()) return null;
        int max = Math.max(1, plugin.getConfig().getInt("party.tracker_max_entries", 3));
        entries.sort(Comparator.comparingDouble(Entry::distance));
        StringBuilder hud = new StringBuilder("§e⚑ ");
        for (int i = 0; i < Math.min(max, entries.size()); i++) {
            if (i > 0) hud.append("  §8•  ");
            hud.append(entries.get(i).text());
        }
        return hud.toString();
    }

    /** Localized HUD fragment (action bar text goes through the codex like chat). */
    private String hudKey(Player viewer, String key, String fallback) {
        try {
            if (plugin.gui() != null) return plugin.gui().tr(viewer, key, fallback);
        } catch (Throwable ignored) { }
        return fallback;
    }

    /** 8-sector arrow for the bearing from viewer to target, relative to the viewer's yaw. */
    private String compassArrow(org.bukkit.Location from, org.bukkit.Location to) {
        double bearing = Math.toDegrees(Math.atan2(-(to.getX() - from.getX()),
                to.getZ() - from.getZ()));
        double rel = ((bearing - from.getYaw()) % 360 + 540) % 360 - 180;
        if (rel >= -22.5 && rel < 22.5) return "↑";
        if (rel >= 22.5 && rel < 67.5) return "↗";
        if (rel >= 67.5 && rel < 112.5) return "→";
        if (rel >= 112.5 && rel < 157.5) return "↘";
        if (rel >= -67.5 && rel < -22.5) return "↖";
        if (rel >= -112.5 && rel < -67.5) return "←";
        if (rel >= -157.5 && rel < -112.5) return "↙";
        return "↓";
    }

    /** Members can mark a spot the whole party sees on the tracker + a light beam. */
    public Party plantPing(Player member) {
        if (member == null || !trackingEnabled()
                || !plugin.getConfig().getBoolean("party.ping_enabled", true)) return null;
        Party party = partyOf(member.getUniqueId());
        if (party == null) return null;
        long now = System.currentTimeMillis();
        Long last = lastPingAt.get(member.getUniqueId());
        if (last != null && now - last < 5000L) return null;
        lastPingAt.put(member.getUniqueId(), now);
        org.bukkit.block.Block looked = member.getTargetBlockExact(64);
        org.bukkit.Location point = looked != null
                ? looked.getLocation().add(0.5, 1.0, 0.5) : member.getLocation();
        long ttl = Math.max(10L, plugin.getConfig().getLong("party.ping_expire_seconds", 90L)) * 1000L;
        party.ping(point, now + ttl);
        return party;
    }

    /** A short column of light at the ping — spawned on the ping's own region tick. */
    private void spawnPingBeam(org.bukkit.Location point) {
        try {
            point.getWorld().spawnParticle(org.bukkit.Particle.END_ROD, point, 30,
                    0.25, 4.5, 0.25, 0.005);
        } catch (Throwable ignored) { }
    }

    /** All online member UUIDs of the player's party (for notifications). */
    public List<Player> onlineMembers(UUID playerId) {
        Party party = partyOf(playerId);
        List<Player> out = new ArrayList<>();
        if (party == null) return out;
        for (UUID id : party.getMembers()) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) out.add(p);
        }
        return out;
    }

    // ------------------------------------------------------------------
    // Events

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        // Membership persists through relog — the sidebar shows them offline.
        refreshSidebar();
    }

    private String title(Party party) {
        String name = party.getName();
        return (name == null || name.isBlank()) ? "Party" : name;
    }

    private String cleanName(String name, String fallback) {
        if (name == null || name.isBlank()) return fallback + "'s Party";
        String stripped = name.replaceAll("[^\\p{L}\\p{N} _'-]", "").trim();
        return stripped.isEmpty() ? fallback + "'s Party"
                : stripped.substring(0, Math.min(stripped.length(), 24));
    }

    private void refreshSidebar() {
        if (sidebar != null) sidebar.requestRefresh();
    }

    /** Persists once, then clears all parties (plugin disable / module off). */
    public void shutdown() {
        if (syncTicker != null) {
            try { plugin.scheduler().cancel(syncTicker); } catch (Throwable ignored) { }
            syncTicker = null;
        }
        if (trackerTicker != null) {
            try { plugin.scheduler().cancel(trackerTicker); } catch (Throwable ignored) { }
            trackerTicker = null;
        }
        synchronized (this) {
            closed = true;
            flushUnlocked(true);
            parties.clear();
            partyByPlayer.clear();
            lastInviteAt.clear();
            remotePresence.clear();
            lastPositions.clear();
            memberNames.clear();
            memberHealth.clear();
            lastPingAt.clear();
        }
    }

    // ------------------------------------------------------------------
    // Persistence — parties.yml. Writes are atomic; a bad load blocks every later write,
    // including the flush on disable.

    private void applyLoaded(PartyRosterStore.LoadResult result) {
        if (result == null || result.status() != PartyRosterStore.Status.LOADED) return;
        for (PartyRosterStore.StoredParty row : result.parties()) {
            Party party = new Party(row.leader(), row.name(), row.id());
            for (UUID member : row.members()) party.addMember(member);
            if (party.isEmpty()) continue;
            parties.put(party.getPartyId(), party);
            for (UUID member : party.getMembers()) partyByPlayer.put(member, party);
        }
        for (Map.Entry<UUID, PartyRosterStore.StoredPrefs> entry : result.prefs().entrySet()) {
            trackPref.put(entry.getKey(), entry.getValue().track());
            hidePref.put(entry.getKey(), entry.getValue().hide());
        }
    }

    private void saveAsync() {
        plugin.scheduler().runAsync(() -> flush(false));
    }

    /** Writes parties.yml when the module is on. Disable calls {@link #flush(boolean)} with force. */
    public void save() {
        flush(false);
    }

    /** {@code forceOnDisable} still writes when {@code party.enabled} is false. */
    private void flush(boolean forceOnDisable) {
        synchronized (this) {
            if (closed && !forceOnDisable) return;
            flushUnlocked(forceOnDisable);
        }
    }

    private void flushUnlocked(boolean forceOnDisable) {
        if (!PartyRosterStore.shouldWrite(forceOnDisable, enabled(), roster.isHealthy())) {
            if (!roster.isHealthy()) roster.noteSaveBlocked();
            return;
        }
        roster.save(snapshot());
    }

    private PartyRosterStore.Snapshot snapshot() {
        java.util.List<PartyRosterStore.StoredParty> rows = new java.util.ArrayList<>();
        for (Party party : parties.values()) {
            rows.add(new PartyRosterStore.StoredParty(
                    party.getPartyId(), party.getName(), party.getLeaderId(),
                    java.util.List.copyOf(party.getMembers())));
        }
        java.util.Map<UUID, PartyRosterStore.StoredPrefs> prefs = new java.util.LinkedHashMap<>();
        Set<UUID> prefIds = new java.util.HashSet<>(trackPref.keySet());
        prefIds.addAll(hidePref.keySet());
        for (UUID id : prefIds) {
            prefs.put(id, new PartyRosterStore.StoredPrefs(showsTracker(id), isHidden(id)));
        }
        return new PartyRosterStore.Snapshot(rows, prefs);
    }

    /** Immutable render model for the sidebar: title + member set + leader. */
    public record PartyView(String title, UUID leaderId, Set<UUID> memberIds) { }
}
