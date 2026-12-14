package com.aegisguard.chat;

import com.aegisguard.util.PlayerText;
import com.aegisguard.util.Vars;
import com.aegisguard.AegisGuard;
import com.aegisguard.alliance.Alliance;
import com.aegisguard.config.Modules;
import com.aegisguard.data.Plot;
import com.aegisguard.groups.PartyService;
import com.aegisguard.groups.PlotGroup;
import com.aegisguard.util.Safe;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;

import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Intercept chat: one channel at a time (plot Frequency, alliance, group, or staff).
 * All four channels relay across the network when {@code network.chat.relay_channels}
 * is on; plot messages reach members of that plot on any backend, same as local.
 */
public final class PlotChatService {

    public static final String PERM_PLOT = "aegis.chat";
    public static final String PERM_ALLIANCE = "aegis.chat.alliance";
    public static final String PERM_GROUP = "aegis.chat.group";
    public static final String PERM_STAFF = "aegis.admin.staffchat";

    private static final int TITLE_MAX = 32;

    private final AegisGuard plugin;
    private final Map<UUID, UUID> tunedPlotByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Channel> channelByPlayer = new ConcurrentHashMap<>();

    public PlotChatService(AegisGuard plugin) {
        this.plugin = plugin;
    }

    public boolean isEnabled() {
        return Safe.get(() -> plugin.modules().on(Modules.Id.PLOT_CHAT), true, "PlotChatService.isEnabled");
    }

    public boolean isAllianceChatEnabled() {
        return plugin.getConfig().getBoolean("alliance_chat.enabled", true);
    }

    public boolean isAllianceEnabled() {
        return isAllianceChatEnabled();
    }

    public boolean isGroupChatEnabled() {
        return plugin.getConfig().getBoolean("group_chat.enabled", true);
    }

    public boolean isGroupEnabled() {
        return isGroupChatEnabled();
    }

    public boolean isStaffChatEnabled() {
        return plugin.getConfig().getBoolean("staff_chat.enabled", true);
    }

    public boolean isStaffEnabled() {
        return isStaffChatEnabled();
    }

    public Channel activeChannel(UUID playerId) {
        if (playerId == null) return Channel.NONE;
        Channel channel = channelByPlayer.get(playerId);
        if (channel != null) return channel;
        return tunedPlotByPlayer.containsKey(playerId) ? Channel.PLOT : Channel.NONE;
    }

    public boolean isTuned(UUID playerId) {
        return activeChannel(playerId) == Channel.PLOT;
    }

    public UUID tunedPlotId(UUID playerId) {
        return playerId == null ? null : tunedPlotByPlayer.get(playerId);
    }

    public void clearPlayer(UUID playerId) {
        if (playerId == null) return;
        tunedPlotByPlayer.remove(playerId);
        channelByPlayer.remove(playerId);
    }

    public void clearAll() {
        tunedPlotByPlayer.clear();
        channelByPlayer.clear();
    }

    public ToggleResult toggle(Player player) {
        if (player == null) return ToggleResult.NEED_MEMBER;
        UUID current = tunedPlotByPlayer.get(player.getUniqueId());
        Plot here = plugin.store() == null ? null : plugin.store().getPlotAt(player.getLocation());
        if (here == null || !isFrequencyMember(here, player.getUniqueId())) {
            if (current != null || activeChannel(player.getUniqueId()) == Channel.PLOT) {
                setChannel(player.getUniqueId(), Channel.NONE);
                return ToggleResult.OFF;
            }
            return ToggleResult.NEED_MEMBER;
        }
        if (here.getPlotId().equals(current) && activeChannel(player.getUniqueId()) == Channel.PLOT) {
            setChannel(player.getUniqueId(), Channel.NONE);
            return ToggleResult.OFF;
        }
        boolean switched = current != null && activeChannel(player.getUniqueId()) == Channel.PLOT;
        setChannel(player.getUniqueId(), Channel.PLOT);
        tunedPlotByPlayer.put(player.getUniqueId(), here.getPlotId());
        return switched ? ToggleResult.SWITCHED : ToggleResult.ON;
    }

    public void turnOff(Player player) {
        if (player != null) clearPlayer(player.getUniqueId());
    }

    public void turnOffAlliance(Player player) {
        turnOff(player, Channel.ALLIANCE);
    }

    public void turnOffGroup(Player player) {
        turnOff(player, Channel.GROUP);
    }

    public void turnOffStaff(Player player) {
        turnOff(player, Channel.STAFF);
    }

    public void turnOff(Player player, Channel channel) {
        if (player == null || channel == null || channel == Channel.NONE) return;
        if (channel == Channel.PLOT) {
            turnOff(player);
            return;
        }
        if (activeChannel(player.getUniqueId()) == channel) {
            channelByPlayer.remove(player.getUniqueId());
        }
    }

    public ToggleResult toggleAlliance(Player player) {
        if (!isAllianceChatEnabled()) return ToggleResult.DISABLED;
        if (player == null) return ToggleResult.NEED_MEMBER;
        Alliance alliance = resolveAlliance(player);
        if (alliance == null) {
            if (activeChannel(player.getUniqueId()) == Channel.ALLIANCE) {
                setChannel(player.getUniqueId(), Channel.NONE);
                return ToggleResult.OFF;
            }
            return ToggleResult.NEED_MEMBER;
        }
        if (activeChannel(player.getUniqueId()) == Channel.ALLIANCE) {
            setChannel(player.getUniqueId(), Channel.NONE);
            return ToggleResult.OFF;
        }
        setChannel(player.getUniqueId(), Channel.ALLIANCE);
        return ToggleResult.ON;
    }

    public ToggleResult toggleGroup(Player player) {
        if (!isGroupChatEnabled()) return ToggleResult.DISABLED;
        if (player == null) return ToggleResult.NEED_MEMBER;
        PlotGroup group = resolveGroup(player);
        if (group == null) {
            if (activeChannel(player.getUniqueId()) == Channel.GROUP) {
                setChannel(player.getUniqueId(), Channel.NONE);
                return ToggleResult.OFF;
            }
            return ToggleResult.NEED_MEMBER;
        }
        if (activeChannel(player.getUniqueId()) == Channel.GROUP) {
            setChannel(player.getUniqueId(), Channel.NONE);
            return ToggleResult.OFF;
        }
        setChannel(player.getUniqueId(), Channel.GROUP);
        return ToggleResult.ON;
    }

    public boolean isPartyEnabled() {
        return plugin.parties() != null && plugin.parties().enabled()
                && plugin.getConfig().getBoolean("plot_chat.party_enabled", true);
    }

    public ToggleResult toggleParty(Player player) {
        if (!isPartyEnabled()) return ToggleResult.DISABLED;
        if (player == null) return ToggleResult.NEED_MEMBER;
        PartyService.PartyView view = resolvePartyView(player);
        if (view == null || !view.memberIds().contains(player.getUniqueId())) {
            if (activeChannel(player.getUniqueId()) == Channel.PARTY) {
                setChannel(player.getUniqueId(), Channel.NONE);
                return ToggleResult.OFF;
            }
            return ToggleResult.NEED_MEMBER;
        }
        if (activeChannel(player.getUniqueId()) == Channel.PARTY) {
            setChannel(player.getUniqueId(), Channel.NONE);
            return ToggleResult.OFF;
        }
        setChannel(player.getUniqueId(), Channel.PARTY);
        return ToggleResult.ON;
    }

    public void turnOffParty(Player player) {
        turnOff(player, Channel.PARTY);
    }

    public ToggleResult toggleStaff(Player player) {
        if (!isStaffChatEnabled()) return ToggleResult.DISABLED;
        if (player == null || !canStaffChat(player)) return ToggleResult.DENIED;
        if (activeChannel(player.getUniqueId()) == Channel.STAFF) {
            setChannel(player.getUniqueId(), Channel.NONE);
            return ToggleResult.OFF;
        }
        setChannel(player.getUniqueId(), Channel.STAFF);
        return ToggleResult.ON;
    }

    public SendResult send(Player speaker, String rawMessage) {
        return sendPlot(speaker, rawMessage);
    }

    public SendResult sendActive(Player speaker, String rawMessage) {
        if (speaker == null) return SendResult.NEED_MEMBER;
        return switch (activeChannel(speaker.getUniqueId())) {
            case ALLIANCE -> sendAlliance(speaker, rawMessage);
            case GROUP -> sendGroup(speaker, rawMessage);
            case PARTY -> sendParty(speaker, rawMessage);
            case STAFF -> sendStaff(speaker, rawMessage);
            case PLOT, NONE -> sendPlot(speaker, rawMessage);
        };
    }

    public SendResult sendPlot(Player speaker, String rawMessage) {
        if (speaker == null) return SendResult.NEED_MEMBER;
        String message = sanitizeChat(speaker, clip(rawMessage));
        if (message.isEmpty()) return SendResult.EMPTY;

        Plot plot = resolvePlot(speaker);
        if (plot == null) return SendResult.NEED_MEMBER;
        if (!isFrequencyMember(plot, speaker.getUniqueId())) {
            tunedPlotByPlayer.remove(speaker.getUniqueId());
            if (activeChannel(speaker.getUniqueId()) == Channel.PLOT) {
                channelByPlayer.remove(speaker.getUniqueId());
            }
            return SendResult.NOT_MEMBER;
        }

        String line = format(speaker, plot, message);
        SendResult result = broadcast(speaker, line, frequencyMemberIds(plot),
                "plot_chat_no_listeners", "&eNobody else is online on this Frequency.");
        relay("PLOT", plotLabel(plot), speaker, frequencyMemberIds(plot), message);
        return result;
    }

    public SendResult sendAlliance(Player speaker, String rawMessage) {
        if (!isAllianceChatEnabled()) return SendResult.DISABLED;
        if (speaker == null) return SendResult.NEED_MEMBER;
        String message = sanitizeChat(speaker, clip(rawMessage));
        if (message.isEmpty()) return SendResult.EMPTY;
        Alliance alliance = resolveAlliance(speaker);
        if (alliance == null) {
            if (activeChannel(speaker.getUniqueId()) == Channel.ALLIANCE) {
                setChannel(speaker.getUniqueId(), Channel.NONE);
            }
            return SendResult.NEED_MEMBER;
        }
        if (!alliance.isMember(speaker.getUniqueId())) {
            setChannel(speaker.getUniqueId(), Channel.NONE);
            return SendResult.NOT_MEMBER;
        }
        String line = formatAlliance(speaker, alliance, message);
        SendResult result = broadcast(speaker, line, alliance.getMemberIds(),
                "alliance_chat_no_listeners", "&eNobody else in your alliance is online.");
        relay("ALLIANCE", allianceLabel(alliance), speaker, alliance.getMemberIds(), message);
        return result;
    }

    public SendResult sendGroup(Player speaker, String rawMessage) {
        if (!isGroupChatEnabled()) return SendResult.DISABLED;
        if (speaker == null) return SendResult.NEED_MEMBER;
        String message = sanitizeChat(speaker, clip(rawMessage));
        if (message.isEmpty()) return SendResult.EMPTY;
        PlotGroup group = resolveGroup(speaker);
        if (group == null) {
            if (activeChannel(speaker.getUniqueId()) == Channel.GROUP) {
                setChannel(speaker.getUniqueId(), Channel.NONE);
            }
            return SendResult.NEED_MEMBER;
        }
        if (!group.isMember(speaker.getUniqueId())) {
            setChannel(speaker.getUniqueId(), Channel.NONE);
            return SendResult.NOT_MEMBER;
        }
        String line = formatGroup(speaker, group, message);
        SendResult result = broadcast(speaker, line, group.getMemberIds(),
                "group_chat_no_listeners", "&eNobody else in your group is online.");
        relay("GROUP", groupLabel(group), speaker, group.getMemberIds(), message);
        return result;
    }

    /** Party channel: every member of the sender's party (or arena party view). */
    public SendResult sendParty(Player speaker, String rawMessage) {
        if (!isPartyEnabled()) return SendResult.DISABLED;
        if (speaker == null) return SendResult.NEED_MEMBER;
        String message = sanitizeChat(speaker, clip(rawMessage));
        if (message.isEmpty()) return SendResult.EMPTY;
        PartyService.PartyView view = resolvePartyView(speaker);
        if (view == null || !view.memberIds().contains(speaker.getUniqueId())) {
            if (activeChannel(speaker.getUniqueId()) == Channel.PARTY) {
                setChannel(speaker.getUniqueId(), Channel.NONE);
            }
            return SendResult.NEED_MEMBER;
        }
        String line = formatParty(speaker, view.title(), message);
        SendResult result = broadcast(speaker, line, view.memberIds(),
                "party_chat_no_listeners", "&eNobody else in your party is online.");
        relay("PARTY", view.title(), speaker, view.memberIds(), message);
        return result;
    }

    private String formatParty(Player speaker, String label, String message) {
        String template = translate(speaker, "party_chat_format",
                "&8[&d{PARTY}&8] &f{PLAYER}&7: &f{MESSAGE}");
        return ChatColor.translateAlternateColorCodes('&', PlayerText.fill(template, Vars.of(
                "PARTY", label == null ? translate(speaker, "party_label", "Party") : label,
                "PLAYER", speaker.getName(),
                "MESSAGE", message)));
    }

    private PartyService.PartyView resolvePartyView(Player speaker) {
        if (speaker == null || plugin.parties() == null) return null;
        return plugin.parties().viewFor(speaker);
    }

    public SendResult sendStaff(Player speaker, String rawMessage) {
        if (!isStaffChatEnabled()) return SendResult.DISABLED;
        if (speaker == null) return SendResult.DENIED;
        if (!canStaffChat(speaker)) {
            if (activeChannel(speaker.getUniqueId()) == Channel.STAFF) {
                setChannel(speaker.getUniqueId(), Channel.NONE);
            }
            return SendResult.DENIED;
        }
        String message = sanitizeChat(speaker, clip(rawMessage));
        if (message.isEmpty()) return SendResult.EMPTY;
        String line = formatStaff(speaker, message);
        Set<UUID> staff = new HashSet<>();
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (canStaffChat(online)) staff.add(online.getUniqueId());
        }
        SendResult result = broadcast(speaker, line, staff,
                "staff_chat_no_listeners", "&eNo other staff are online.");
        relay("STAFF", "Staff", speaker, null, message);
        return result;
    }

    public RenameResult renameAlliance(Player player, String rawTitle) {
        Alliance alliance = resolveAlliance(player);
        if (alliance == null || plugin.alliances() == null) return RenameResult.NEED;
        if (!alliance.isLeader(player.getUniqueId())) return RenameResult.DENIED;
        String title = sanitizeTitle(rawTitle);
        if (title.isEmpty()) return RenameResult.EMPTY;
        plugin.alliances().setChatTitle(alliance, title);
        return RenameResult.OK;
    }

    public RenameResult renameGroup(Player player, String rawTitle) {
        PlotGroup group = resolveGroup(player);
        if (group == null || plugin.groups() == null) return RenameResult.NEED;
        if (!player.getUniqueId().equals(group.getLeader())) return RenameResult.DENIED;
        String title = sanitizeTitle(rawTitle);
        if (title.isEmpty()) return RenameResult.EMPTY;
        plugin.groups().setChatTitle(group, title);
        return RenameResult.OK;
    }

    public boolean interceptPublicChat(Player speaker) {
        if (speaker == null) return false;
        Channel channel = activeChannel(speaker.getUniqueId());
        return switch (channel) {
            case PLOT -> isEnabled();
            case ALLIANCE -> {
                if (!isAllianceChatEnabled() || resolveAlliance(speaker) == null) {
                    setChannel(speaker.getUniqueId(), Channel.NONE);
                    yield false;
                }
                yield true;
            }
            case GROUP -> {
                if (!isGroupChatEnabled() || resolveGroup(speaker) == null) {
                    setChannel(speaker.getUniqueId(), Channel.NONE);
                    yield false;
                }
                yield true;
            }
            case PARTY -> {
                if (!isPartyEnabled() || resolvePartyView(speaker) == null) {
                    setChannel(speaker.getUniqueId(), Channel.NONE);
                    yield false;
                }
                yield true;
            }
            case STAFF -> {
                if (!isStaffChatEnabled() || !canStaffChat(speaker)) {
                    setChannel(speaker.getUniqueId(), Channel.NONE);
                    yield false;
                }
                yield true;
            }
            case NONE -> false;
        };
    }

    public boolean canStaffChat(Player player) {
        if (player == null) return false;
        if (Safe.get(() -> player.hasPermission(PERM_STAFF), false, "PlotChatService.staffPerm")) return true;
        return plugin.isAdmin(player);
    }

    public boolean canHearStaff(Player player) {
        return canStaffChat(player);
    }

    public Plot resolvePlot(Player speaker) {
        if (speaker == null || plugin.store() == null) return null;
        UUID bound = tunedPlotByPlayer.get(speaker.getUniqueId());
        if (bound != null) {
            for (Plot plot : plugin.store().getAllPlots()) {
                if (plot != null && bound.equals(plot.getPlotId())) return plot;
            }
            tunedPlotByPlayer.remove(speaker.getUniqueId());
        }
        Plot here = plugin.store().getPlotAt(speaker.getLocation());
        if (here != null && isFrequencyMember(here, speaker.getUniqueId())) return here;
        return null;
    }

    public Alliance resolveAlliance(Player speaker) {
        if (speaker == null || plugin.alliances() == null) return null;
        return plugin.alliances().getByPlayer(speaker.getUniqueId());
    }

    public PlotGroup resolveGroup(Player speaker) {
        if (speaker == null || plugin.groups() == null) return null;
        return plugin.groups().getGroupForPlayer(speaker.getUniqueId());
    }

    public String plotLabel(Plot plot) {
        if (plot == null) return "Plot";
        String name = plot.getPlotName();
        if (name == null || name.isBlank()) name = plot.getOwnerName();
        if (name == null || name.isBlank()) return "Plot";
        return stripMarkers(name);
    }

    public String allianceLabel(Alliance alliance) {
        if (alliance == null) return "Alliance";
        String title = alliance.getChatTitle();
        if (title == null || title.isBlank()) title = alliance.getName();
        if (title == null || title.isBlank()) return "Alliance";
        return stripMarkers(title);
    }

    public String groupLabel(PlotGroup group) {
        if (group == null) return "Group";
        String title = group.getChatTitle();
        if (title == null || title.isBlank()) title = group.getName();
        if (title == null || title.isBlank()) return "Group";
        return stripMarkers(title);
    }

    public String format(Player speaker, Plot plot, String message) {
        String template = translate(speaker, "plot_chat_format",
                "&8[&b{PLOT}&8] &f{PLAYER}&7: &f{MESSAGE}");
        return ChatColor.translateAlternateColorCodes('&', PlayerText.fill(template, Vars.of(
                "PLOT", plotLabel(plot),
                "PLAYER", speaker.getName(),
                "MESSAGE", message)));
    }

    public String formatAlliance(Player speaker, Alliance alliance, String message) {
        String template = translate(speaker, "alliance_chat_format",
                "&8[&d{ALLIANCE}&8] &f{PLAYER}&7: &f{MESSAGE}");
        return ChatColor.translateAlternateColorCodes('&', PlayerText.fill(template, Vars.of(
                "ALLIANCE", allianceLabel(alliance),
                "PLAYER", speaker.getName(),
                "MESSAGE", message)));
    }

    public String formatGroup(Player speaker, PlotGroup group, String message) {
        String template = translate(speaker, "group_chat_format",
                "&8[&a{GROUP}&8] &f{PLAYER}&7: &f{MESSAGE}");
        return ChatColor.translateAlternateColorCodes('&', PlayerText.fill(template, Vars.of(
                "GROUP", groupLabel(group),
                "PLAYER", speaker.getName(),
                "MESSAGE", message)));
    }

    public String formatStaff(Player speaker, String message) {
        String template = translate(speaker, "staff_chat_format",
                "&8[&cStaff&8] &f{PLAYER}&7: &f{MESSAGE}");
        return ChatColor.translateAlternateColorCodes('&', PlayerText.fill(template, Vars.of(
                "PLAYER", speaker.getName(),
                "MESSAGE", message)));
    }

    /**
     * Format a network-relayed message using the local viewer's templates.
     * Channel is ALLIANCE / GROUP / STAFF; {@code label} is the origin-side
     * alliance/group/staff label carried in the event.
     */
    public String formatRelayed(String channel, String label, String senderName, String message, Player viewer) {
        String template = switch (channel == null ? "" : channel.toUpperCase(Locale.ROOT)) {
            case "ALLIANCE" -> translate(viewer, "alliance_chat_format",
                    "&8[&d{ALLIANCE}&8] &f{PLAYER}&7: &f{MESSAGE}");
            case "GROUP" -> translate(viewer, "group_chat_format",
                    "&8[&a{GROUP}&8] &f{PLAYER}&7: &f{MESSAGE}");
            case "PLOT" -> translate(viewer, "plot_chat_format",
                    "&8[&b{PLOT}&8] &f{PLAYER}&7: &f{MESSAGE}");
            case "PARTY" -> translate(viewer, "party_chat_format",
                    "&8[&d{PARTY}&8] &f{PLAYER}&7: &f{MESSAGE}");
            default -> translate(viewer, "staff_chat_format",
                    "&8[&cStaff&8] &f{PLAYER}&7: &f{MESSAGE}");
        };
        String token = switch (channel == null ? "" : channel.toUpperCase(Locale.ROOT)) {
            case "ALLIANCE" -> "{ALLIANCE}";
            case "GROUP" -> "{GROUP}";
            case "PLOT" -> "{PLOT}";
            case "PARTY" -> "{PARTY}";
            default -> "{STAFF}";
        };
        String filled = PlayerText.fill(template, Vars.of(
                token.substring(1, token.length() - 1),
                        (label == null ? channel : label).replace("§", ""),
                "PLAYER", (senderName == null ? "?" : senderName).replace("§", ""),
                "MESSAGE", (message == null ? "" : message).replace("§", "")));
        if (!filled.contains("{ALLIANCE}") && !filled.contains("{GROUP}") && !filled.contains("{STAFF}")
                && !filled.contains("{PLOT}") && !filled.contains("{PARTY}")
                && !channel.equalsIgnoreCase("STAFF")) {
            // Template didn't carry a label token — prepend the channel label plainly.
            filled = "&8[&b" + (label == null ? channel : label) + "&8] " + filled;
        }
        return ChatColor.translateAlternateColorCodes('&', filled);
    }

    private void relay(String channel, String label, Player speaker, Set<UUID> members, String message) {
        Safe.run(() -> {
            if (plugin.networkChat() != null) {
                plugin.networkChat().relay(channel, label, speaker, members, message);
            }
        }, "PlotChatService.relay");
    }

    /**
     * Suppress the "nobody else is online" nag when the channel could still be
     * heard on another backend (networked + relay on).
     */
    private boolean relayMayHaveRemoteListeners(Player speaker) {
        try {
            return plugin.network() != null && plugin.network().isNetworked()
                    && plugin.getConfig().getBoolean("network.chat.relay_channels", true)
                    && plugin.networkChat() != null;
        } catch (Exception t) {
            return false;
        }
    }

    public static boolean isFrequencyMember(Plot plot, UUID playerId) {
        if (plot == null || playerId == null) return false;
        if (plot.isBanned(playerId)) return false;
        if (plot.isOwner(playerId)) return true;
        if (plot.isRentedBy(playerId)) return true;
        String role = plot.getRole(playerId);
        if (role == null) return false;
        String normalized = role.toLowerCase(Locale.ROOT);
        return !normalized.isBlank()
                && !"visitor".equals(normalized)
                && !"default".equals(normalized)
                && !"none".equals(normalized);
    }

    public static Set<UUID> frequencyMemberIds(Plot plot) {
        Set<UUID> ids = new HashSet<>();
        if (plot == null) return ids;
        if (plot.getOwner() != null) ids.add(plot.getOwner());
        if (plot.getPlayerRoles() != null) {
            for (Map.Entry<UUID, String> entry : plot.getPlayerRoles().entrySet()) {
                if (isFrequencyMember(plot, entry.getKey())) ids.add(entry.getKey());
            }
        }
        UUID renter = plot.getCurrentRenter();
        if (plot.isRentedBy(renter)) ids.add(renter);
        return ids;
    }

    private SendResult broadcast(Player speaker, String line, Set<UUID> members, String emptyKey, String emptyFallback) {
        int others = 0;
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (online == null || members == null || !members.contains(online.getUniqueId())) continue;
            Player target = online;
            plugin.runMain(target, () -> target.sendMessage(line));
            if (!target.getUniqueId().equals(speaker.getUniqueId())) others++;
        }
        if (others == 0 && !relayMayHaveRemoteListeners(speaker)) {
            plugin.runMain(speaker, () -> speaker.sendMessage(color(translate(speaker, emptyKey, emptyFallback))));
        }
        return others == 0 ? SendResult.NO_LISTENERS : SendResult.SENT;
    }

    private void setChannel(UUID playerId, Channel channel) {
        if (playerId == null) return;
        if (channel == null || channel == Channel.NONE) {
            channelByPlayer.remove(playerId);
            tunedPlotByPlayer.remove(playerId);
            return;
        }
        channelByPlayer.put(playerId, channel);
        if (channel != Channel.PLOT) tunedPlotByPlayer.remove(playerId);
    }

    /** Strip disallowed colour/format codes from a speaker's chat body (no extra cap; clip() owns length). */
    private String sanitizeChat(Player speaker, String message) {
        return Safe.get(() -> plugin.playerText() == null ? message
                        : plugin.playerText().sanitize(speaker, message, 0, PlayerText.Policy.CHAT).text(),
                message, "PlotChatService.sanitizeChat");
    }

    private String clip(String rawMessage) {
        String message = rawMessage == null ? "" : rawMessage.trim();
        if (message.isEmpty()) return "";
        int max = Math.max(16, plugin.getConfig().getInt("plot_chat.max_message_length", 256));
        return message.length() > max ? message.substring(0, max) : message;
    }

    public static String sanitizeTitle(String rawTitle) {
        if (rawTitle == null) return "";
        String title = strip(rawTitle).trim();
        if (title.length() > TITLE_MAX) title = title.substring(0, TITLE_MAX);
        return title;
    }

    private String translate(Player player, String key, String fallback) {
        String value = Safe.get(() -> plugin.codex() != null ? plugin.codex().tr(player, key, Vars.of()) : null,
                null, "PlotChatService.translate");
        if (value != null && !value.isBlank() && !value.equalsIgnoreCase(key)) return value;
        return fallback;
    }

    private String color(String text) {
        return ChatColor.translateAlternateColorCodes('&', text == null ? "" : text);
    }

    private static String strip(String text) {
        return ChatColor.stripColor(ChatColor.translateAlternateColorCodes('&', text == null ? "" : text));
    }

    /**
     * Drop raw {@code &}-code markers but keep {@code §} sequences. PlayerText only
     * emits {@code §} codes for permission-gated codes, so keeping them displays
     * permitted colors while preventing an {@code &} marker being re-translated
     * into a color at display time.
     */
    private static final java.util.regex.Pattern AMP_CODES =
            java.util.regex.Pattern.compile("(?i)&[0-9A-FK-ORX]");

    private static String stripMarkers(String text) {
        return text == null ? "" : AMP_CODES.matcher(text).replaceAll("");
    }

    /**
     * Color-preserving variant of {@link #sanitizeTitle(String)} for callers whose
     * input was already permission-gated by {@code PlayerText} — {@code §} codes
     * survive, {@code &} markers do not, and the cap counts visible characters.
     */
    public static String sanitizeTitleColored(String rawTitle) {
        if (rawTitle == null) return "";
        String title = stripMarkers(rawTitle).trim();
        return PlayerText.visibleLength(title) > TITLE_MAX
                ? PlayerText.truncateVisible(title, TITLE_MAX).trim() : title;
    }

    public enum Channel { NONE, PLOT, ALLIANCE, GROUP, STAFF, PARTY }

    public enum ToggleResult { ON, OFF, SWITCHED, NEED_MEMBER, DENIED, DISABLED }

    public enum SendResult { SENT, NO_LISTENERS, NEED_MEMBER, NOT_MEMBER, EMPTY, DENIED, DISABLED }

    public enum RenameResult { OK, DENIED, NEED, EMPTY }
}
