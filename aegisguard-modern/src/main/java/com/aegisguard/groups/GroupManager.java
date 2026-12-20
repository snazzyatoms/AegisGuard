package com.aegisguard.groups;

import com.aegisguard.util.Log;
import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.util.Safe;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public class GroupManager {

    private final AegisGuard plugin;
    private final Log log;
    private final File file;
    private volatile Map<UUID, PlotGroup> groupsById = new ConcurrentHashMap<>();
    private volatile Map<UUID, UUID> playerToGroup = new ConcurrentHashMap<>();
    private final Object ioLock = new Object();
    private volatile boolean dirty;
    /**
     * Bumped by {@link #saveAsync()} — the funnel every mutation passes
     * through — so {@link #load()} can tell the live state changed while it
     * was parsing and refuse to publish a stale snapshot over it.
     */
    private final AtomicLong mutationStamp = new AtomicLong();
    private volatile boolean storageReady;
    private volatile boolean storageWriteWarningLogged;

    public GroupManager(AegisGuard plugin) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "Groups");
        this.file = new File(plugin.getDataFolder(), "groups.yml");
    }

    /**
     * Boot-time load. Refuses to run while unsaved changes exist so a stray
     * caller can't roll groups back to the last save — reload paths must go
     * through {@link #reloadPreservingChanges()}, which saves first.
     * <p>
     * The maps are rebuilt into local tables and swapped in atomically, so
     * readers never observe an empty map mid-load.
     */
    public void load() {
        synchronized (ioLock) {
            if (dirty) {
                log.warn("log_groups_reload_dirty",
                        "Group reload refused: unsaved changes exist. Save first via reloadPreservingChanges() instead of dropping data.");
                return;
            }
            if (!prepareStorageFile()) return;

            long stampAtStart = mutationStamp.get();
            FileConfiguration data = YamlConfiguration.loadConfiguration(file);
            Map<UUID, PlotGroup> loadedGroups = new ConcurrentHashMap<>();
            Map<UUID, UUID> loadedPlayers = new ConcurrentHashMap<>();
            ConfigurationSection groupsSec = data.getConfigurationSection("groups");
            if (groupsSec != null) {
                for (String key : groupsSec.getKeys(false)) {
                    try {
                        UUID groupId = UUID.fromString(key);
                        ConfigurationSection sec = groupsSec.getConfigurationSection(key);
                        if (sec == null) continue;

                        String name = sec.getString("name", "Group");
                        UUID leader = UUID.fromString(sec.getString("leader"));
                        long createdAt = sec.getLong("created-at", System.currentTimeMillis());
                        UUID linkedPlotId = null;
                        String linkedPlotRaw = sec.getString("linked-plot");
                        if (linkedPlotRaw != null && !linkedPlotRaw.isBlank()) {
                            linkedPlotId = UUID.fromString(linkedPlotRaw);
                        }

                        PlotGroup group = new PlotGroup(
                                groupId,
                                name,
                                leader,
                                createdAt,
                                sec.getDouble("treasury-balance", 0.0D),
                                linkedPlotId,
                                sec.getBoolean("starter-claim.used", false),
                                sec.getLong("starter-claim.claimed-at", 0L),
                                sec.getLong("starter-claim.removal-lock-until", 0L)
                        );
                        group.setChatTitle(sec.getString("chat-title"));

                        ConfigurationSection membersSec = sec.getConfigurationSection("members");
                        if (membersSec != null) {
                            for (String memberKey : membersSec.getKeys(false)) {
                                try {
                                    UUID memberId = UUID.fromString(memberKey);
                                    long joinedAt = membersSec.getLong(memberKey, createdAt);
                                    group.addMember(memberId, joinedAt);
                                    loadedPlayers.put(memberId, groupId);
                                } catch (IllegalArgumentException ignored) {}
                            }
                        }

                        if (!group.isMember(leader)) {
                            group.addMember(leader, createdAt);
                            loadedPlayers.put(leader, groupId);
                        }

                        ConfigurationSection invitesSec = sec.getConfigurationSection("invites");
                        if (invitesSec != null) {
                            for (String inviteKey : invitesSec.getKeys(false)) {
                                try {
                                    group.addInvite(UUID.fromString(inviteKey), invitesSec.getLong(inviteKey, System.currentTimeMillis()));
                                } catch (IllegalArgumentException ignored) {}
                            }
                        }

                        ConfigurationSection contribSec = sec.getConfigurationSection("contributions");
                        if (contribSec != null) {
                            for (String contribKey : contribSec.getKeys(false)) {
                                try {
                                    group.addContribution(UUID.fromString(contribKey), contribSec.getDouble(contribKey, 0.0D));
                                } catch (IllegalArgumentException ignored) {}
                            }
                        }
                        // A balance saved before the ledger existed is real money.
                        // Name it to the leader so a later refund cannot drop it.
                        group.attributeLegacyTreasuryGap();

                        loadedGroups.put(groupId, group);
                    } catch (Exception ex) {
                        log.warn("log_groups_load_failed", "Failed to load group {KEY}: {ERROR}", ex, "KEY", key);
                    }
                }
            }

            // A mutation that landed while parsing already marked the live
            // state dirty and queued a save; publishing the freshly-parsed
            // snapshot over it would roll that change back, so keep the live
            // maps and let the queued save persist them.
            if (dirty || mutationStamp.get() != stampAtStart) {
                dirty = true;
                log.warn("log_groups_reload_dirty",
                        "Group reload overlapped a live group mutation; kept in-memory state — the queued save persists it.");
                return;
            }
            groupsById = loadedGroups;
            playerToGroup = loadedPlayers;
            dirty = false;
        }
    }

    /**
     * Flush-then-load used by {@code /ag reload}. Performs file I/O — callers
     * must schedule it off the tick/region thread. If the save fails the load
     * refuses and the in-memory state is kept.
     */
    public void reloadPreservingChanges() {
        save();
        load();
        cleanupMissingPlotLinks();
    }

    private boolean prepareStorageFile() {
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                throw new IOException("Could not create plugin data directory " + parent);
            }
            if (!file.exists() && !file.createNewFile()) {
                throw new IOException("Could not create " + file);
            }
            if (!file.isFile() || !file.canRead()) {
                throw new IOException(file + " is not a readable file");
            }
            storageReady = true;
            storageWriteWarningLogged = false;
            return true;
        } catch (IOException error) {
            storageReady = false;
            log.severe("log_groups_prepare_failed", "Could not prepare groups.yml; existing in-memory group state was retained and will not be replaced by an empty load: {ERROR}", error);
            return false;
        }
    }

    public void save() {
        synchronized (ioLock) {
            if (!storageReady) {
                if (!storageWriteWarningLogged) {
                    storageWriteWarningLogged = true;
                    log.severe("log_groups_save_refused", "Refusing to save groups.yml because group storage did not initialize successfully. Repair the data directory or file permissions first.");
                }
                return;
            }
            FileConfiguration data = new YamlConfiguration();
            for (PlotGroup group : groupsById.values()) {
                String path = "groups." + group.getId();
                data.set(path + ".name", group.getName());
                if (group.getChatTitle() != null && !group.getChatTitle().isBlank()) {
                    data.set(path + ".chat-title", group.getChatTitle());
                }
                data.set(path + ".leader", group.getLeader().toString());
                data.set(path + ".created-at", group.getCreatedAt());
                data.set(path + ".treasury-balance", group.getTreasuryBalance());
                data.set(path + ".linked-plot", group.getLinkedPlotId() == null ? null : group.getLinkedPlotId().toString());
                data.set(path + ".starter-claim.used", group.isStarterClaimUsed());
                data.set(path + ".starter-claim.claimed-at", group.getStarterClaimedAt());
                data.set(path + ".starter-claim.removal-lock-until", group.getStarterRemovalLockUntil());

                for (Map.Entry<UUID, Long> member : group.getMembers().entrySet()) {
                    if (member.getKey() != null) {
                        data.set(path + ".members." + member.getKey(), member.getValue());
                    }
                }

                for (Map.Entry<UUID, Long> invite : group.getPendingInvites().entrySet()) {
                    if (invite.getKey() != null) {
                        data.set(path + ".invites." + invite.getKey(), invite.getValue());
                    }
                }

                for (Map.Entry<UUID, Double> share : group.copyContributions().entrySet()) {
                    data.set(path + ".contributions." + share.getKey(), share.getValue());
                }
            }

            Safe.run(() -> {
                if (plugin.networkSocial() != null) {
                    for (PlotGroup group : groupsById.values()) {
                        plugin.networkSocial().pushGroup(group);
                    }
                }
            }, "GroupManager.syncPush");

            try {
                data.save(file);
                dirty = false;
            } catch (IOException ex) {
                log.severe("log_groups_save_failed", "Failed to save groups.yml. Group changes remain dirty and will be retried: {ERROR}", ex);
            }
        }
    }

    public boolean isDirty() {
        return dirty;
    }

    public void setDirty(boolean dirty) {
        this.dirty = dirty;
    }

    public void saveAsync() {
        mutationStamp.incrementAndGet();
        dirty = true;
        plugin.runGlobalAsync(this::save);
    }

    public PlotGroup getGroup(UUID groupId) {
        return groupId == null ? null : groupsById.get(groupId);
    }

    public PlotGroup getGroupForPlayer(UUID playerId) {
        if (playerId == null) return null;
        UUID groupId = playerToGroup.get(playerId);
        return groupId == null ? null : groupsById.get(groupId);
    }

    public PlotGroup getGroupByName(String name) {
        if (name == null || name.isBlank()) return null;
        String needle = normalizeName(name);
        for (PlotGroup group : groupsById.values()) {
            if (needle.equals(normalizeName(group.getName()))) {
                return group;
            }
        }
        return null;
    }

    public Collection<PlotGroup> getAllGroups() {
        return groupsById.values();
    }

    public Collection<PlotGroup> groups() {
        return getAllGroups();
    }

    /**
     * Network (BungeeCord) merge: the shared roster is authoritative when
     * networking is enabled. Creates unknown groups, replaces the member list
     * with the network roster, and adopts network meta so every backend
     * resolves the same channel.
     */
    public void mergeNetworkGroup(UUID id, String name, UUID leader, String chatTitle,
                                  long createdAt, java.util.Set<UUID> members) {
        if (id == null) return;
        boolean changed = false;
        PlotGroup group = groupsById.get(id);
        if (group == null) {
            group = new PlotGroup(id, name == null ? "Group" : name,
                    leader, createdAt <= 0 ? System.currentTimeMillis() : createdAt);
            groupsById.put(id, group);
            changed = true;
        }
        if (name != null && !name.isBlank()) group.setName(name);
        if (chatTitle != null) group.setChatTitle(chatTitle);
        if (leader != null) group.setLeader(leader);

        for (UUID existing : new java.util.ArrayList<>(group.getMembers().keySet())) {
            if (members == null || !members.contains(existing)) {
                group.removeMember(existing);
                playerToGroup.remove(existing);
                changed = true;
            }
        }
        if (members != null) {
            for (UUID member : members) {
                if (member == null) continue;
                if (!group.isMember(member)) {
                    group.addMember(member, createdAt);
                    changed = true;
                }
                playerToGroup.put(member, id);
            }
        }
        if (leader != null) {
            if (!group.isMember(leader)) {
                group.addMember(leader, group.getCreatedAt());
                changed = true;
            }
            playerToGroup.put(leader, id);
        }
        // One persist for the whole roster merge — a saveAsync per member
        // would schedule N full groups.yml rewrites plus network pushes.
        if (changed) saveAsync();
    }

    public boolean isInGroup(UUID playerId) {
        return getGroupForPlayer(playerId) != null;
    }

    public PlotGroup createGroup(UUID leader, String name) {
        if (leader == null || name == null || name.isBlank()) return null;
        if (isInGroup(leader) || getGroupByName(name) != null) return null;

        long now = System.currentTimeMillis();
        PlotGroup group = new PlotGroup(UUID.randomUUID(), name.trim(), leader, now);
        group.addMember(leader, now);
        groupsById.put(group.getId(), group);
        playerToGroup.put(leader, group.getId());
        saveAsync();
        return group;
    }

    public boolean invitePlayer(PlotGroup group, UUID target) {
        if (group == null || target == null || group.isMember(target)) return false;
        group.addInvite(target, System.currentTimeMillis());
        saveAsync();
        return true;
    }

    public boolean acceptInvite(PlotGroup group, UUID playerId) {
        if (group == null || playerId == null || !group.hasInvite(playerId) || isInGroup(playerId)) return false;
        group.removeInvite(playerId);
        group.addMember(playerId, System.currentTimeMillis());
        playerToGroup.put(playerId, group.getId());
        applyGroupPlotRole(group, playerId, true);
        saveAsync();
        return true;
    }

    public boolean leaveGroup(PlotGroup group, UUID playerId) {
        if (group == null || playerId == null || !group.isMember(playerId)) return false;
        if (Objects.equals(group.getLeader(), playerId)) return false;
        group.removeMember(playerId);
        playerToGroup.remove(playerId);
        applyGroupPlotRole(group, playerId, false);
        cleanupIfEmpty(group);
        saveAsync();
        return true;
    }

    public boolean kickMember(PlotGroup group, UUID target) {
        if (group == null || target == null || !group.isMember(target) || Objects.equals(group.getLeader(), target)) return false;
        group.removeMember(target);
        playerToGroup.remove(target);
        applyGroupPlotRole(group, target, false);
        cleanupIfEmpty(group);
        saveAsync();
        return true;
    }

    /**
     * Keeps the role a member was auto-granted on group plots in step with their
     * membership: joining grants "trusted" on every plot the group owns, leaving
     * strips it again. Only the group-granted "trusted" role is removed — a
     * deliberate elevation (co_owner, steward, ...) by the plot owner survives.
     */
    private void applyGroupPlotRole(PlotGroup group, UUID memberId, boolean grant) {
        if (group == null || group.getId() == null || memberId == null || plugin.store() == null) return;
        for (com.aegisguard.data.Plot plot : plugin.store().getAllPlots()) {
            if (plot == null || !group.getId().equals(plot.getGroupId()) || plot.isOwner(memberId)) continue;
            if (grant) {
                if (plot.getRole(memberId) == null) plot.setRole(memberId, "trusted");
            } else if ("trusted".equalsIgnoreCase(plot.getRole(memberId))) {
                plot.removeRole(memberId, true);
            }
            plugin.store().savePlot(plot);
        }
    }

    public void disbandGroup(PlotGroup group) {
        if (group == null) return;
        groupsById.remove(group.getId());
        for (UUID member : new ArrayList<>(group.getMemberIds())) {
            playerToGroup.remove(member);
            if (!Objects.equals(group.getLeader(), member)) {
                applyGroupPlotRole(group, member, false);
            }
        }
        Safe.run(() -> {
            if (plugin.networkSocial() != null) {
                plugin.networkSocial().deleteGroup(group.getId());
            }
        }, "GroupManager.deleteGroup");
        saveAsync();
    }

    /** Remove a mirrored group when the network reports it deleted — no re-push. */
    public void dropNetworkGroup(UUID groupId) {
        PlotGroup group = groupsById.remove(groupId);
        if (group == null) return;
        for (UUID member : new ArrayList<>(group.getMemberIds())) {
            playerToGroup.remove(member);
            if (!Objects.equals(group.getLeader(), member)) {
                applyGroupPlotRole(group, member, false);
            }
        }
        saveAsync();
    }

    public void cleanupMissingPlotLinks() {
        // Only heal against a confirmed-complete plot index — a store whose
        // load failed part-way would make every link look stale (#199).
        if (plugin.store() == null || !plugin.store().isPlotIndexComplete()) return;
        for (PlotGroup group : groupsById.values()) {
            UUID plotId = group.getLinkedPlotId();
            if (plotId == null) continue;
            if (plugin.store().getPlotById(plotId) == null) {
                group.setLinkedPlotId(null);
                saveAsync();
            }
        }
    }

    public int getEligibleStarterMemberCount(PlotGroup group) {
        if (group == null) return 0;
        long now = System.currentTimeMillis();
        long minAgeMillis = Math.max(0L, plugin.getConfig().getLong("group_plots.starter.member_age_minutes", 30L)) * 60_000L;
        int count = 0;
        for (Map.Entry<UUID, Long> entry : group.getMembers().entrySet()) {
            if (entry.getKey() == null) continue;
            if (now - entry.getValue() >= minAgeMillis) {
                count++;
            }
        }
        return count;
    }

    public int getStarterMaxFreeMembers() {
        return Math.max(1, plugin.getConfig().getInt("group_plots.max_members_for_free_bonus", 5));
    }

    public int getStarterMaxArea(PlotGroup group) {
        int eligible = getEligibleStarterMemberCount(group);
        int baseArea = Math.max(1, plugin.getConfig().getInt("group_plots.starter.base_area", 625));
        int bonusPerMember = Math.max(0, plugin.getConfig().getInt("group_plots.starter.area_per_member", 225));
        int maxArea = Math.max(baseArea, plugin.getConfig().getInt("group_plots.starter.max_area", 2500));
        if (eligible <= 0) return baseArea;
        int effective = Math.min(eligible, getStarterMaxFreeMembers());
        return Math.min(maxArea, baseArea + Math.max(0, effective - 1) * bonusPerMember);
    }

    public boolean qualifiesForFreeStarterClaim(PlotGroup group, int area) {
        if (group == null || area <= 0 || group.isStarterClaimUsed()) return false;
        int minMembers = Math.max(1, plugin.getConfig().getInt("group_plots.min_members_to_claim", 2));
        int eligible = getEligibleStarterMemberCount(group);
        if (eligible < minMembers) return false;
        if (eligible > getStarterMaxFreeMembers()) return false;
        return area <= getStarterMaxArea(group);
    }

    public void markStarterClaimUsed(PlotGroup group) {
        if (group == null) return;
        long now = System.currentTimeMillis();
        group.setStarterClaimUsed(true);
        group.setStarterClaimedAt(now);
        long lockMinutes = Math.max(0L, plugin.getConfig().getLong("group_plots.starter.removal_lock_minutes", 120L));
        group.setStarterRemovalLockUntil(now + (lockMinutes * 60_000L));
        saveAsync();
    }

    public boolean canRemoveMemberNow(PlotGroup group) {
        return group == null || !group.isStarterRemovalLocked(System.currentTimeMillis());
    }

    public String describeStarterLockRemaining(PlotGroup group) {
        if (group == null) return "0";
        long remaining = Math.max(0L, group.getStarterRemovalLockUntil() - System.currentTimeMillis());
        long minutes = Math.max(1L, (long) Math.ceil(remaining / 60_000.0D));
        return String.valueOf(minutes);
    }

    public void attachPlot(PlotGroup group, Plot plot) {
        if (group == null || plot == null) return;
        group.setLinkedPlotId(plot.getPlotId());
        saveAsync();
    }

    /**
     * Clear a group's link when its plot was deleted. Only clears when the
     * stored link is exactly {@code plotId}, so deleting a merged-away plot
     * never severs the survivor's link (#199). In-memory only plus async save
     * — safe on any thread {@link com.aegisguard.territory.PlotDeletionService}
     * runs on.
     */
    public void detachPlot(UUID groupId, UUID plotId) {
        if (groupId == null || plotId == null) return;
        PlotGroup group = groupsById.get(groupId);
        if (group == null || !plotId.equals(group.getLinkedPlotId())) return;
        group.setLinkedPlotId(null);
        saveAsync();
    }

    public String getMemberName(UUID uuid) {
        if (uuid == null) return "Unknown";
        OfflinePlayer offline = Bukkit.getOfflinePlayer(uuid);
        String name = offline.getName();
        return name == null || name.isBlank() ? uuid.toString() : name;
    }

    public List<String> getSortedMemberNames(PlotGroup group) {
        if (group == null) return List.of();
        List<String> names = new ArrayList<>();
        for (UUID memberId : group.getMemberIds()) {
            names.add(getMemberName(memberId));
        }
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return names;
    }

    public double getRequiredClaimCost(int area) {
        if (area <= 0) return 0.0D;
        double perBlock = Math.max(0.0D, plugin.getConfig().getDouble("group_plots.economy.cost_per_block", 1.0D));
        return area * perBlock;
    }

    public void setChatTitle(PlotGroup group, String title) {
        if (group == null) return;
        group.setChatTitle(title);
        saveAsync();
    }

    public String setChatTitle(UUID leaderId, String title) {
        PlotGroup group = getGroupForPlayer(leaderId);
        if (group == null) return "group_chat_not_member";
        if (leaderId == null || !leaderId.equals(group.getLeader())) return "group_chat_rename_denied";
        // The command path already permission-gated codes via PlayerText — keep
        // permitted § colors, drop raw & markers, cap on visible length.
        String cleaned = com.aegisguard.chat.PlotChatService.sanitizeTitleColored(title);
        if (cleaned.isBlank()) return "group_chat_rename_usage";
        group.setChatTitle(cleaned);
        saveAsync();
        return null;
    }

    public String normalizeName(String input) {
        return input == null ? "" : input.trim().toLowerCase(Locale.ROOT);
    }

    private void cleanupIfEmpty(PlotGroup group) {
        if (group != null && group.size() <= 0) {
            groupsById.remove(group.getId());
        }
    }
}
