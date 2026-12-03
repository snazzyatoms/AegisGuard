package com.aegisguard.beacon;

import com.aegisguard.util.Vars;
import com.aegisguard.AegisGuard;
import com.aegisguard.arena.ArenaRun;
import com.aegisguard.config.Modules;
import com.aegisguard.data.Plot;
import com.aegisguard.notify.PlayerNotificationSettings;
import com.aegisguard.travel.SafeTravelResult;
import com.aegisguard.travel.SafeTravelService;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class BeaconService {

    private final AegisGuard plugin;
    private final BeaconStore store;
    private final BeaconCharges charges;
    private final Map<UUID, Long> lastPromptAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastUseAt = new ConcurrentHashMap<>();
    private final Map<UUID, PendingRename> pendingRename = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastPadGiveAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastCreateAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastSparkleAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastBindHintAt = new ConcurrentHashMap<>();
    private final Set<UUID> tripLocks = ConcurrentHashMap.newKeySet();

    public BeaconService(AegisGuard plugin) {
        this.plugin = plugin;
        this.store = new BeaconStore(plugin);
        this.charges = new BeaconCharges(plugin);
    }

    public BeaconStore store() { return store; }
    public BeaconCharges charges() { return charges; }

    public boolean isEnabled() {
        try {
            return plugin.modules().on(Modules.Id.TELEPORT_BEACONS);
        } catch (Throwable ignored) {
            return plugin.getConfig().getBoolean("teleport_beacons.enabled", true);
        }
    }

    public void load() { store.load(); }
    public void save() { store.save(); }
    public boolean isDirty() { return store.isDirty(); }

    public int maxFor(Plot plot) {
        if (plot != null && plot.isServerZone()) {
            return Math.max(1, plugin.getConfig().getInt("teleport_beacons.max_per_server_zone", 8));
        }
        return Math.max(1, plugin.getConfig().getInt("teleport_beacons.max_per_plot", 3));
    }

    public double standRadius() {
        return Math.max(1.0D, plugin.getConfig().getDouble("teleport_beacons.stand_radius", 1.6D));
    }

    public boolean isPadMaterial(Material material) {
        if (material == null || !material.isBlock()) return false;
        List<String> allowed = plugin.getConfig().getStringList("teleport_beacons.pad_materials");
        if (allowed == null || allowed.isEmpty()) {
            return material == Material.LODESTONE
                    || material == Material.END_PORTAL_FRAME
                    || material == Material.BEACON
                    || material == Material.CRYING_OBSIDIAN
                    || material == Material.SEA_LANTERN
                    || material == Material.GOLD_BLOCK;
        }
        String name = material.name();
        for (String raw : allowed) {
            if (raw != null && name.equalsIgnoreCase(raw.trim())) return true;
        }
        return false;
    }

    public Material starterPadMaterial() {
        Material mat = Material.matchMaterial(plugin.getConfig().getString("teleport_beacons.starter_pad_material", "LODESTONE"));
        if (mat == null || !mat.isItem() || !isPadMaterial(mat)) return Material.LODESTONE;
        return mat;
    }

    /**
     * Hands the player placeable pad blocks. They can also use any allowed pad
     * they already have — this is just a convenient starter kit.
     */
    public boolean giveStarterPads(Player player) {
        if (player == null || !isEnabled()) return false;
        if (!plugin.getConfig().getBoolean("teleport_beacons.give_starter_pads", true)) {
            send(player, "beacon_give_disabled", "&cStarter pads are disabled on this server.");
            return false;
        }
        Plot plot = plugin.store().getPlotAt(player.getLocation());
        if (plot == null || !plot.canManage(player, plugin)) {
            send(player, "beacon_give_need_plot", "&cStand in a claim you manage to get starter pads.");
            if (plugin.effects() != null) plugin.effects().playError(player);
            return false;
        }
        int cooldown = Math.max(0, plugin.getConfig().getInt("teleport_beacons.give_cooldown_seconds", 120));
        if (cooldown > 0) {
            Long last = lastPadGiveAt.get(player.getUniqueId());
            if (last != null) {
                long wait = (cooldown * 1000L) - (System.currentTimeMillis() - last);
                if (wait > 0) {
                    send(player, "beacon_give_cooldown",
                            "&eYou can request more pads in &f{SECONDS}&e second(s).",
                            Vars.of("SECONDS", String.valueOf(Math.max(1L, wait / 1000L))));
                    return false;
                }
            }
        }
        int remaining = Math.max(0, maxFor(plot) - store.forPlot(plot.getPlotId()).size());
        if (remaining <= 0) {
            send(player, "beacon_at_cap", "&cThis plot already has the maximum number of beacons.");
            return false;
        }
        int amount = Math.max(1, plugin.getConfig().getInt("teleport_beacons.starter_pad_amount", 2));
        amount = Math.min(amount, remaining);
        Material mat = starterPadMaterial();
        ItemStack stack = new ItemStack(mat, amount);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            String name = "&bAegis Beacon Pad";
            List<String> lore = List.of("&7Place this on your claim,", "&7then sneak-right-click to bind.");
            try {
                if (plugin.gui() != null) {
                    name = plugin.gui().tr(player, "beacon_item_name", name);
                    lore = plugin.gui().trList(player, "beacon_item_lore", lore);
                }
            } catch (Throwable ignored) {}
            meta.setDisplayName(org.bukkit.ChatColor.translateAlternateColorCodes('&', name));
            List<String> colored = new ArrayList<>();
            for (String line : lore) colored.add(org.bukkit.ChatColor.translateAlternateColorCodes('&', line));
            meta.setLore(colored);
            stack.setItemMeta(meta);
        }
        var leftover = player.getInventory().addItem(stack);
        leftover.values().forEach(drop -> player.getWorld().dropItemNaturally(player.getLocation(), drop));
        pruneIfLarge(lastPadGiveAt, cooldown * 1000L);
        lastPadGiveAt.put(player.getUniqueId(), System.currentTimeMillis());
        send(player, "beacon_give_ok",
                "&aReceived &f{COUNT}&a pad(s). Place them, then sneak-right-click to bind. Any allowed pad block also works.",
                Vars.of("COUNT", String.valueOf(amount)));
        if (plugin.effects() != null) plugin.effects().playConfirm(player);
        return true;
    }

    public TeleportBeacon getAt(Location loc) {
        if (loc == null) return null;
        return store.atBlock(loc.getWorld() == null ? null : loc.getWorld().getName(),
                loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
    }

    public TeleportBeacon nearest(Location loc) {
        if (loc == null) return null;
        TeleportBeacon best = null;
        double bestDist = standRadius();
        for (TeleportBeacon beacon : store.all()) {
            if (beacon != null && beacon.isNear(loc, bestDist)) {
                best = beacon;
                Location stand = beacon.toStandLocation();
                if (stand != null) bestDist = Math.min(bestDist, loc.distance(stand));
            }
        }
        return best;
    }

    public TeleportBeacon create(Player player, Plot plot, Block block) {
        if (player == null || plot == null || block == null) return null;
        // One beacon per block: if a pad is already bound here, never insert a second UUID.
        TeleportBeacon existing = getAt(block.getLocation());
        if (existing != null) return existing;
        if (store.forPlot(plot.getPlotId()).size() >= maxFor(plot)) return null;
        TeleportBeacon beacon = new TeleportBeacon(UUID.randomUUID());
        beacon.setPlotId(plot.getPlotId());
        beacon.setBlock(block.getLocation().add(0.5, 0, 0.5));
        beacon.setCoordinates(block.getX(), block.getY(), block.getZ(), player.getLocation().getYaw(), 0f);
        beacon.setPadMaterial(block.getType());
        beacon.setName(player.getName() + " Beacon");
        beacon.applyPreset(TeleportBeacon.Preset.PRIVATE);
        store.put(beacon);
        pruneIfLarge(lastCreateAt, createCooldownSeconds() * 1000L);
        lastCreateAt.put(player.getUniqueId(), System.currentTimeMillis());
        return beacon;
    }

    public boolean link(TeleportBeacon origin, UUID destId) {
        if (origin == null || destId == null || destId.equals(origin.getId())) return false;
        TeleportBeacon dest = store.get(destId);
        if (dest == null || !dest.isEnabled()) return false;
        // One directed link A->B: updates linked_id on A only; never clones A or B.
        origin.setLinkedBeaconId(destId);
        origin.setLinkedTarget(null); // pad/arena links are mutually exclusive
        store.put(origin);
        return true;
    }

    public enum LinkResult {
        LINKED_ONE_WAY,
        LINKED_BOTH,
        DEST_LINKED_ELSEWHERE,
        NO_DEST_PERMS
    }

    /**
     * Link a local pad to a pad owned by ANOTHER backend (cross-server hop).
     * Remote pads are read-only here, so the link is always one-way: only our
     * origin row's linked_id changes — the remote row is never written by us.
     * Only public+enabled remote pads may be linked (enforced again at hop
     * time by the destination backend's own permission checks).
     */
    public boolean linkRemote(Player player, TeleportBeacon origin,
                              com.aegisguard.network.NetworkStore.RemoteBeacon dest) {
        if (origin == null || dest == null || dest.beaconId() == null) return false;
        if (dest.beaconId().equals(origin.getId())) return false;
        if (!dest.enabled() || !dest.publicAccess()) return false;
        origin.setLinkedBeaconId(dest.beaconId());
        origin.setLinkedTarget(null);
        store.put(origin);
        return true;
    }

    /**
     * Arena gate link — the pad routes travelers into the arena system instead
     * of another pad. Target spec: {@code arena:hub} (local staging zone),
     * {@code arena:<id>} (local arena/dungeon), or
     * {@code rarena:<server>:<id|hub>} (cross-server hop).
     * One-way only; the destination side is the arena service, not a pad row.
     */
    public boolean linkToArena(Player player, TeleportBeacon origin, String target) {
        if (player == null || origin == null || target == null || target.isBlank()) return false;
        if (!canManage(player, origin)) return false;
        if (!arenaGatesEnabled()) return false;
        String spec = target.trim().toLowerCase(java.util.Locale.ROOT);
        if (!spec.startsWith("arena:") && !spec.startsWith("rarena:")) return false;
        origin.setLinkedBeaconId(null);
        origin.setLinkedTarget(spec);
        store.put(origin);
        return true;
    }

    private boolean arenaGatesEnabled() {
        return plugin.getConfig().getBoolean("teleport_beacons.arena_gates.enabled", true)
                && plugin.arena() != null;
    }

    /**
     * Links A->B, and when {@code bothWays} is set also tries B->A.
     * The reverse link is only applied when the player manages B and B has no
     * existing route — it never steals a pad's current destination.
     */
    public LinkResult linkBothWays(Player player, TeleportBeacon origin, TeleportBeacon dest, boolean bothWays) {
        if (!link(origin, dest.getId())) return LinkResult.NO_DEST_PERMS;
        if (!bothWays) return LinkResult.LINKED_ONE_WAY;
        if (!canManage(player, dest)) return LinkResult.NO_DEST_PERMS;
        if (dest.isLinked()) return LinkResult.DEST_LINKED_ELSEWHERE;
        dest.setLinkedBeaconId(origin.getId());
        store.put(dest);
        return LinkResult.LINKED_BOTH;
    }

    /**
     * Removes a bound pad record; {@link BeaconStore#remove} clears every pad still
     * linked to it, so no dangling linked_id survives. The world block is left in place.
     */
    public boolean unbind(UUID beaconId) {
        return beaconId != null && store.remove(beaconId);
    }

    /** Pads that currently point at this beacon (cleared automatically if it is unbound). */
    public List<TeleportBeacon> inboundLinks(TeleportBeacon beacon) {
        if (beacon == null) return List.of();
        List<TeleportBeacon> inbound = new ArrayList<>();
        for (TeleportBeacon other : store.all()) {
            if (other != null && beacon.getId().equals(other.getLinkedBeaconId())) inbound.add(other);
        }
        return inbound;
    }

    /** Beacons this player may manage, across every plot (used by the atlas My Beacons tab). */
    public List<TeleportBeacon> manageableBy(Player player) {
        if (player == null) return List.of();
        List<TeleportBeacon> out = new ArrayList<>();
        for (TeleportBeacon beacon : store.all()) {
            if (beacon != null && canManage(player, beacon)) out.add(beacon);
        }
        return out;
    }

    /**
     * Whether the player may teleport to this pad straight from the beacon list GUI.
     * {@code teleport_beacons.gui_travel}: manage = own pads, public = any public pad,
     * off = walk-up only.
     */
    public boolean canGuiTravel(Player player, TeleportBeacon beacon) {
        if (player == null || beacon == null || !beacon.isEnabled()) return false;
        String mode = plugin.getConfig().getString("teleport_beacons.gui_travel", "public");
        if (mode == null) mode = "public";
        mode = mode.trim().toLowerCase(Locale.ROOT);
        if (mode.equals("off") || mode.equals("false") || mode.equals("none")) return false;
        if (canManage(player, beacon)) return true;
        if (mode.equals("manage") || mode.equals("own")) return false;
        return beacon.isPublicAccess() && !beacon.isStaffOnly();
    }

    /** Throttled bind-hint gate for right-clicking an unbound pad (pairs with shouldPrompt). */
    public boolean shouldShowBindHint(Player player) {
        if (player == null) return false;
        long now = System.currentTimeMillis();
        Long last = lastBindHintAt.get(player.getUniqueId());
        if (last != null && now - last < 4000L) return false;
        pruneIfLarge(lastBindHintAt, 4000L);
        lastBindHintAt.put(player.getUniqueId(), now);
        return true;
    }

    /** Localized actionbar text for the unbound-pad hint (null-safe for Codex absence). */
    public String getBindHint(Player player) {
        try {
            if (plugin.gui() != null) {
                return plugin.gui().tr(player, "beacon_bind_hint",
                        "&eSneak-right-click to bind this pad as a beacon.");
            }
        } catch (Throwable ignored) {}
        return "&eSneak-right-click to bind this pad as a beacon.";
    }

    public void removeForPlot(UUID plotId) {
        if (plotId == null) return;
        for (TeleportBeacon beacon : store.forPlot(plotId)) {
            if (beacon != null) store.remove(beacon.getId());
        }
    }

    /** Keep pads when a claim is merged into another plot instead of deleting them. */
    public java.util.List<UUID> reassignPlot(UUID fromPlotId, UUID toPlotId) {
        java.util.List<UUID> moved = new ArrayList<>();
        if (fromPlotId == null || toPlotId == null || fromPlotId.equals(toPlotId)) return moved;
        for (TeleportBeacon beacon : store.forPlot(fromPlotId)) {
            if (beacon == null) continue;
            beacon.setPlotId(toPlotId);
            store.put(beacon);
            moved.add(beacon.getId());
        }
        return moved;
    }

    public void moveBeacons(java.util.Collection<UUID> ids, UUID toPlotId) {
        if (ids == null || toPlotId == null) return;
        for (UUID id : ids) {
            TeleportBeacon beacon = store.get(id);
            if (beacon == null) continue;
            beacon.setPlotId(toPlotId);
            store.put(beacon);
        }
    }

    public boolean destinationReady(TeleportBeacon dest) {
        if (dest == null || !dest.isEnabled()) return false;
        Location blockLoc = dest.toBlockLocation();
        if (blockLoc == null || blockLoc.getWorld() == null) return false;
        try {
            Material type = blockLoc.getBlock().getType();
            if (type.isAir()) return false;
            return isPadMaterial(type) || type == dest.getPadMaterial();
        } catch (Throwable foliaRegion) {
            // Distant regions on Folia cannot be read here; Safe Travel still
            // resolves a standable spot at teleport time.
            return true;
        }
    }

    /** Suppresses stand-to-travel prompts right after a successful hop. */
    public boolean recentlyTraveled(Player player) {
        if (player == null) return false;
        Long last = lastUseAt.get(player.getUniqueId());
        return last != null && System.currentTimeMillis() - last < 4000L;
    }

    public boolean canManage(Player player, TeleportBeacon beacon) {
        if (player == null || beacon == null) return false;
        if (plugin.isAdmin(player)) return true;
        Plot plot = plugin.store().getPlotById(beacon.getPlotId());
        return plot != null && plot.canManage(player, plugin);
    }

    public boolean canDepart(Player player, TeleportBeacon origin) {
        if (player == null || origin == null || !origin.isEnabled()) return false;
        if (plugin.isAdmin(player) || plugin.isBypassing(player)) return true;
        if (origin.isStaffOnly()) return plugin.isAdmin(player);
        Plot plot = plugin.store().getPlotById(origin.getPlotId());
        if (plot == null) return false;
        UUID id = player.getUniqueId();
        if (plot.isBanned(id)) return false;
        if (origin.isOwners() && plot.isOwner(id)) return true;
        if (origin.isMembers() && hasMemberRole(plot, id)) return true;
        if (origin.isTrusted() && plot.isTrusted(player)) return true;
        if (origin.isGuests() && plot.getActiveGuestPass(id) != null) return true;
        if (origin.isAlliance() && plot.allowsAllianceEntry(id, plugin)) return true;
        return origin.isPublicAccess();
    }

    private boolean hasMemberRole(Plot plot, UUID id) {
        if (plot.isOwner(id)) return true;
        String role = plot.getRole(id);
        return role != null && !role.isBlank() && !role.equalsIgnoreCase("visitor");
    }

    public @Nullable TeleportBeacon resolvePublicArrival(Plot plot, TeleportBeacon.Purpose preferred) {
        if (plot == null) return null;
        List<TeleportBeacon> publicPads = new ArrayList<>();
        for (TeleportBeacon beacon : store.forPlot(plot.getPlotId())) {
            if (beacon != null && beacon.isEnabled() && beacon.isPublicAccess() && !beacon.isStaffOnly()) {
                publicPads.add(beacon);
            }
        }
        if (publicPads.isEmpty()) return null;
        if (preferred != null) {
            for (TeleportBeacon beacon : publicPads) {
                if (beacon.getPurpose() == preferred) return beacon;
            }
            if (preferred == TeleportBeacon.Purpose.MARKET) {
                for (TeleportBeacon beacon : publicPads) {
                    if (beacon.getPurpose() == TeleportBeacon.Purpose.SHOP) return beacon;
                }
            }
        }
        for (TeleportBeacon beacon : publicPads) {
            if (beacon.getPurpose() == TeleportBeacon.Purpose.SPAWN) return beacon;
        }
        return publicPads.get(0);
    }

    /**
     * How long a player must linger before a stand-to-travel confirm re-opens.
     * 1.4 default is 7s (was a hard-coded 2.5s), configurable per server so a quick
     * walk-over no longer pops the menu. Owners can raise it.
     */
    public long promptCooldownMillis() {
        int seconds = plugin.getConfig().getInt("teleport_beacons.prompt_cooldown_seconds", 7);
        if (seconds <= 0) seconds = 7;
        return seconds * 1000L;
    }

    public boolean shouldPrompt(Player player) {
        if (player == null) return false;
        long now = System.currentTimeMillis();
        Long last = lastPromptAt.get(player.getUniqueId());
        if (last != null && now - last < promptCooldownMillis()) return false;
        pruneIfLarge(lastPromptAt, promptCooldownMillis());
        lastPromptAt.put(player.getUniqueId(), now);
        return true;
    }

    // --------------------------------------------------
    // Create rate limit (1.4): one wizard at a time
    // --------------------------------------------------

    public int createCooldownSeconds() {
        return Math.max(0, plugin.getConfig().getInt("teleport_beacons.create_cooldown_seconds", 8));
    }

    public boolean onCreateCooldown(Player player) {
        if (player == null) return false;
        return createCooldownRemainingSeconds(player) > 0L;
    }

    public long createCooldownRemainingSeconds(Player player) {
        if (player == null) return 0L;
        int cd = createCooldownSeconds();
        if (cd <= 0) return 0L;
        Long last = lastCreateAt.get(player.getUniqueId());
        if (last == null) return 0L;
        long wait = (cd * 1000L) - (System.currentTimeMillis() - last);
        return wait > 0 ? Math.max(1L, wait / 1000L) : 0L;
    }

    // --------------------------------------------------
    // Travel Atlas arrival choice (1.4)
    // --------------------------------------------------

    /**
     * Whether this plot's public listings must land visitors on a public arrival pad.
     * True when the server forces public arrival network-wide, or the owner chose
     * beacon arrival for this plot. Existing plots default to classic (false).
     */
    public boolean requiresBeaconArrival(Plot plot) {
        return requiresBeaconArrival(null, plot);
    }

    /**
     * Listing arrival with traveler override. Precedence:
     * {@code force_public_arrival} &gt; plot mode &gt; traveler preference
     * (only when the server and plot allow it, and the chosen mode is available).
     */
    public boolean requiresBeaconArrival(Player player, Plot plot) {
        if (plot == null) return false;
        boolean force = plugin.getConfig().getBoolean("teleport_beacons.force_public_arrival", false);
        boolean serverAllow = plugin.getConfig().getBoolean("teleport_beacons.allow_traveler_override", true);
        PlayerNotificationSettings.ArrivalPreference preference =
                PlayerNotificationSettings.ArrivalPreference.OWNER_DEFAULT;
        if (player != null && plugin.notifications() != null) {
            preference = plugin.notifications().getSettings(player.getUniqueId()).getPreferredArrival();
        }
        boolean padAvailable = resolvePublicArrival(plot, TeleportBeacon.Purpose.SPAWN) != null;
        return resolveBeaconArrival(force, plot.requiresBeaconArrival(), serverAllow,
                plot.isAllowTravelerOverride(), preference, padAvailable);
    }

    /**
     * Pure precedence used by listings and contract tests.
     * Traveler BEACON only applies when a public pad exists; otherwise the owner mode stands.
     */
    static boolean resolveBeaconArrival(boolean forcePublicArrival,
                                        boolean plotBeaconMode,
                                        boolean serverAllowOverride,
                                        boolean plotAllowOverride,
                                        PlayerNotificationSettings.ArrivalPreference preference,
                                        boolean publicPadAvailable) {
        if (forcePublicArrival) return true;
        if (serverAllowOverride && plotAllowOverride
                && preference != null
                && preference != PlayerNotificationSettings.ArrivalPreference.OWNER_DEFAULT) {
            if (preference == PlayerNotificationSettings.ArrivalPreference.CLASSIC) return false;
            if (preference == PlayerNotificationSettings.ArrivalPreference.BEACON) return publicPadAvailable;
        }
        return plotBeaconMode;
    }

    /**
     * Inbound link rules for the create/link wizard. A pad owner picks a destination from:
     *   - pads they manage (their own),
     *   - public pads,
     *   - alliance pads when the destination plot allows alliance entry,
     *   - friend/trusted pads only when the destination pad opts in to member/trusted use.
     * Never links A->A and never links into a stranger's private pad.
     */
    public boolean canLinkTo(Player player, TeleportBeacon origin, TeleportBeacon dest) {
        if (player == null || origin == null || dest == null) return false;
        if (dest.getId().equals(origin.getId())) return false; // never A->A
        if (!dest.isEnabled()) return false;
        if (plugin.isAdmin(player)) return true;
        if (canManage(player, dest)) return true; // your own pad
        Plot destPlot = plugin.store().getPlotById(dest.getPlotId());
        if (destPlot == null) return false;
        if (destPlot.isBanned(player.getUniqueId())) return false;
        if (dest.isStaffOnly()) return false;
        if (dest.isPublicAccess()) return true; // openly listed public pad
        if (dest.isAlliance() && destPlot.allowsAllianceEntry(player.getUniqueId(), plugin)) return true;
        // friend / trusted: only if the destination pad allows inbound member/trusted use
        if ((dest.isMembers() || dest.isTrusted())
                && (hasMemberRole(destPlot, player.getUniqueId()) || destPlot.isTrusted(player))) {
            return true;
        }
        return false; // never link into a stranger private pad
    }

    /** A rename prompt abandoned for this long is dead — the player walked away. */
    private static final long RENAME_PROMPT_TTL_MILLIS = 5L * 60L * 1000L;

    private record PendingRename(UUID beaconId, long expiresAt) {}

    public boolean hasPendingRename(Player player) {
        return player != null && liveRename(player.getUniqueId()) != null;
    }

    public void beginRename(Player player, TeleportBeacon beacon) {
        if (player == null || beacon == null) return;
        prunePendingRenames();
        pendingRename.put(player.getUniqueId(),
                new PendingRename(beacon.getId(), System.currentTimeMillis() + RENAME_PROMPT_TTL_MILLIS));
        send(player, "beacon_rename_prompt", "&eType a new name in chat, or type &fcancel&e.");
    }

    private UUID liveRename(UUID playerId) {
        PendingRename pending = pendingRename.get(playerId);
        if (pending == null) return null;
        if (pending.expiresAt() <= System.currentTimeMillis()) {
            pendingRename.remove(playerId, pending);
            return null;
        }
        return pending.beaconId();
    }

    private void prunePendingRenames() {
        if (pendingRename.size() <= 256) return;
        long now = System.currentTimeMillis();
        pendingRename.values().removeIf(v -> v == null || v.expiresAt() <= now);
    }

    public boolean handleRenameChat(Player player, String message) {
        UUID beaconId = liveRename(player.getUniqueId());
        pendingRename.remove(player.getUniqueId());
        if (beaconId == null) return false;
        TeleportBeacon beacon = store.get(beaconId);
        if (beacon == null || !canManage(player, beacon)) return true;
        if (message == null || message.isBlank() || message.equalsIgnoreCase("cancel")) {
            send(player, "beacon_rename_cancelled", "&eRename cancelled.");
            return true;
        }
        String cleaned = sanitizeName(message);
        if (cleaned.isBlank()) {
            send(player, "beacon_rename_cancelled", "&eRename cancelled.");
            return true;
        }
        beacon.setName(cleaned);
        store.put(beacon);
        send(player, "beacon_renamed", "&aBeacon renamed to &f{NAME}&a.", Vars.of("NAME", beacon.getName()));
        return true;
    }

    private String sanitizeName(String raw) {
        String colored = org.bukkit.ChatColor.translateAlternateColorCodes('&', raw == null ? "" : raw);
        String plain = org.bukkit.ChatColor.stripColor(colored).replace('\n', ' ').replace('\r', ' ').trim();
        if (plain.length() > 32) plain = plain.substring(0, 32);
        return plain;
    }

    /**
     * Listing / Visit landing: teleport onto the public arrival pad itself.
     * @return true if the modern path handled the request (success or refusal).
     */
    public boolean handlePublicListingTravel(Player player, Plot plot, TeleportBeacon.Purpose preferred) {
        if (!isEnabled() || player == null || plot == null) return false;
        TeleportBeacon arrival = resolvePublicArrival(plot, preferred);
        if (arrival == null) {
            send(player, "beacon_no_public_arrival",
                    "&cThis place has no public arrival beacon. Travel was cancelled.");
            if (plugin.effects() != null) plugin.effects().playError(player);
            return true;
        }
        openArrivalConfirm(player, arrival);
        return true;
    }

    public void openPadConfirm(Player player, TeleportBeacon origin) {
        if (player == null || origin == null) return;
        if (origin.isArenaLinked()) {
            routeArenaGate(player, origin);
            return;
        }
        TeleportBeacon dest = origin.getLinkedBeaconId() == null ? null : store.get(origin.getLinkedBeaconId());
        if (dest == null && origin.getLinkedBeaconId() != null
                && tryRemotePad(player, origin, origin.getLinkedBeaconId())) {
            return; // linked pad lives on another backend — resolving async
        }
        if (dest == null || !dest.isEnabled() || !destinationReady(dest)) {
            send(player, "beacon_not_linked", "&eThis beacon is not linked yet.");
            if (plugin.effects() != null) plugin.effects().playError(player);
            return;
        }
        if (!canDepart(player, origin)) {
            send(player, "beacon_denied", "&cYou are not allowed to use this beacon.");
            if (plugin.effects() != null) plugin.effects().playError(player);
            return;
        }
        if (origin.isRequireConfirm() && plugin.gui() != null && plugin.gui().beacons() != null) {
            plugin.gui().beacons().openConfirm(player, origin, dest, false);
            return;
        }
        executeTrip(player, origin, dest, false);
    }

    public void openArrivalConfirm(Player player, TeleportBeacon arrival) {
        if (player == null || arrival == null) return;
        if (arrival.isRequireConfirm() && plugin.gui() != null && plugin.gui().beacons() != null) {
            plugin.gui().beacons().openConfirm(player, null, arrival, true);
            return;
        }
        executeTrip(player, null, arrival, true);
    }

    /**
     * Arena gate routing — the pad's linked_target points into the arena
     * system instead of another pad. Specs:
     * <pre>
     *   arena:hub            → this backend's staging zone
     *   arena:&lt;id&gt;           → local arena join (open lobby attach, else new run)
     *   rarena:&lt;server&gt;:hub  → proxy hop to the remote staging zone
     *   rarena:&lt;server&gt;:&lt;id&gt; → proxy hop + auto-join that arena
     * </pre>
     * Same departure gates as a pad trip (perms/combat/cooldown); arena-side
     * join failures are reported by the arena service itself.
     */
    private void routeArenaGate(Player player, TeleportBeacon origin) {
        if (recentlyTraveled(player) || !tripLocks.add(player.getUniqueId())) return;
        try {
            if (!canDepart(player, origin)) {
                send(player, "beacon_denied", "&cYou are not allowed to use this beacon.");
                return;
            }
            String target = origin.getLinkedTarget();
            if (target == null) return;
            String lower = target.toLowerCase(java.util.Locale.ROOT);
            var arena = plugin.arena();
            if (lower.startsWith("arena:")) {
                String spec = target.substring(6);
                if ("hub".equalsIgnoreCase(spec)) {
                    var staging = plugin.arenaStaging();
                    if (staging == null || !staging.sendToStaging(player)) {
                        send(player, "arena_staging_unset",
                                "&cThe arena staging zone is not set on this server.");
                        if (plugin.effects() != null) plugin.effects().playError(player);
                    }
                    return;
                }
                if (arena == null || arena.getArena(spec) == null) {
                    plugin.msg().send(player, "arena_unknown");
                    if (plugin.effects() != null) plugin.effects().playError(player);
                    return;
                }
                ArenaRun lobby = arena.findOpenLobby(spec);
                String err = lobby != null
                        ? arena.joinLobbyRun(player, lobby, null)
                        : arena.tryStart(player, spec);
                if (err != null) {
                    plugin.msg().send(player, err, arena.takeFailVars());
                    if (plugin.effects() != null) plugin.effects().playError(player);
                }
                return;
            }
            if (lower.startsWith("rarena:")) {
                String[] parts = target.split(":", 3);
                var travel = plugin.networkTravel();
                if (parts.length != 3 || travel == null) {
                    send(player, "beacon_not_linked", "&eThis beacon is not linked yet.");
                    return;
                }
                String server = parts[1];
                String spec = parts[2];
                boolean ok = "hub".equalsIgnoreCase(spec)
                        ? travel.sendToArenaHub(player, server)
                        : travel.sendToArenaJoin(player, server, spec);
                if (!ok) {
                    send(player, "beacon_not_linked", "&eThis beacon is not linked yet.");
                    if (plugin.effects() != null) plugin.effects().playError(player);
                }
                return;
            }
            send(player, "beacon_not_linked", "&eThis beacon is not linked yet.");
        } finally {
            tripLocks.remove(player.getUniqueId());
        }
    }

    /**
     * The pad linked from {@code origin} wasn't in the local store — on a
     * networked install it may live on another backend (shared beacon table).
     * Resolves it async and continues to confirm/trip, or reports unlinked.
     */
    private boolean tryRemotePad(Player player, TeleportBeacon origin, UUID linkedId) {
        var net = plugin.network();
        var travel = plugin.networkTravel();
        if (net == null || !net.isNetworked() || travel == null || net.store() == null) return false;
        plugin.scheduler().runAsync(() -> {
            com.aegisguard.network.NetworkStore.RemoteBeacon remote = net.store().findBeacon(linkedId);
            plugin.scheduler().runEntity(player, () -> {
                if (remote == null || !remote.enabled() || remote.server() == null
                        || remote.server().equalsIgnoreCase(net.serverName())) {
                    send(player, "beacon_not_linked", "&eThis beacon is not linked yet.");
                    if (plugin.effects() != null) plugin.effects().playError(player);
                    return;
                }
                if (!canDepart(player, origin)) {
                    send(player, "beacon_denied", "&cYou are not allowed to use this beacon.");
                    if (plugin.effects() != null) plugin.effects().playError(player);
                    return;
                }
                if (origin.isRequireConfirm() && plugin.gui() != null && plugin.gui().beacons() != null) {
                    plugin.gui().beacons().openRemoteConfirm(player, origin, remote);
                    return;
                }
                executeRemoteTrip(player, origin, remote);
            }, null);
        });
        return true;
    }

    /**
     * Cross-server pad trip: same gates as a local trip (depart permission,
     * combat, cooldown, charge) but the teleport leg is a proxy hop — the
     * destination backend re-validates plot entry + the pad on arrival.
     */
    public void executeRemoteTrip(Player player, TeleportBeacon origin,
                                  com.aegisguard.network.NetworkStore.RemoteBeacon dest) {
        if (player == null || origin == null || dest == null) return;
        if (recentlyTraveled(player) || !tripLocks.add(player.getUniqueId())) return;
        boolean charged = false;
        try {
            if (!canDepart(player, origin)) {
                send(player, "beacon_denied", "&cYou are not allowed to use this beacon.");
                return;
            }
            if (!origin.isAllowCombat() && plugin.safeTravel() != null
                    && plugin.safeTravel().isInCombat(player.getUniqueId())) {
                send(player, "travel_fail_combat", "&cYou cannot travel while in combat.");
                return;
            }
            int extra = origin.getExtraCooldownSeconds();
            if (extra > 0) {
                Long last = lastUseAt.get(player.getUniqueId());
                if (last != null) {
                    long wait = (extra * 1000L) - (System.currentTimeMillis() - last);
                    if (wait > 0) {
                        send(player, "travel_fail_cooldown",
                                "&cTravel is cooling down. Try again in &e{SECONDS}&c second(s).",
                                Vars.of("SECONDS", String.valueOf(Math.max(1L, wait / 1000L))));
                        return;
                    }
                }
            }
            BeaconCharges.TripCost cost = charges.resolve(player, origin);
            if (!charges.charge(player, cost)) {
                send(player, "beacon_cannot_pay", "&cYou cannot afford this beacon trip.");
                if (plugin.effects() != null) plugin.effects().playError(player);
                return;
            }
            charged = true;
            var travel = plugin.networkTravel();
            // The departure fee rides inside the shared arrival — the destination
            // backend settles it (payout to this pad's owner on success, refund on
            // failure) instead of charging the destination pad's fee on top.
            if (travel == null || !travel.sendToPad(player, dest, cost)) {
                charges.refund(player, cost);
                charged = false;
                send(player, "beacon_travel_failed", "&cTeleport failed. You were not charged.");
                if (plugin.effects() != null) plugin.effects().playError(player);
                return;
            }
            pruneIfLarge(lastUseAt, 4000L);
            lastUseAt.put(player.getUniqueId(), System.currentTimeMillis());
            player.closeInventory();
        } finally {
            if (!charged) tripLocks.remove(player.getUniqueId());
            else plugin.scheduler().runEntityLater(player,
                    () -> tripLocks.remove(player.getUniqueId()), null, 40L);
        }
    }

    public void executeTrip(Player player, @Nullable TeleportBeacon origin, TeleportBeacon dest, boolean listingArrival) {
        executeTrip(player, origin, dest, listingArrival, null);
    }

    /**
     * @param prepaid a fee already charged on another backend (cross-server hops).
     *                When non-null the trip is not billed again; every failure path
     *                refunds it and the success path pays {@code prepaid.payOwner()}
     *                (the origin plot's owner) rather than this pad's owner.
     */
    public void executeTrip(Player player, @Nullable TeleportBeacon origin, TeleportBeacon dest,
                            boolean listingArrival, @Nullable BeaconCharges.TripCost prepaid) {
        if (player == null || dest == null) return;
        // A prepaid fee was already collected on the departure backend; if this
        // trip is denied on any path below it must be refunded, never dropped.
        BeaconCharges.TripCost cost = prepaid;
        boolean charged = prepaid != null;
        if (recentlyTraveled(player) || !tripLocks.add(player.getUniqueId())) {
            if (charged) charges.refund(player, cost);
            return;
        }
        boolean holdUntilTeleport = false;
        try {
            if (!dest.isEnabled() || !destinationReady(dest)) {
                send(player, "beacon_pad_gone", "&cThe destination pad is missing or broken.");
                if (plugin.effects() != null) plugin.effects().playError(player);
                return;
            }
            if (origin != null && origin.getId().equals(dest.getId())) {
                send(player, "beacon_not_linked", "&eThis beacon is not linked yet.");
                return;
            }
            Plot destPlot = plugin.store().getPlotById(dest.getPlotId());
            if (destPlot == null) {
                send(player, "beacon_dest_missing", "&cThe destination plot is gone.");
                return;
            }
            if (destPlot.isLockdownActive() && !plugin.isAdmin(player) && !destPlot.canManage(player, plugin)) {
                send(player, "beacon_lockdown", "&cThat plot is in lockdown.");
                if (plugin.effects() != null) plugin.effects().playError(player);
                return;
            }
            if (plugin.protection() != null && !plugin.protection().canEnterPlot(player, destPlot)) {
                send(player, "beacon_cannot_enter", "&cYou cannot enter that plot.");
                if (plugin.effects() != null) plugin.effects().playError(player);
                return;
            }
            if (origin != null && !canDepart(player, origin)) {
                send(player, "beacon_denied", "&cYou are not allowed to use this beacon.");
                return;
            }
            if (listingArrival && !dest.isPublicAccess() && !plugin.isAdmin(player)) {
                send(player, "beacon_denied", "&cYou are not allowed to use this beacon.");
                return;
            }
            TeleportBeacon combatGate = origin != null ? origin : dest;
            if (!combatGate.isAllowCombat() && plugin.safeTravel() != null && plugin.safeTravel().isInCombat(player.getUniqueId())) {
                send(player, "travel_fail_combat", "&cYou cannot travel while in combat.");
                return;
            }
            int extra = origin != null ? origin.getExtraCooldownSeconds() : dest.getExtraCooldownSeconds();
            if (extra > 0) {
                Long last = lastUseAt.get(player.getUniqueId());
                if (last != null) {
                    long wait = (extra * 1000L) - (System.currentTimeMillis() - last);
                    if (wait > 0) {
                        send(player, "travel_fail_cooldown",
                                "&cTravel is cooling down. Try again in &e{SECONDS}&c second(s).",
                                Vars.of("SECONDS", String.valueOf(Math.max(1L, wait / 1000L))));
                        return;
                    }
                }
            }
            if (cost == null) {
                TeleportBeacon billed = origin != null ? origin : dest;
                cost = charges.resolve(player, billed);
                if (!charges.charge(player, cost)) {
                    send(player, "beacon_cannot_pay", "&cYou cannot afford this beacon trip.");
                    if (plugin.effects() != null) plugin.effects().playError(player);
                    return;
                }
                charged = true;
            }
            final BeaconCharges.TripCost settled = cost;

            Location destLoc = dest.toStandLocation();
            if (destLoc == null || destLoc.getWorld() == null) {
                send(player, "beacon_dest_unloaded", "&cThe destination world is not loaded.");
                return;
            }
            if (plugin.safeTravel() == null) {
                send(player, "beacon_unavailable", "&cTeleport Beacons are unavailable.");
                return;
            }

            player.closeInventory();
            SafeTravelResult result = plugin.safeTravel().travel(player, destLoc, SafeTravelService.Kind.BEACON);
            if (!result.isSuccess()) {
                return;
            }
            pruneIfLarge(lastUseAt, 4000L);
            lastUseAt.put(player.getUniqueId(), System.currentTimeMillis());
            holdUntilTeleport = true;
            charged = false; // the teleport future below owns settlement from here
            result.teleportFuture().whenComplete((ok, error) -> {
                Runnable finish = () -> {
                    try {
                        if (error != null || !Boolean.TRUE.equals(ok)) {
                            charges.refund(player, settled);
                            send(player, "beacon_travel_failed", "&cTeleport failed. You were not charged.");
                            if (plugin.effects() != null) plugin.effects().playError(player);
                            return;
                        }
                        charges.payoutOwner(settled);
                        plugin.safeTravel().recordRecentDestination(player.getUniqueId(), destPlot.getPlotId());
                        flash(player, destLoc);
                        send(player, "beacon_arrived", "&aArrived at &f{NAME}&a.", Vars.of("NAME", dest.getName()));
                        if (!settled.isFree() && settled.payOwner() != null) {
                            send(player, "beacon_paid_owner",
                                    "&7Maintenance fee paid: &f{VAULT} &7/ &a{BLOCKS} ClaimBlocks.",
                                    Vars.of("VAULT", charges.vaultLabel(settled.vault()),
                                            "BLOCKS", String.valueOf(settled.claimBlocks())));
                        }
                        if (plugin.effects() != null) plugin.effects().playConfirm(player);
                    } finally {
                        tripLocks.remove(player.getUniqueId());
                    }
                };
                if (plugin.scheduler() != null) {
                    plugin.scheduler().runEntity(player, finish, finish);
                } else {
                    finish.run();
                }
            });
        } finally {
            if (!holdUntilTeleport) tripLocks.remove(player.getUniqueId());
            // Any exit before the teleport future took over owes the traveler
            // their money back — prepaid cross-server fees included (#102).
            if (charged && cost != null) charges.refund(player, cost);
        }
    }

    public void clearPlayerState(Player player) {
        if (player == null) return;
        tripLocks.remove(player.getUniqueId());
        handleRenameChat(player, "cancel");
    }

    /**
     * Bounds cooldown maps without touching live entries: an expired timestamp is
     * semantically identical to absent, so pruning is free of behavior changes and
     * cannot be bypassed by relogging.
     */
    private static void pruneIfLarge(Map<UUID, Long> map, long horizonMs) {
        if (map.size() <= 256) return;
        long cutoff = System.currentTimeMillis() - Math.max(horizonMs, 60_000L);
        map.values().removeIf(ts -> ts == null || ts < cutoff);
    }

    /**
     * Soft, throttled end-rod sparkle on a linked pad the player may use, shown while they
     * linger inside the stand radius before the confirm opens. Folia-safe (region scheduler),
     * no chat spam. Stops naturally once they confirm or walk away (the listener stops calling).
     */
    public void sparkleForArrival(Player player, TeleportBeacon pad) {
        if (player == null || pad == null) return;
        long now = System.currentTimeMillis();
        Long last = lastSparkleAt.get(player.getUniqueId());
        if (last != null && now - last < 600L) return;
        pruneIfLarge(lastSparkleAt, 600L);
        lastSparkleAt.put(player.getUniqueId(), now);
        Location center = pad.toStandLocation();
        if (center == null || center.getWorld() == null) return;
        Runnable fx = () -> {
            if (center.getWorld() == null) return;
            center.getWorld().spawnParticle(Particle.END_ROD, center.clone().add(0, 0.2, 0),
                    6, 0.2, 0.35, 0.2, 0.01);
        };
        try {
            if (plugin.scheduler() != null) plugin.scheduler().runAt(center, fx);
            else fx.run();
        } catch (Throwable ignored) {}
    }

    /**
     * Finds beacons that share the same world/x/y/z block. Keeps the oldest record per block
     * (smallest createdAt) and returns the extra duplicate records so callers can unbind them.
     * Pure and side-effect free so it can be unit tested without a running server.
     */
    public static List<TeleportBeacon> duplicateBlockBeacons(java.util.Collection<TeleportBeacon> beacons) {
        List<TeleportBeacon> extras = new ArrayList<>();
        if (beacons == null) return extras;
        Map<String, TeleportBeacon> keepers = new java.util.HashMap<>();
        for (TeleportBeacon beacon : beacons) {
            if (beacon == null || beacon.getWorldName() == null) continue;
            String key = beacon.getWorldName().toLowerCase(java.util.Locale.ROOT)
                    + ":" + beacon.getX() + ":" + beacon.getY() + ":" + beacon.getZ();
            TeleportBeacon kept = keepers.get(key);
            if (kept == null) {
                keepers.put(key, beacon);
            } else if (beacon.getCreatedAt() < kept.getCreatedAt()) {
                keepers.put(key, beacon);
                extras.add(kept);
            } else {
                extras.add(beacon);
            }
        }
        return extras;
    }

    private void flash(Player player, Location dest) {
        try {
            Location here = player.getLocation();
            Runnable originFx = () -> {
                if (here.getWorld() != null) {
                    here.getWorld().spawnParticle(Particle.PORTAL, here.clone().add(0, 1, 0), 40, 0.4, 0.6, 0.4, 0.4);
                }
            };
            Runnable destFx = () -> {
                if (dest.getWorld() != null) {
                    dest.getWorld().spawnParticle(Particle.PORTAL, dest.clone().add(0, 1, 0), 50, 0.5, 0.7, 0.5, 0.5);
                }
            };
            if (plugin.scheduler() != null) {
                plugin.scheduler().runAt(here, originFx);
                plugin.scheduler().runAt(dest, destFx);
            } else {
                originFx.run();
                destFx.run();
            }
        } catch (Throwable ignored) {}
    }

    public void send(Player player, String key, String fallback) {
        send(player, key, fallback, Vars.of());
    }

    public void send(Player player, String key, String fallback, Map<String, String> vars) {
        if (player == null) return;
        String msg = null;
        try {
            if (plugin.msg() != null) {
                msg = plugin.msg().get(player, key, vars);
            }
        } catch (Throwable ignored) {}
        if (msg == null || msg.isBlank() || msg.equalsIgnoreCase(key) || msg.contains("[Missing")) {
            msg = fallback;
            for (var e : vars.entrySet()) msg = msg.replace("{" + e.getKey() + "}", e.getValue());
            msg = org.bukkit.ChatColor.translateAlternateColorCodes('&', msg);
            String prefix = "&8[&bAegisGuard&8]&r ";
            try {
                if (plugin.msg() != null) {
                    String px = plugin.msg().get(player, "prefix");
                    if (px != null && !px.isBlank() && !px.equalsIgnoreCase("prefix")) prefix = px;
                }
            } catch (Throwable ignored) {}
            player.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', prefix) + msg);
            return;
        }
        try {
            plugin.msg().send(player, key, vars);
        } catch (Throwable ignored) {
            player.sendMessage(msg);
        }
    }

    public void cyclePurpose(TeleportBeacon beacon) {
        TeleportBeacon.Purpose[] all = TeleportBeacon.Purpose.values();
        int idx = 0;
        for (int i = 0; i < all.length; i++) {
            if (all[i] == beacon.getPurpose()) { idx = i; break; }
        }
        beacon.setPurpose(all[(idx + 1) % all.length]);
        store.put(beacon);
    }
}
