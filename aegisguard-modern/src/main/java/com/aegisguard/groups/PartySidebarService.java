package com.aegisguard.groups;

import com.aegisguard.util.Vars;
import com.aegisguard.AegisGuard;
import com.aegisguard.util.Safe;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Party sidebar: a per-player scoreboard that appears while you're grouped —
 * party name on top, then each member with a live health read, the leader
 * crowned, offline members greyed. Works for general parties and arena-run
 * parties alike (via {@link PartyService#viewFor}).
 *
 * <p>The refresh loop runs on the global region and only decides who is online.
 * Each viewer's board is snapshotted and drawn on that viewer's entity thread.
 * Health, name, and position for every other member come from caches filled on
 * that member's own entity thread — the sidebar never calls {@code getHealth}
 * or {@code getLocation} on someone else's player. Boards a player already had
 * are remembered and restored when the party ends, so we never clobber another
 * plugin's sidebar.
 */
public final class PartySidebarService {

    private static final String OBJECTIVE = "aegis_party";

    private final AegisGuard plugin;
    private final PartyService parties;
    private final Map<UUID, Scoreboard> ourBoards = new ConcurrentHashMap<>();
    private final Map<UUID, Scoreboard> previousBoards = new ConcurrentHashMap<>();
    private final Set<UUID> hidden = ConcurrentHashMap.newKeySet();
    /** Compact mode: names only — no health/distance suffix. */
    private final Set<UUID> compact = ConcurrentHashMap.newKeySet();
    private volatile Object ticker;

    public PartySidebarService(AegisGuard plugin, PartyService parties) {
        this.plugin = plugin;
        this.parties = parties;
    }

    /** Folia has no per-entity scoreboard API — setScoreboard throws there. */
    private boolean scoreboardsSupported() {
        try {
            return plugin == null || !plugin.isFolia();
        } catch (Exception t) {
            return true;
        }
    }

    public boolean sidebarEnabled() {
        return scoreboardsSupported()
                && plugin.getConfig().getBoolean("party.sidebar.enabled", true);
    }

    public boolean toggle(Player player) {
        if (player == null) return true;
        if (!scoreboardsSupported()) {
            boolean sent = Safe.get(() -> {
                if (plugin.msg() == null) return false;
                plugin.msg().send(player, "party_sidebar_unavailable");
                return true;
            }, false, "PartySidebarService.unavailableMsg");
            if (sent) return true;
            player.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&',
                    "&7The party sidebar is not available on this server — try &f/ag party info&7."));
            return true;
        }
        boolean nowHidden = !hidden.remove(player.getUniqueId());
        if (nowHidden) {
            hidden.add(player.getUniqueId());
            clearBoard(player);
        }
        return !nowHidden;
    }

    public boolean isHidden(UUID playerId) { return hidden.contains(playerId); }

    /** true = names-only lines; false = full detail (health, distance). */
    public boolean setCompact(Player player, boolean on) {
        if (player == null) return false;
        if (on) compact.add(player.getUniqueId()); else compact.remove(player.getUniqueId());
        return on;
    }

    public boolean isCompact(UUID playerId) { return compact.contains(playerId); }

    private boolean showHealth() {
        return plugin.getConfig().getBoolean("party.sidebar.show_health", true);
    }

    private boolean showDistance() {
        return plugin.getConfig().getBoolean("party.sidebar.show_distance", true);
    }

    private boolean showOffline() {
        return plugin.getConfig().getBoolean("party.sidebar.show_offline", true);
    }

    /**
     * Drop this viewer's scoreboards. Hide and compact preferences stay, the
     * same way tracker preferences survive a relog for the rest of the uptime.
     */
    void onQuit(UUID playerId) {
        if (playerId == null) return;
        ourBoards.remove(playerId);
        previousBoards.remove(playerId);
    }

    /** Schedule a refresh. Safe from a command thread: it does not read other players. */
    public void requestRefresh() { refresh(); }

    /** Start the health/name refresh loop. Safe to call once at enable. */
    public void start() {
        if (!sidebarEnabled() || ticker != null) return;
        long period = Math.max(10L, plugin.getConfig().getLong("party.sidebar.refresh_ticks", 20L));
        ticker = plugin.scheduler().runGlobalRepeating(this::refresh, period, period);
    }

    /** Stop the loop and clear every board we set (plugin disable). */
    public void shutdown() {
        if (ticker != null) {
            Safe.run(() -> plugin.scheduler().cancel(ticker), "PartySidebarService.shutdown");
            ticker = null;
        }
        for (Player p : Bukkit.getOnlinePlayers()) clearBoard(p);
        ourBoards.clear();
        previousBoards.clear();
        hidden.clear();
        compact.clear();
    }

    // ------------------------------------------------------------------

    private void refresh() {
        if (!sidebarEnabled()) return;
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (viewer == null) continue;
            UUID viewerId = viewer.getUniqueId();
            PartyService.PartyView view = hidden.contains(viewerId) ? null : parties.viewFor(viewerId);
            if (view == null) {
                if (ourBoards.containsKey(viewerId)) clearBoard(viewer);
                continue;
            }
            Player target = viewer;
            plugin.scheduler().runEntity(target, () -> {
                if (!target.isOnline()) return;
                parties.captureMember(target);
                applyBoard(target, view.title(), renderLines(target, view));
            }, () -> { });
        }
    }

    /** Build the sidebar rows: "★ Name ❤20 35m" style, leader first. */
    private List<String> renderLines(Player viewer, PartyService.PartyView view) {
        int max = Math.max(4, plugin.getConfig().getInt("party.sidebar.max_lines", 12));
        List<UUID> ordered = new ArrayList<>(view.memberIds());
        ordered.sort((a, b) -> {
            if (a.equals(view.leaderId())) return -1;
            if (b.equals(view.leaderId())) return 1;
            return 0;
        });
        List<String> lines = new ArrayList<>();
        lines.add("§8────────────");
        int shown = 0;
        int hiddenOffline = 0;
        for (UUID id : ordered) {
            if (shown >= max - 1) break;
            if (!showOffline() && !id.equals(viewer.getUniqueId()) && Bukkit.getPlayer(id) == null) {
                hiddenOffline++;
                continue;
            }
            lines.add(memberLine(viewer, id, view.leaderId()));
            shown++;
        }
        int overflow = ordered.size() - shown - hiddenOffline;
        if (overflow > 0) lines.add(tr(viewer, "party_sidebar_more", "&7+{COUNT} more…",
                Vars.of("COUNT", String.valueOf(overflow))));
        if (hiddenOffline > 0) lines.add(tr(viewer, "party_sidebar_offline_count",
                "&8+{COUNT} offline", Vars.of("COUNT", String.valueOf(hiddenOffline))));
        return lines;
    }

    private String memberLine(Player viewer, UUID id, UUID leaderId) {
        boolean leader = id.equals(leaderId);
        boolean minimal = compact.contains(viewer.getUniqueId());
        if (Bukkit.getPlayer(id) == null) {
            // Remote member on another backend: name @server, not "offline".
            PartyService.RemoteMember remote = parties.remoteStatus(id);
            if (remote != null && remote.online()) {
                return "§b" + (leader ? "★ " : "● ") + remote.name() + " "
                        + tr(viewer, "party_sidebar_remote_at", "&8@{SERVER}",
                                Vars.of("SERVER", remote.server()));
            }
            String name = remote != null && remote.name() != null && !remote.name().isBlank()
                    ? remote.name() : parties.displayName(id);
            return "§7" + (leader ? "★ " : "○ ") + name + " "
                    + tr(viewer, "party_sidebar_offline", "&8offline");
        }
        String nameColor = leader ? "§6" : "§f";
        String suffix = "";
        if (!minimal) {
            if (showHealth()) {
                Double health = parties.healthOf(id);
                if (health != null) suffix += healthSuffix(health);
            }
            if (showDistance() && !id.equals(viewer.getUniqueId()) && !parties.isHidden(id)) {
                suffix += distanceSuffix(viewer, id);
            }
        }
        String name = parties.displayName(id);
        return nameColor + (leader ? "★ " : "● ") + name + suffix;
    }

    /** Hearts from a snapshot. {@code health} is the raw player health, clamped to 0–20. */
    public static String healthSuffix(double health) {
        int hp = (int) Math.ceil(Math.max(0.0D, Math.min(health, 20.0D)));
        String hpColor = hp >= 15 ? "§a" : hp >= 8 ? "§e" : "§c";
        return " " + hpColor + "❤" + hp;
    }

    /** Same-world distance from the viewer. Caller is on the viewer's entity thread. */
    private String distanceSuffix(Player viewer, UUID id) {
        return Safe.get(() -> {
            org.bukkit.Location target = parties.positionOf(id);
            org.bukkit.Location from = viewer.getLocation();
            if (target == null || from.getWorld() == null || target.getWorld() == null
                    || !from.getWorld().equals(target.getWorld())) {
                return "";
            }
            int dist = (int) Math.round(from.distance(target));
            return " " + tr(viewer, "party_sidebar_distance", "&8{DIST}m",
                    Vars.of("DIST", String.valueOf(dist)));
        }, "", "PartySidebarService.distance");
    }

    /** Localized sidebar fragment via the codex (falls back to English when absent). */
    private String tr(Player viewer, String key, String fallback) {
        return tr(viewer, key, fallback, Vars.of());
    }

    private String tr(Player viewer, String key, String fallback, Map<String, String> placeholders) {
        if (plugin.gui() == null) return fallback;
        return Safe.get(() -> plugin.gui().tr(viewer, key, fallback, placeholders), fallback,
                "PartySidebarService.tr");
    }

    /** Applies (or updates) the sidebar on the viewer's entity thread. */
    private void applyBoard(Player viewer, String title, List<String> lines) {
        if (viewer == null || !viewer.isOnline() || hidden.contains(viewer.getUniqueId())) return;
        Scoreboard board = ourBoards.get(viewer.getUniqueId());
        if (board == null || viewer.getScoreboard() != board) {
            // First takeover (or we lost the slot): remember what they had.
            Scoreboard current = viewer.getScoreboard();
            if (current != null && current != ourBoards.get(viewer.getUniqueId())) {
                previousBoards.putIfAbsent(viewer.getUniqueId(), current);
            }
            board = Bukkit.getScoreboardManager().getNewScoreboard();
            ourBoards.put(viewer.getUniqueId(), board);
            viewer.setScoreboard(board);
        }
        Objective obj = board.getObjective(OBJECTIVE);
        if (obj == null) {
            obj = board.registerNewObjective(OBJECTIVE, Criteria.DUMMY, title);
            obj.setDisplaySlot(DisplaySlot.SIDEBAR);
        } else if (!obj.getDisplayName().equals(title)) {
            obj.setDisplayName(title);
        }
        // Remove stale entries, then lay out current lines bottom-up.
        for (String entry : board.getEntries()) {
            if (!lines.contains(entry)) board.resetScores(entry);
        }
        int score = lines.size();
        for (String line : lines) {
            obj.getScore(line).setScore(score--);
        }
    }

    /** Returns the player's remembered board (or the main one) and forgets them. */
    private void clearBoard(Player viewer) {
        if (viewer == null) return;
        Scoreboard ours = ourBoards.remove(viewer.getUniqueId());
        Scoreboard restore = previousBoards.remove(viewer.getUniqueId());
        if (ours == null) return;
        Player target = viewer;
        plugin.scheduler().runEntity(target, () -> {
            if (!target.isOnline() || target.getScoreboard() != ours) return;
            target.setScoreboard(restore != null
                    ? restore
                    : Bukkit.getScoreboardManager().getMainScoreboard());
        }, () -> { });
    }
}
