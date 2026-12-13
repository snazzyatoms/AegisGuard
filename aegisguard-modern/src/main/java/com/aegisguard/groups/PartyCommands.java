package com.aegisguard.groups;

import com.aegisguard.util.TeleportUtil;
import com.aegisguard.util.Vars;
import com.aegisguard.AegisGuard;
import com.aegisguard.commands.CommandBase;
import com.aegisguard.travel.SafeTravelResult;
import com.aegisguard.travel.SafeTravelService;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.UUID;

/**
 * /ag party — open-ended player groups with the sidebar roster. Form a party
 * for a dungeon run, a build session, or just exploring; the sidebar shows the
 * crew either way. Arena-run parties appear on the sidebar automatically.
 */
public final class PartyCommands extends CommandBase {

    public PartyCommands(AegisGuard plugin) {
        super(plugin);
    }

    public void handleParty(Player p, String[] args) {
        PartyService parties = plugin.parties();
        if (parties == null || !parties.enabled()) {
            sendKey(p, "party_disabled", "&cParties are disabled on this server.");
            return;
        }
        String sub = args.length > 1 ? args[1].toLowerCase(java.util.Locale.ROOT) : "info";
        switch (sub) {
            case "create" -> {
                String name = args.length > 2 ? String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length)) : null;
                Party party = parties.createParty(p, name);
                if (party == null) {
                    sendKey(p, "party_create_failed", "&cCould not create a party right now.");
                } else {
                    // getName() is null for a default party — the translated
                    // title lives on the viewer-rendered view (#189).
                    PartyService.PartyView view = parties.viewFor(p);
                    sendKey(p, "party_created",
                            "&aParty formed: &f{PARTY}&a. Invite friends with &f/ag party invite <player>&a.",
                            Vars.of("PARTY", view != null ? view.title() : party.getName()));
                }
            }
            case "invite" -> {
                if (args.length < 3) { sendKey(p, "party_invite_usage", "&eUsage: /ag party invite <player>"); return; }
                Player target = Bukkit.getPlayer(args[2]);
                if (target == null || !target.isOnline()) {
                    sendKey(p, "party_invite_offline", "&cThat player is not online.");
                    return;
                }
                Party party = parties.partyOf(p.getUniqueId());
                if (party != null && !party.isLeader(p.getUniqueId())) {
                    sendKey(p, "party_not_leader", "&cOnly the party leader can invite.");
                    return;
                }
                if (parties.invite(p, target)) {
                    sendKey(p, "party_invited", "&aInvited &f{PLAYER}&a to your party.",
                            Vars.of("PLAYER", target.getName()));
                    sendMember(target, "party_invite_received",
                            "&e{PLAYER} invited you to their party. &f/ag party accept&e to join.",
                            Vars.of("PLAYER", p.getName()));
                } else {
                    sendKey(p, "party_invite_failed", "&cCould not invite that player (party full, already grouped, or cooling down).");
                }
            }
            case "accept", "join" -> {
                PartyService.JoinResult result = parties.join(p);
                switch (result) {
                    case JOINED -> {
                        PartyService.PartyView view = parties.viewFor(p);
                        sendKey(p, "party_joined", "&aYou joined &f{PARTY}&a.",
                                Vars.of("PARTY", view != null ? view.title() : partyNameUnknown(p)));
                        for (Player member : parties.onlineMembers(p.getUniqueId())) {
                            if (!member.equals(p)) sendMember(member, "party_member_joined",
                                    "&a{PLAYER} joined the party.", Vars.of("PLAYER", p.getName()));
                        }
                    }
                    case PARTY_FULL -> sendKey(p, "party_full", "&cThat party is full.");
                    case ALREADY_IN_PARTY -> sendKey(p, "party_already_in", "&cYou're already in a party — &f/ag party leave &cfirst.");
                    default -> sendKey(p, "party_no_invite", "&cNo pending party invite.");
                }
            }
            case "decline" -> {
                if (parties.decline(p)) sendKey(p, "party_declined", "&7Invite declined.");
                else sendKey(p, "party_no_invite", "&cNo pending party invite.");
            }
            case "leave" -> {
                Party party = parties.removeMember(p.getUniqueId());
                if (party == null) {
                    sendKey(p, "party_not_in", "&cYou're not in a party.");
                } else {
                    sendKey(p, "party_left", "&7You left the party.");
                    for (UUID id : party.getMembers()) {
                        Player member = Bukkit.getPlayer(id);
                        if (member != null) sendMember(member, "party_member_left",
                                "&7{PLAYER} left the party.", Vars.of("PLAYER", p.getName()));
                    }
                }
            }
            case "kick" -> {
                if (args.length < 3) { sendKey(p, "party_kick_usage", "&eUsage: /ag party kick <player>"); return; }
                UUID targetId = resolveMemberId(parties, parties.partyOf(p.getUniqueId()), args[2]);
                if (targetId == null) {
                    sendKey(p, "party_member_unknown",
                            "&cNo party member named &f{PLAYER}&c.", Vars.of("PLAYER", args[2]));
                    return;
                }
                if (parties.kick(p, targetId)) {
                    sendKey(p, "party_kicked", "&eRemoved &f{PLAYER}&e from the party.",
                            Vars.of("PLAYER", parties.displayName(targetId)));
                    sendMember(Bukkit.getPlayer(targetId),
                            "party_kick_received", "&cYou were removed from the party.");
                } else {
                    sendKey(p, "party_kick_failed", "&cOnly the leader can kick members.");
                }
            }
            case "promote", "leader" -> {
                if (args.length < 3) { sendKey(p, "party_promote_usage", "&eUsage: /ag party promote <player>"); return; }
                UUID targetId = resolveMemberId(parties, parties.partyOf(p.getUniqueId()), args[2]);
                if (targetId == null) {
                    sendKey(p, "party_member_unknown",
                            "&cNo party member named &f{PLAYER}&c.", Vars.of("PLAYER", args[2]));
                    return;
                }
                if (parties.promote(p, targetId)) {
                    sendKey(p, "party_promoted", "&6★ &e{PLAYER} now leads the party.",
                            Vars.of("PLAYER", parties.displayName(targetId)));
                    sendMember(Bukkit.getPlayer(targetId),
                            "party_promoted_you", "&6★ You now lead the party.");
                } else {
                    sendKey(p, "party_kick_failed", "&cOnly the leader can promote members.");
                }
            }
            case "rally" -> {
                if (!plugin.getConfig().getBoolean("party.rally_enabled", true)) {
                    sendKey(p, "party_rally_disabled", "&cParty rallies are disabled on this server.");
                    return;
                }
                Party party = parties.partyOf(p.getUniqueId());
                if (party == null) {
                    sendKey(p, "party_not_in", "&cYou're not in a party.");
                    return;
                }
                if (party.isLeader(p.getUniqueId())) {
                    // Leader plants the point at their feet.
                    if (parties.plantRally(p) == null) {
                        sendKey(p, "party_kick_failed", "&cOnly the leader can do that.");
                        return;
                    }
                    sendKey(p, "party_rally_set", "&6⚑ Rally point set. &fMembers: /ag party rally &6to join you.");
                    for (Player member : parties.onlineMembers(p.getUniqueId())) {
                        if (!member.equals(p)) sendMember(member, "party_rally_called",
                                "&6⚑ {PLAYER} called a rally — &f/ag party rally &6to join them.",
                                Vars.of("PLAYER", p.getName()));
                    }
                } else {
                    answerRally(p);
                }
            }
            case "track" -> {
                if (!parties.trackingEnabled()) {
                    sendKey(p, "party_track_disabled", "&cParty tracking is disabled on this server.");
                    return;
                }
                boolean on = parties.toggleTrack(p.getUniqueId());
                sendKey(p, on ? "party_track_on" : "party_track_off",
                        on ? "&aParty tracker on — member directions show above your hotbar."
                           : "&eParty tracker off.");
            }
            case "hide" -> {
                boolean hidden = parties.toggleHide(p.getUniqueId());
                sendKey(p, hidden ? "party_hide_on" : "party_hide_off",
                        hidden ? "&eYou're now off the party map — members can't see your position."
                               : "&aBack on the party map — members can see you again.");
            }
            case "ping" -> {
                if (!parties.trackingEnabled()
                        || !plugin.getConfig().getBoolean("party.ping_enabled", true)) {
                    sendKey(p, "party_ping_disabled", "&cParty pings are disabled on this server.");
                    return;
                }
                if (parties.partyOf(p.getUniqueId()) == null) {
                    sendKey(p, "party_not_in", "&cYou're not in a party.");
                    return;
                }
                if (parties.plantPing(p) == null) {
                    sendKey(p, "party_ping_wait", "&eGive it a few seconds between pings.");
                    return;
                }
                for (Player member : parties.onlineMembers(p.getUniqueId())) {
                    if (member.equals(p)) {
                        sendKey(p, "party_ping_marked",
                                "&d◎ {PLAYER} marked a spot — watch your tracker & party map.",
                                Vars.of("PLAYER", p.getName()));
                    } else {
                        sendMember(member, "party_ping_marked",
                                "&d◎ {PLAYER} marked a spot — watch your tracker & party map.",
                                Vars.of("PLAYER", p.getName()));
                    }
                }
            }
            case "map" -> {
                if (!parties.trackingEnabled()
                        || !plugin.getConfig().getBoolean("party.map_enabled", true)) {
                    sendKey(p, "party_map_disabled", "&cThe party map is disabled on this server.");
                    return;
                }
                if (parties.partyOf(p.getUniqueId()) == null) {
                    sendKey(p, "party_not_in", "&cYou're not in a party.");
                    return;
                }
                PartyMapService maps = plugin.partyMaps();
                if (maps == null) {
                    sendKey(p, "party_map_failed", "&cCould not prepare a party map right now.");
                    return;
                }
                boolean queued = maps.request(p, given -> {
                    if (given) {
                        sendKey(p, "party_map_given",
                                "&aParty map ready — your crew shows as head icons; pings are flagged.");
                    } else {
                        sendKey(p, "party_map_failed", "&cCould not prepare a party map right now.");
                    }
                });
                if (!queued) {
                    sendKey(p, "party_map_wait", "&eParty map already handed out — give it a few seconds.");
                }
            }
            case "hud", "sidebar" -> {
                if (plugin.partySidebar() == null) {
                    sendKey(p, "party_disabled", "&cParties are disabled on this server.");
                    return;
                }
                if (args.length >= 3) {
                    String mode = args[2].toLowerCase(java.util.Locale.ROOT);
                    if (mode.equals("compact") || mode.equals("full")) {
                        boolean on = plugin.partySidebar().setCompact(p, mode.equals("compact"));
                        sendKey(p, on ? "party_hud_compact" : "party_hud_full",
                                on ? "&aSidebar: compact (names only)." : "&aSidebar: full detail (health + distance).");
                        return;
                    }
                    sendKey(p, "party_hud_usage", "&eUsage: /ag party hud [compact|full]");
                    return;
                }
                boolean visible = plugin.partySidebar().toggle(p);
                sendKey(p, visible ? "party_hud_on" : "party_hud_off",
                        visible ? "&aParty sidebar shown." : "&7Party sidebar hidden.");
            }
            case "disband" -> {
                Party party = parties.partyOf(p.getUniqueId());
                if (party == null || !party.isLeader(p.getUniqueId())) {
                    sendKey(p, "party_not_leader", "&cOnly the party leader can do that.");
                    return;
                }
                for (UUID memberId : party.getMembers()) {
                    if (!memberId.equals(p.getUniqueId())) {
                        Player member = Bukkit.getPlayer(memberId);
                        if (member != null) {
                            sendMember(member, "party_disbanded", "&7The party was disbanded.");
                        }
                    }
                    parties.removeMember(memberId);
                }
                sendKey(p, "party_disbanded", "&7The party was disbanded.");
            }
            case "info", "list" -> showInfo(p, parties);
            default -> sendKey(p, "party_usage",
                    "&e/ag party &7— create, invite, accept, leave, kick, promote, rally, ping, map, track, hide, hud");
        }
    }

    /**
     * Member answers {@code /ag party rally}. The trip uses the same combat,
     * cooldown, and safe-landing gate as other player travel. Claim entry on
     * the landing spot stays with {@code ProtectionManager.onTeleportEntry},
     * which calls {@code EntryRules} when the teleport fires.
     */
    void answerRally(Player p) {
        Location rally = plugin.parties().rallyPointFor(p.getUniqueId());
        if (!rallyWorldLoaded(rally)) {
            sendKey(p, "party_rally_none", "&cNo active rally — ask the leader to run &f/ag party rally&c.");
            return;
        }
        plugin.scheduler().runEntity(p, () -> {
            if (!p.isOnline()) return;
            SafeTravelService st = plugin.safeTravel();
            if (st == null) {
                TeleportUtil.safeTeleport(plugin, p, rally).whenComplete((ok, err) ->
                        announceRally(p, err == null && Boolean.TRUE.equals(ok)));
                return;
            }
            SafeTravelResult result = st.travel(p, rally, SafeTravelService.Kind.PARTY);
            // Cross-region trips report success before the destination region
            // finishes the landing and confirmation checks. The message waits
            // until that future actually moves the player.
            if (!result.isSuccess()) return;
            result.teleportFuture().whenComplete((ok, err) ->
                    announceRally(p, err == null && Boolean.TRUE.equals(ok)));
        }, () -> { });
    }

    private void announceRally(Player p, boolean moved) {
        if (!moved || p == null) return;
        plugin.scheduler().runEntity(p, () -> {
            if (p.isOnline()) {
                sendKey(p, "party_rally_going", "&aMoving to the rally point…");
            }
        }, () -> { });
    }

    /**
     * Paper keeps a location's world in a weak reference. {@code getWorld()}
     * throws once that world is gone, and {@code isWorldLoaded()} is false when
     * the server has unloaded it. A missing server (unit tests) cannot answer
     * {@code isWorldLoaded}, so a live world reference is enough there.
     */
    private static boolean rallyWorldLoaded(Location rally) {
        if (rally == null) return false;
        try {
            return rally.isWorldLoaded();
        } catch (NullPointerException noServer) {
            try {
                return rally.getWorld() != null;
            } catch (IllegalArgumentException unloaded) {
                return false;
            }
        }
    }

    private void showInfo(Player p, PartyService parties) {
        PartyService.PartyView view = parties.viewFor(p);
        if (view == null) {
            sendKey(p, "party_info_none",
                    "&7No party. &f/ag party create&7 to start one, or accept an invite.");
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (UUID id : view.memberIds()) {
            String name = id.equals(p.getUniqueId()) ? p.getName() : parties.displayName(id);
            boolean leader = id.equals(view.leaderId());
            boolean online = Bukkit.getPlayer(id) != null;
            if (sb.length() > 0) sb.append("&8, ");
            sb.append(leader ? "&6★ " : online ? "&f" : "&7");
            sb.append(name == null ? "?" : name);
        }
        sendKey(p, "party_info", "&6{PARTY} &8— &f{MEMBERS}",
                Vars.of("PARTY", view.title(), "MEMBERS", sb.toString()));
    }

    /**
     * Resolves a member of {@code party} by name — online first, then the
     * cached member names so offline members can be kicked or promoted.
     */
    private UUID resolveMemberId(PartyService parties, Party party, String name) {
        if (party == null || name == null || name.isBlank()) return null;
        Player online = Bukkit.getPlayer(name);
        if (online != null && party.isMember(online.getUniqueId())) return online.getUniqueId();
        for (UUID id : party.getMembers()) {
            String known = parties.displayName(id);
            if (known != null && !known.equals("?") && known.equalsIgnoreCase(name.trim())) return id;
        }
        return null;
    }

    /**
     * Deliver a party notice on the recipient's region thread. The acting player
     * is already on their own thread and is told with {@code sendKey} directly.
     */
    private void sendMember(Player member, String key, String fallback) {
        sendMember(member, key, fallback, Vars.of());
    }

    private void sendMember(Player member, String key, String fallback, Map<String, String> placeholders) {
        if (member == null) return;
        plugin.scheduler().runEntity(member,
                () -> sendKey(member, key, fallback, placeholders),
                () -> { });
    }

    private String partyNameUnknown(Player viewer) {
        return com.aegisguard.util.Safe.get(
                () -> plugin.codex() == null ? null : plugin.codex().tr(viewer, "party_name_unknown"),
                "the party", "PartyCommands.partyNameUnknown");
    }
}
