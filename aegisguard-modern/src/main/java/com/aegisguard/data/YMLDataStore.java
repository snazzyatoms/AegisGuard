package com.aegisguard.data;

import com.aegisguard.AegisGuard;
import com.aegisguard.util.Log;
import com.aegisguard.api.events.PlotDeleteEvent;
import com.aegisguard.scheduler.AegisScheduler;
import com.aegisguard.util.Threads;
import com.aegisguard.flags.TriState;
import com.aegisguard.util.Safe;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * YMLDataStore (v1.2.4 hardened)
 * - Manages plot data using 'plots.yml'.
 * - Strict IDataStore contract for 1.2.x.
 *
 * HARDENING:
 *  ✅ getPlots(UUID) NEVER returns null
 *  ✅ Thread-safe owner cache (Set-backed)
 *  ✅ Chunk index for fast lookups
 *  ✅ Defensive de-duplication by plotId
 *  ✅ Atomic-ish disk writes (temp + move) to reduce corruption risk
 *  ✅ Transfer safety: old owner cannot retain privileges (role cleanup + cache purge)
 */
public class YMLDataStore implements IDataStore {

    private final AegisGuard plugin;
    private final Log log;
    private final File file;
    private final DiskWriter diskWriter;
    private FileConfiguration config;

    /** Guards config-tree edits and disk flushes. Plot-delete events are fired outside it. */
    final Object ioLock = new Object();

    private final Map<UUID, Set<Plot>> plotsByOwner = new ConcurrentHashMap<>();
    private final PlotChunkIndex chunkIndex = new PlotChunkIndex();

    private volatile boolean isDirty = false;

    // Bumped whenever plot membership changes; getAllPlots() rebuilds its dedupe
    // view only when the stamp moved, instead of allocating a new map per call.
    private final AtomicLong membershipStamp = new AtomicLong();
    private volatile Collection<Plot> allPlotsCache = null;
    private volatile long allPlotsCacheStamp = -1L;

    public YMLDataStore(AegisGuard plugin) {
        this(plugin, YMLDataStore::writeAtomically);
    }

    /** Package seam so tests can record disk writes without changing callers. */
    YMLDataStore(AegisGuard plugin, DiskWriter diskWriter) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "Storage");
        this.diskWriter = diskWriter;
        this.file = new File(plugin.getDataFolder(), "plots.yml");
    }

    // ==============================================================
    // --- CORE I/O ---
    // ==============================================================

    /** False while a load is in progress or the last one threw mid-way. */
    private volatile boolean plotIndexComplete = false;

    @Override
    public boolean isPlotIndexComplete() {
        return plotIndexComplete;
    }

    @Override
    public void load() {
        synchronized (ioLock) {
            plotIndexComplete = false;
            plotsByOwner.clear();
            chunkIndex.clear();
            membershipStamp.incrementAndGet();

            if (!file.exists()) {
                try {
                    file.getParentFile().mkdirs();
                    file.createNewFile();
                } catch (IOException ignored) {}
            }

            config = YamlConfiguration.loadConfiguration(file);
            int count = 0;

            for (String key : config.getKeys(false)) {
                try {
                    UUID plotId = UUID.fromString(key);
                    ConfigurationSection sec = config.getConfigurationSection(key);
                    if (sec == null) continue;

                    String ownerStr = sec.getString("owner");
                    if (ownerStr == null || ownerStr.isEmpty()) continue;

                    UUID ownerId = UUID.fromString(ownerStr);
                    String ownerName = sec.getString("owner-name", "Unknown");
                    String worldName = sec.getString("world");
                    if (worldName == null || worldName.isEmpty()) continue;

                    int x1 = sec.getInt("x1");
                    int z1 = sec.getInt("z1");
                    int x2 = sec.getInt("x2");
                    int z2 = sec.getInt("z2");

                    Plot plot = new Plot(plotId, ownerId, ownerName, worldName, x1, z1, x2, z2);
                    plot.setApiEventsSuppressed(true); // hydration must not fire API change-events

                    plot.setLevel(sec.getInt("level", 1));
                    plot.setXp(sec.getDouble("xp", 0.0));
                    if (sec.isSet("purchase-price")) {
                        UUID purchasePayer = null;
                        String payerRaw = sec.getString("purchase-payer");
                        if (payerRaw != null && !payerRaw.isBlank()) {
                            try {
                                purchasePayer = UUID.fromString(payerRaw.trim());
                            } catch (IllegalArgumentException ignored) {}
                        }
                        plot.recordPurchase(sec.getDouble("purchase-price", 0.0),
                                sec.getString("purchase-currency"), purchasePayer);
                    }
                    plot.setHorizonRank(sec.getInt("horizons.rank", 0));
                    plot.setHorizonExpansionRank(sec.getInt("horizons.expansion-rank", 0));
                    plot.setHorizonRenown(sec.getLong("horizons.renown", 0L));
                    plot.setHorizonExpansionHighWater(sec.getLong("horizons.expansion-high-water", 0L));
                    plot.setHorizonClimate(sec.getString("horizons.climate", "NATURAL"));
                    plot.setAscensionFocus(sec.getString("ascension.focus", "UNCHOSEN"));
                    plot.setAscensionFocusChangedAt(sec.getLong("ascension.focus-changed-at", 0L));
                    plot.setLastUpkeep(sec.getLong("last-upkeep", System.currentTimeMillis()));
                    plot.setMaxMembers(sec.getInt("max-members", 2));

                    plot.setSpawnLocationFromString(sec.getString("spawn-location"));
                    plot.setWelcomeMessage(sec.getString("welcome-message"));
                    plot.setFarewellMessage(sec.getString("farewell-message"));
                    plot.setEntryTitle(sec.getString("entry-title"));
                    plot.setEntrySubtitle(sec.getString("entry-subtitle"));
                    plot.setDescription(sec.getString("description"));
                    plot.setCustomBiome(sec.getString("custom-biome"));

                    // Market
                    if (sec.isConfigurationSection("market")) {
                        ConfigurationSection market = sec.getConfigurationSection("market");
                        if (market != null) {
                            if (market.getBoolean("is-for-sale", false)) {
                                plot.setForSale(true, market.getDouble("sale-price", 0.0));
                            }
                            if (market.getBoolean("is-for-rent", false)) {
                                plot.setForRent(true, market.getDouble("rent-price", 0.0));
                            }
                            String renterStr = market.getString("current-renter");
                            if (renterStr != null && !renterStr.isEmpty()) {
                                try {
                                    UUID renter = UUID.fromString(renterStr);
                                    long expires = market.getLong("rent-expires", 0L);
                                    plot.setRenter(renter, expires);
                                } catch (IllegalArgumentException ignored) {}
                            }
                        }
                    } else {
                        // legacy keys fallback
                        if (sec.getBoolean("market.is-for-sale", false)) {
                            plot.setForSale(true, sec.getDouble("market.sale-price", 0.0));
                        }
                    }

                    plot.setPlotStatus(sec.getString("plot-status", "ACTIVE"));

                    // Auction — listing fields first, then the live flag, then
                    // the bid: setForAuction(false) zeroes the escrow fields.
                    if (sec.isConfigurationSection("auction")) {
                        ConfigurationSection auction = sec.getConfigurationSection("auction");
                        if (auction != null) {
                            double bid = auction.getDouble("current-bid", 0.0);
                            String bidderStr = auction.getString("current-bidder");
                            UUID bidder = null;
                            if (bidderStr != null && !bidderStr.isEmpty()) {
                                try { bidder = UUID.fromString(bidderStr); } catch (IllegalArgumentException ignored) {}
                            }
                            if (auction.getBoolean("active", false)) {
                                plot.setAuctionStartPrice(auction.getDouble("start-price", 0.0));
                                plot.setAuctionEndTime(auction.getLong("end-time", 0L));
                                plot.setForAuction(true);
                                plot.setAuctionExtensions(auction.getInt("extensions", 0));
                            }
                            plot.setCurrentBid(bid, bidder);
                        }
                    }

                    // Flags
                    if (sec.isConfigurationSection("flags")) {
                        ConfigurationSection flags = sec.getConfigurationSection("flags");
                        if (flags != null) {
                            for (String f : flags.getKeys(false)) {
                                plot.setFlag(f, flags.getBoolean(f));
                            }
                        }
                    }

                    // Roles (skip owner entry if present)
                    if (sec.isConfigurationSection("roles")) {
                        ConfigurationSection roles = sec.getConfigurationSection("roles");
                        if (roles != null) {
                            for (String pUuid : roles.getKeys(false)) {
                                try {
                                    UUID u = UUID.fromString(pUuid);
                                    if (u.equals(ownerId)) continue; // owner should not be a role entry
                                    plot.setRole(u, roles.getString(pUuid));
                                } catch (RuntimeException e) {
                                    Safe.note("YMLDataStore.loadRoles", e);
                                }
                            }
                        }
                    }

                    if (sec.isConfigurationSection("role-nicknames")) {
                        ConfigurationSection nicks = sec.getConfigurationSection("role-nicknames");
                        if (nicks != null) {
                            for (String pUuid : nicks.getKeys(false)) {
                                try {
                                    UUID u = UUID.fromString(pUuid);
                                    if (u.equals(ownerId)) continue;
                                    plot.setRoleNickname(u, nicks.getString(pUuid));
                                } catch (RuntimeException e) {
                                    Safe.note("YMLDataStore.loadRoleNicknames", e);
                                }
                            }
                        }
                    }

                    String roleFlagsBlob = sec.getString("role-flags");
                    if (roleFlagsBlob != null && !roleFlagsBlob.isEmpty()) {
                        plot.deserializeRoleFlags(roleFlagsBlob);
                    }

                    String memberFlagsBlob = sec.getString("member-flags");
                    if (memberFlagsBlob != null && !memberFlagsBlob.isEmpty()) {
                        plot.deserializeMemberFlags(memberFlagsBlob);
                    }

                    String guestPassesBlob = sec.getString("guest-passes");
                    if (guestPassesBlob != null && !guestPassesBlob.isEmpty()) {
                        plot.deserializeGuestPasses(guestPassesBlob);
                    }

                    String noticeboardBlob = sec.getString("noticeboard");
                    if (noticeboardBlob != null && !noticeboardBlob.isEmpty()) {
                        plot.deserializeNoticeboard(noticeboardBlob);
                    }

                    String allianceBlob = sec.getString("alliance-access");
                    if (allianceBlob != null && !allianceBlob.isEmpty()) {
                        plot.deserializeAllianceAccess(allianceBlob);
                    }

                    plot.setArrivalMode(Plot.ArrivalMode.parse(sec.getString("arrival-mode")));
                    plot.setAllowTravelerOverride(sec.getBoolean("allow-traveler-override", false));
                    String heirRaw = sec.getString("heir");
                    if (heirRaw != null && !heirRaw.isBlank()) {
                        try { plot.setHeir(UUID.fromString(heirRaw)); } catch (IllegalArgumentException ignored) {}
                    }
                    if (sec.isList("locked-members")) {
                        for (String raw : sec.getStringList("locked-members")) {
                            Safe.run(() -> plot.lockMember(UUID.fromString(raw)), "YMLDataStore.loadLockedMembers");
                        }
                    }

                    if (sec.getBoolean("lockdown-active", false)) {
                        String actorStr = sec.getString("lockdown-activated-by", null);
                        UUID actorId = null;
                        try { if (actorStr != null && !actorStr.isBlank()) actorId = UUID.fromString(actorStr); }
                        catch (IllegalArgumentException ignored) { }
                        plot.restoreLockdown(true, actorId, sec.getString("lockdown-activated-by-name", "Unknown"),
                                sec.getLong("lockdown-activated-at", System.currentTimeMillis()),
                                sec.getLong("lockdown-expires-at", 0L),
                                sec.getString("lockdown-mode", "FULL"));
                    }

                    for (String uuidStr : sec.getStringList("liked-by")) {
                        try { plot.toggleLike(UUID.fromString(uuidStr)); }
                        catch (IllegalArgumentException ignored) {}
                    }

                    for (String uuidStr : sec.getStringList("banned")) {
                        try { plot.addBan(UUID.fromString(uuidStr)); }
                        catch (IllegalArgumentException ignored) {}
                    }

                    ConfigurationSection banIssuers = sec.getConfigurationSection("ban-issuers");
                    if (banIssuers != null) {
                        for (String targetStr : banIssuers.getKeys(false)) {
                            try {
                                String issuerStr = banIssuers.getString(targetStr);
                                if (issuerStr != null) {
                                    plot.setBanIssuer(UUID.fromString(targetStr), UUID.fromString(issuerStr));
                                }
                            } catch (IllegalArgumentException ignored) {}
                        }
                    }

                    // Cosmetics
                    if (sec.isConfigurationSection("cosmetics")) {
                        ConfigurationSection cos = sec.getConfigurationSection("cosmetics");
                        if (cos != null) {
                            plot.setBorderParticle(cos.getString("border-particle"));
                            plot.setAmbientParticle(cos.getString("ambient-particle"));
                            plot.setEntryEffect(cos.getString("entry-effect"));
                        }
                    }

                    // Warp
                    if (sec.isConfigurationSection("warp")) {
                        ConfigurationSection warp = sec.getConfigurationSection("warp");
                        if (warp != null) {
                            boolean isWarp = warp.getBoolean("is-server-warp", false);
                            String warpName = warp.getString("warp-name");
                            String iconName = warp.getString("warp-icon");
                            Material icon = null;
                            if (iconName != null && !iconName.isEmpty()) {
                                try { icon = Material.valueOf(iconName); } catch (IllegalArgumentException ignored) {}
                            }
                            plot.setServerWarp(isWarp, warpName, icon);
                            plot.setWarpCategory(warp.getString("warp-category"));
                        }
                    }

                    if (sec.isConfigurationSection("group")) {
                        ConfigurationSection group = sec.getConfigurationSection("group");
                        if (group != null) {
                            plot.setGroupPlot(group.getBoolean("enabled", false));
                            plot.setTreasuryBalance(group.getDouble("treasury-balance", 0.0));
                            String groupId = group.getString("id");
                            if (groupId != null && !groupId.isBlank()) {
                                try { plot.setGroupId(UUID.fromString(groupId)); } catch (IllegalArgumentException ignored) {}
                            }
                            plot.setGroupName(group.getString("name"));
                        }
                    }

                    // Zones
                    if (sec.isConfigurationSection("zones")) {
                        ConfigurationSection zonesSec = sec.getConfigurationSection("zones");
                        if (zonesSec != null) {
                            for (String zoneName : zonesSec.getKeys(false)) {
                                ConfigurationSection z = zonesSec.getConfigurationSection(zoneName);
                                if (z == null) continue;

                                int zx1 = z.getInt("x1");
                                int zy1 = z.getInt("y1");
                                int zz1 = z.getInt("z1");
                                int zx2 = z.getInt("x2");
                                int zy2 = z.getInt("y2");
                                int zz2 = z.getInt("z2");

                                Zone zone = new Zone(plot, zoneName, zx1, zy1, zz1, zx2, zy2, zz2);
                                zone.setRentPrice(z.getDouble("rent-price", 0.0));
                                zone.setDeposit(z.getDouble("deposit", 0.0));

                                String renterStr = z.getString("renter");
                                long exp = z.getLong("rent-expiration", 0L);
                                if (renterStr != null && !renterStr.isEmpty()) {
                                    try {
                                        UUID renter = UUID.fromString(renterStr);
                                        long now = System.currentTimeMillis();
                                        if (exp > now) {
                                            zone.rentTo(renter, exp - now, z.getDouble("held-deposit", zone.getDeposit()));
                                        }
                                    } catch (IllegalArgumentException ignored) {}
                                }
                                if (zone.getRenter() == null) {
                                    zone.setHeldDeposit(z.getDouble("held-deposit", 0.0));
                                }

                                zone.setFlag("hotel_mode", z.getBoolean("flags.hotel-mode", false));
                                zone.setFlag("guest_visit", z.getBoolean("flags.guest-visit", true));
                                zone.setFlag("guest_interact", z.getBoolean("flags.guest-interact", true));
                                zone.setFlag("guest_containers", z.getBoolean("flags.guest-containers", true));
                                zone.setFlag("guest_build", z.getBoolean("flags.guest-build", false));

                                if (z.isList("guests")) {
                                    for (String guestStr : z.getStringList("guests")) {
                                        try { zone.addGuest(UUID.fromString(guestStr)); }
                                        catch (IllegalArgumentException ignored) {}
                                    }
                                }

                                String spawn = z.getString("spawn-location");
                                if (spawn != null && !spawn.isBlank()) {
                                    Location parsed = parseLocation(plot.getWorld(), spawn);
                                    if (parsed != null) {
                                        zone.setSpawnLocation(parsed);
                                    }
                                }

                                plot.addZone(zone);
                            }
                        }
                    }

                    if (sec.isConfigurationSection("stalls")) {
                        ConfigurationSection stallsSec = sec.getConfigurationSection("stalls");
                        if (stallsSec != null) {
                            for (String stallKey : stallsSec.getKeys(false)) {
                                ConfigurationSection stallSec = stallsSec.getConfigurationSection(stallKey);
                                if (stallSec == null) continue;

                                String stallOwner = stallSec.getString("owner");
                                if (stallOwner == null || stallOwner.isBlank()) continue;

                                try {
                                    MarketStall stall = new MarketStall(
                                            UUID.fromString(stallOwner),
                                            stallSec.getString("owner-name", "Unknown"),
                                            plot.getWorld(),
                                            stallSec.getInt("chest.x"),
                                            stallSec.getInt("chest.y"),
                                            stallSec.getInt("chest.z"),
                                            stallSec.getInt("sign.x"),
                                            stallSec.getInt("sign.y"),
                                            stallSec.getInt("sign.z"),
                                            stallSec.getString("title"),
                                            stallSec.getString("zone"),
                                            stallSec.getLong("created-at", System.currentTimeMillis())
                                    );
                                    if (stallSec.isConfigurationSection("listings")) {
                                        ConfigurationSection listingsSec = stallSec.getConfigurationSection("listings");
                                        if (listingsSec != null) {
                                            for (String slotKey : listingsSec.getKeys(false)) {
                                                try {
                                                    int slot = Integer.parseInt(slotKey);
                                                    ConfigurationSection listingSec = listingsSec.getConfigurationSection(slotKey);
                                                    if (listingSec == null) continue;

                                                    stall.setListing(slot, new MarketStall.StallListing(
                                                            listingSec.getDouble("price", 0.0D),
                                                            parseCurrencyType(listingSec.getString("currency")),
                                                            listingSec.getInt("bundle", 1)
                                                    ));
                                                } catch (NumberFormatException ignored) {}
                                            }
                                        }
                                    }
                                    plot.addStall(stall);
                                } catch (IllegalArgumentException ignored) {}
                            }
                        }
                    }

                    // Cache with dedupe safety
                    plot.setApiEventsSuppressed(false);
                    cachePlot(plot);
                    count++;

                } catch (Exception e) {
                    log.warn("log_storage_plot_load_failed", "Failed to load plot: {KEY}", "KEY", key);
                }
            }

            log.info("log_storage_yml_loaded", "Loaded {COUNT} plots from YML.", "COUNT", String.valueOf(count));
            isDirty = false;
            plotIndexComplete = true;
        }
    }

    @Override
    public void save() {
        saveSync();
    }

    @Override
    public void saveSync() {
        synchronized (ioLock) {
            rebuildConfigFromMemory();
            flushNow();
        }
    }

    private final java.util.concurrent.atomic.AtomicBoolean flushScheduled =
            new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * Write the plot into the config tree under {@code ioLock}, then schedule ONE
     * coalesced async flush. Callers may run on any Folia region thread — the
     * expensive whole-file write never happens inline. {@link #savePlotSync}
     * and {@link #flushNow()} remain for disable and repair, which must confirm
     * durability before continuing.
     *
     * <p>A crash inside the flush window (milliseconds) can lose the last
     * mutation. A clean shutdown still calls {@link #flushNow()} via
     * {@link #saveSync()}.
     */
    @Override
    public void savePlot(Plot plot) {
        if (plot == null) return;
        synchronized (ioLock) {
            if (config == null) config = YamlConfiguration.loadConfiguration(file);
            writePlotToConfig(plot);
            isDirty = true;
        }
        scheduleFlush();
    }

    private void scheduleFlush() {
        if (!flushScheduled.compareAndSet(false, true)) return;
        boolean accepted = false;
        try {
            AegisScheduler.DispatchResult result = plugin.scheduler().runAsync(() -> {
                flushScheduled.set(false);
                List<Runnable> drained;
                synchronized (ioLock) {
                    rebuildConfigFromMemory();
                    safeSaveConfigToDisk();
                    isDirty = false;
                    drained = drainAfterFlushCallbacks();
                }
                runAfterFlushCallbacks(drained);
                if (isDirty) scheduleFlush(); // a write raced the flush — flush again
            });
            accepted = result != null && result.accepted();
            if (!accepted) {
                log.warn("log_storage_flush_not_scheduled", "Plot flush was not scheduled ({RESULT}); "
                        + "the next mutation will try again.", "RESULT", String.valueOf(result));
            }
        } finally {
            // runAsync can return FAILED without ever running the task. Leaving
            // the gate set would drop every later flush until shutdown.
            if (!accepted) flushScheduled.set(false);
        }
    }

    /**
     * Synchronously write the current config tree. Used by {@link #saveSync()},
     * {@link #savePlotSync(Plot)}, and shutdown — not by claim/unclaim mutators.
     */
    public void flushNow() {
        List<Runnable> drained;
        synchronized (ioLock) {
            if (config == null) config = YamlConfiguration.loadConfiguration(file);
            safeSaveConfigToDisk();
            isDirty = false;
            drained = drainAfterFlushCallbacks();
        }
        runAfterFlushCallbacks(drained);
    }

    @Override
    public void savePlotSync(Plot plot) {
        if (plot == null) return;

        synchronized (ioLock) {
            if (config == null) config = YamlConfiguration.loadConfiguration(file);
            writePlotToConfig(plot);
            flushNow();
        }
    }

    private void rebuildConfigFromMemory() {
        if (config == null) config = YamlConfiguration.loadConfiguration(file);
        for (String k : new HashSet<>(config.getKeys(false))) {
            config.set(k, null);
        }
        for (Plot plot : getAllPlots()) {
            writePlotToConfig(plot);
        }
    }

    private void safeSaveConfigToDisk() {
        Threads.assertNotTickThread("YMLDataStore.safeSaveConfigToDisk");
        try {
            diskWriter.write((YamlConfiguration) config, file);
        } catch (Exception error) {
            throw new IllegalStateException("Failed to durably save plot data to " + file, error);
        }
    }

    /** Default {@link DiskWriter}: temp file, then atomic replace of {@code plots.yml}. */
    static void writeAtomically(YamlConfiguration cfg, File file) throws IOException {
        File tmp = null;
        try {
            File parent = file.getParentFile();
            if (parent != null) Files.createDirectories(parent.toPath());

            tmp = new File(parent, file.getName() + ".tmp");
            cfg.save(tmp);
            try {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception error) {
            if (tmp != null) {
                try { Files.deleteIfExists(tmp.toPath()); } catch (IOException cleanupError) {
                    error.addSuppressed(cleanupError);
                }
            }
            if (error instanceof IOException io) throw io;
            throw new IOException("Failed to durably save plot data to " + file, error);
        }
    }

    private void writePlotToConfig(Plot plot) {
        String key = plot.getPlotId().toString();

        config.set(key, null);
        ConfigurationSection sec = config.createSection(key);

        sec.set("owner", plot.getOwner().toString());
        sec.set("owner-name", plot.getOwnerName());
        sec.set("world", plot.getWorld());
        sec.set("x1", plot.getX1());
        sec.set("z1", plot.getZ1());
        sec.set("x2", plot.getX2());
        sec.set("z2", plot.getZ2());

        sec.set("level", plot.getLevel());
        sec.set("xp", plot.getXp());
        if (plot.getPurchasePrice() > 0.0) {
            sec.set("purchase-price", plot.getPurchasePrice());
            sec.set("purchase-currency", plot.getPurchaseCurrency());
            if (plot.getPurchasePayer() != null) {
                sec.set("purchase-payer", plot.getPurchasePayer().toString());
            }
        }
        sec.set("horizons.rank", plot.getHorizonRank());
        sec.set("horizons.expansion-rank", plot.getHorizonExpansionRank());
        sec.set("horizons.renown", plot.getHorizonRenown());
        sec.set("horizons.expansion-high-water", plot.getHorizonExpansionHighWater());
        sec.set("horizons.climate", plot.getHorizonClimate());
        sec.set("ascension.focus", plot.getAscensionFocus());
        sec.set("ascension.focus-changed-at", plot.getAscensionFocusChangedAt());
        sec.set("last-upkeep", plot.getLastUpkeep());
        sec.set("max-members", plot.getMaxMembers());

        sec.set("spawn-location", plot.getSpawnLocationString());
        sec.set("welcome-message", plot.getWelcomeMessage());
        sec.set("farewell-message", plot.getFarewellMessage());
        sec.set("entry-title", plot.getEntryTitle());
        sec.set("entry-subtitle", plot.getEntrySubtitle());
        sec.set("description", plot.getDescription());
        sec.set("custom-biome", plot.getCustomBiome());

        ConfigurationSection market = sec.createSection("market");
        market.set("is-for-sale", plot.isForSale());
        market.set("sale-price", plot.getSalePrice());
        market.set("is-for-rent", plot.isForRent());
        market.set("rent-price", plot.getRentPrice());
        UUID renter = plot.getCurrentRenter();
        market.set("current-renter", renter != null ? renter.toString() : null);
        market.set("rent-expires", plot.getRentExpires());

        sec.set("plot-status", plot.getPlotStatus());

        ConfigurationSection auction = sec.createSection("auction");
        auction.set("active", plot.isForAuction());
        auction.set("start-price", plot.getAuctionStartPrice());
        auction.set("end-time", plot.getAuctionEndTime());
        auction.set("extensions", plot.getAuctionExtensions());
        auction.set("current-bid", plot.getCurrentBid());
        UUID bidder = plot.getCurrentBidder();
        auction.set("current-bidder", bidder != null ? bidder.toString() : null);

        ConfigurationSection flags = sec.createSection("flags");
        for (Map.Entry<String, Boolean> entry : plot.getFlags().entrySet()) {
            flags.set(entry.getKey(), entry.getValue());
        }

        // Roles: skip owner entry if it somehow exists
        ConfigurationSection roles = sec.createSection("roles");
        UUID ownerId = plot.getOwner();
        for (Map.Entry<UUID, String> entry : plot.getPlayerRoles().entrySet()) {
            if (entry.getKey() == null) continue;
            if (ownerId != null && ownerId.equals(entry.getKey())) continue;
            roles.set(entry.getKey().toString(), entry.getValue());
        }

        ConfigurationSection nicknames = sec.createSection("role-nicknames");
        for (Map.Entry<UUID, String> entry : plot.getRoleNicknames().entrySet()) {
            if (entry.getKey() == null) continue;
            if (ownerId != null && ownerId.equals(entry.getKey())) continue;
            if (entry.getValue() == null || entry.getValue().isBlank()) continue;
            nicknames.set(entry.getKey().toString(), entry.getValue());
        }

        String roleFlagsBlob = plot.serializeRoleFlags();
        sec.set("role-flags", roleFlagsBlob.isEmpty() ? null : roleFlagsBlob);

        String memberFlagsBlob = plot.serializeMemberFlags();
        sec.set("member-flags", memberFlagsBlob.isEmpty() ? null : memberFlagsBlob);

        String guestPassesBlob = plot.serializeGuestPasses();
        sec.set("guest-passes", guestPassesBlob.isEmpty() ? null : guestPassesBlob);

        String noticeboardBlob = plot.serializeNoticeboard();
        sec.set("noticeboard", noticeboardBlob.isEmpty() ? null : noticeboardBlob);

        String allianceBlob = plot.serializeAllianceAccess();
        sec.set("alliance-access", allianceBlob.isEmpty() ? null : allianceBlob);

        sec.set("arrival-mode", plot.getArrivalMode() == Plot.ArrivalMode.CLASSIC
                ? null : plot.getArrivalMode().name());
        sec.set("allow-traveler-override", plot.isAllowTravelerOverride() ? true : null);
        sec.set("heir", plot.getHeir() == null ? null : plot.getHeir().toString());
        List<String> lockedMembers = plot.getLockedMembers().stream().map(UUID::toString).sorted().toList();
        sec.set("locked-members", lockedMembers.isEmpty() ? null : lockedMembers);

        if (plot.isLockdownFlagSet()) {
            sec.set("lockdown-active", true);
            sec.set("lockdown-activated-at", plot.getLockdownActivatedAt());
            sec.set("lockdown-expires-at", plot.getLockdownExpiresAt() > 0L ? plot.getLockdownExpiresAt() : null);
            sec.set("lockdown-mode", plot.getLockdownMode());
            sec.set("lockdown-activated-by", plot.getLockdownActivatedBy() == null ? null : plot.getLockdownActivatedBy().toString());
            sec.set("lockdown-activated-by-name", plot.getLockdownActivatedByName());
        } else {
            sec.set("lockdown-active", null);
            sec.set("lockdown-activated-at", null);
            sec.set("lockdown-expires-at", null);
            sec.set("lockdown-mode", null);
            sec.set("lockdown-activated-by", null);
            sec.set("lockdown-activated-by-name", null);
        }

        List<String> liked = plot.getLikedBy().stream().map(UUID::toString).collect(Collectors.toList());
        sec.set("liked-by", liked.isEmpty() ? null : liked);

        List<String> banned = plot.getBannedPlayers().stream().map(UUID::toString).collect(Collectors.toList());
        sec.set("banned", banned.isEmpty() ? null : banned);

        Map<String, String> issuers = new LinkedHashMap<>();
        plot.getBanIssuers().forEach((target, issuer) -> {
            if (target != null && issuer != null && banned.contains(target.toString())) {
                issuers.put(target.toString(), issuer.toString());
            }
        });
        sec.set("ban-issuers", issuers.isEmpty() ? null : issuers);

        ConfigurationSection cos = sec.createSection("cosmetics");
        cos.set("border-particle", plot.getBorderParticle());
        cos.set("ambient-particle", plot.getAmbientParticle());
        cos.set("entry-effect", plot.getEntryEffect());

        ConfigurationSection warp = sec.createSection("warp");
        warp.set("is-server-warp", plot.isServerWarp());
        warp.set("warp-name", plot.getWarpName());
        warp.set("warp-icon", plot.getWarpIcon() != null ? plot.getWarpIcon().name() : null);
        warp.set("warp-category", plot.getWarpCategory());

        ConfigurationSection group = sec.createSection("group");
        group.set("enabled", plot.isGroupPlot());
        group.set("treasury-balance", plot.getTreasuryBalance());
        group.set("id", plot.getGroupId() == null ? null : plot.getGroupId().toString());
        group.set("name", plot.getGroupName());

        ConfigurationSection zonesSec = sec.createSection("zones");
        for (Zone zone : plot.getZones()) {
            ConfigurationSection z = zonesSec.createSection(zone.getName());
            z.set("x1", zone.getX1());
            z.set("y1", zone.getY1());
            z.set("z1", zone.getZ1());
            z.set("x2", zone.getX2());
            z.set("y2", zone.getY2());
            z.set("z2", zone.getZ2());
            z.set("rent-price", zone.getRentPrice());
            z.set("deposit", zone.getDeposit());
            z.set("held-deposit", zone.getHeldDeposit());
            UUID zr = zone.getRenter();
            z.set("renter", zr != null ? zr.toString() : null);
            z.set("rent-expiration", zone.getRentExpiration());
            z.set("spawn-location", zone.getSpawnLocation() == null ? null : serializeLocation(zone.getSpawnLocation()));
            z.set("guests", zone.getGuestAccess().keySet().stream().map(UUID::toString).collect(Collectors.toList()));

            ConfigurationSection zoneFlags = z.createSection("flags");
            zoneFlags.set("hotel-mode", zone.isHotelMode());
            zoneFlags.set("guest-visit", zone.getFlag("guest_visit", true));
            zoneFlags.set("guest-interact", zone.getFlag("guest_interact", true));
            zoneFlags.set("guest-containers", zone.getFlag("guest_containers", true));
            zoneFlags.set("guest-build", zone.getFlag("guest_build", false));
        }

        ConfigurationSection stallsSec = sec.createSection("stalls");
        for (MarketStall stall : plot.getStalls()) {
            if (stall == null) continue;
            ConfigurationSection stallSec = stallsSec.createSection(stall.getStorageKey());
            stallSec.set("owner", stall.getOwnerId() == null ? null : stall.getOwnerId().toString());
            stallSec.set("owner-name", stall.getOwnerName());
            stallSec.set("title", stall.getTitle());
            stallSec.set("zone", stall.getZoneName());
            stallSec.set("created-at", stall.getCreatedAt());
            stallSec.set("chest.x", stall.getChestX());
            stallSec.set("chest.y", stall.getChestY());
            stallSec.set("chest.z", stall.getChestZ());
            stallSec.set("sign.x", stall.getSignX());
            stallSec.set("sign.y", stall.getSignY());
            stallSec.set("sign.z", stall.getSignZ());
            ConfigurationSection listingsSec = stallSec.createSection("listings");
            for (Map.Entry<Integer, MarketStall.StallListing> entry : stall.getListings().entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null || !entry.getValue().isValid()) continue;
                ConfigurationSection listingSec = listingsSec.createSection(String.valueOf(entry.getKey()));
                listingSec.set("price", entry.getValue().getPrice());
                listingSec.set("currency", entry.getValue().getCurrency().name());
                listingSec.set("bundle", entry.getValue().getBundleAmount());
            }
        }
    }

    private com.aegisguard.economy.CurrencyType parseCurrencyType(String raw) {
        if (raw == null || raw.isBlank()) return com.aegisguard.economy.CurrencyType.VAULT;
        try {
            return com.aegisguard.economy.CurrencyType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return com.aegisguard.economy.CurrencyType.VAULT;
        }
    }

    private Location parseLocation(String worldName, String raw) {
        if (worldName == null || worldName.isBlank() || raw == null || raw.isBlank()) return null;
        String[] split = raw.split(",");
        if (split.length < 3) return null;
        World world = Bukkit.getWorld(worldName);
        if (world == null) return null;
        try {
            double x = Double.parseDouble(split[0]);
            double y = Double.parseDouble(split[1]);
            double z = Double.parseDouble(split[2]);
            return new Location(world, x, y, z);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private String serializeLocation(Location location) {
        if (location == null) return null;
        return location.getX() + "," + location.getY() + "," + location.getZ();
    }

    // ==============================================================
    // --- ACCESSORS ---
    // ==============================================================

    @Override
    public List<Plot> getPlots(UUID owner) {
        if (owner == null) return Collections.emptyList();
        Set<Plot> set = plotsByOwner.get(owner);
        if (set == null || set.isEmpty()) return Collections.emptyList();
        return new ArrayList<>(set);
    }

    @Override
    public Plot getPlot(UUID owner, UUID plotId) {
        if (owner == null || plotId == null) return null;
        Set<Plot> set = plotsByOwner.get(owner);
        if (set == null || set.isEmpty()) return null;
        for (Plot p : set) if (p != null && plotId.equals(p.getPlotId())) return p;
        return null;
    }

    @Override
    public Collection<Plot> getAllPlots() {
        Collection<Plot> cached = allPlotsCache;
        if (cached != null && allPlotsCacheStamp == membershipStamp.get()) return cached;

        Map<UUID, Plot> byId = new HashMap<>();
        for (Set<Plot> set : plotsByOwner.values()) {
            if (set == null || set.isEmpty()) continue;
            for (Plot p : set) if (p != null) byId.put(p.getPlotId(), p);
        }
        // Stamp first, then publish: a mutation landing between the read and the
        // write leaves the cache stamped stale, so the next call just rebuilds.
        allPlotsCacheStamp = membershipStamp.get();
        allPlotsCache = List.copyOf(byId.values());
        return allPlotsCache;
    }

    @Override
    public Collection<Plot> getPlotsForSale() {
        return getAllPlots().stream().filter(Plot::isForSale).collect(Collectors.toList());
    }

    @Override
    public Collection<Plot> getPlotsForAuction() {
        return getAllPlots().stream().filter(Plot::isForAuction).collect(Collectors.toList());
    }

    @Override
    public Plot getPlotAt(Location loc) {
        if (loc == null || loc.getWorld() == null) return null;

        String world = loc.getWorld().getName();
        Set<Plot> candidates = chunkIndex.at(world, loc.getBlockX(), loc.getBlockZ());
        if (candidates == null || candidates.isEmpty()) return null;

        for (Plot p : candidates) if (p != null && p.isInside(loc)) return p;
        return null;
    }

    @Override
    public boolean isAreaOverlapping(Plot ignore, String world, int x1, int z1, int x2, int z2) {
        if (world == null || world.isEmpty()) return false;

        Map<String, Set<Plot>> worldMap = chunkIndex.worldMap(world);
        if (worldMap == null || worldMap.isEmpty()) return false;

        int minX = Math.min(x1, x2);
        int maxX = Math.max(x1, x2);
        int minZ = Math.min(z1, z2);
        int maxZ = Math.max(z1, z2);

        int cMinX = minX >> 4;
        int cMaxX = maxX >> 4;
        int cMinZ = minZ >> 4;
        int cMaxZ = maxZ >> 4;

        Set<Plot> candidates = new HashSet<>();
        for (int cx = cMinX; cx <= cMaxX; cx++) {
            for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                Set<Plot> set = worldMap.get(cx + "," + cz);
                if (set != null && !set.isEmpty()) candidates.addAll(set);
            }
        }

        for (Plot p : candidates) {
            if (p == null) continue;
            if (!world.equals(p.getWorld())) continue;
            if (ignore != null && ignore.getPlotId().equals(p.getPlotId())) continue;

            if (minX <= p.getX2() && maxX >= p.getX1() && minZ <= p.getZ2() && maxZ >= p.getZ1()) {
                return true;
            }
        }

        return false;
    }

    // ==============================================================
    // --- MODIFICATION ---
    // ==============================================================

    @Override
    public void createPlot(UUID owner, Location c1, Location c2) {
        if (owner == null || c1 == null || c2 == null || c1.getWorld() == null || c2.getWorld() == null) return;

        UUID id = UUID.randomUUID();
        String ownerName = Bukkit.getOfflinePlayer(owner).getName();

        int x1 = Math.min(c1.getBlockX(), c2.getBlockX());
        int x2 = Math.max(c1.getBlockX(), c2.getBlockX());
        int z1 = Math.min(c1.getBlockZ(), c2.getBlockZ());
        int z2 = Math.max(c1.getBlockZ(), c2.getBlockZ());

        Plot plot = new Plot(id, owner, ownerName, c1.getWorld().getName(), x1, z1, x2, z2);
        addPlot(plot);
    }

    @Override
    public void addPlot(Plot plot) {
        if (plot == null) return;
        isDirty = true;

        cachePlot(plot);
        savePlot(plot);
    }

    @Override
    public void reindexPlot(Plot plot) {
        if (plot == null) return;
        cachePlot(plot);
        isDirty = true;
    }

    @Override
    public void removePlot(UUID owner, UUID plotId) {
        removePlot(owner, plotId, null);
    }

    @Override
    public void removePlot(UUID owner, UUID plotId, Runnable afterDurableDelete) {
        if (plotId == null) return;

        Plot removedPlot;
        synchronized (ioLock) {
            // Ghost-killer: drop the id from every owner set and the chunk index.
            removedPlot = removePlotByIdEverywhere(plotId, true);
            if (config == null) config = YamlConfiguration.loadConfiguration(file);
            config.set(plotId.toString(), null);
            isDirty = true;
            // Registered inside ioLock AFTER the deletion is staged: any flush
            // that drains the queue is guaranteed to carry this delete.
            if (afterDurableDelete != null) afterFlushCallbacks.add(afterDurableDelete);
        }
        try {
            if (removedPlot != null) {
                Bukkit.getPluginManager().callEvent(new PlotDeleteEvent(removedPlot));
            }
        } finally {
            scheduleFlush();
        }
    }

    /** Deletion-completion callbacks run only after a flush succeeds. */
    private final java.util.Queue<Runnable> afterFlushCallbacks =
            new java.util.concurrent.ConcurrentLinkedQueue<>();

    /**
     * Dequeue the callbacks whose deletions this flush just wrote. Called
     * inside {@link ioLock}: registration in {@link #removePlot} also happens
     * inside ioLock after the delete is staged, so a callback only leaves the
     * queue when the same critical section carried its deletion.
     */
    private List<Runnable> drainAfterFlushCallbacks() {
        List<Runnable> drained = new ArrayList<>();
        for (Runnable callback; (callback = afterFlushCallbacks.poll()) != null; ) {
            drained.add(callback);
        }
        return drained;
    }

    private void runAfterFlushCallbacks(List<Runnable> drained) {
        for (Runnable callback : drained) {
            com.aegisguard.util.Safe.run(callback, "YMLDataStore.afterFlush");
        }
    }

    @Override
    public void removeAllPlots(UUID owner) {
        if (owner == null) return;

        List<Plot> removed = new ArrayList<>();
        synchronized (ioLock) {
            Set<Plot> set = plotsByOwner.remove(owner);
            membershipStamp.incrementAndGet();
            if (set == null) return;
            if (config == null) config = YamlConfiguration.loadConfiguration(file);
            for (Plot p : set) {
                if (p == null) continue;
                deIndexPlot(p);
                config.set(p.getPlotId().toString(), null);
                removed.add(p);
            }
            isDirty = true;
        }
        // Outside ioLock: a listener that re-enters the store must not deadlock.
        try {
            for (Plot p : removed) {
                Bukkit.getPluginManager().callEvent(new PlotDeleteEvent(p));
            }
        } finally {
            scheduleFlush();
        }
    }

    @Override
    public void addPlayerRole(Plot plot, UUID playerUUID, String role) {
        if (plot == null || playerUUID == null) return;
        isDirty = true;
        plot.setRole(playerUUID, role);
        savePlot(plot);
    }

    @Override
    public void removePlayerRole(Plot plot, UUID playerUUID) {
        if (plot == null || playerUUID == null) return;
        isDirty = true;
        plot.removeRole(playerUUID);
        savePlot(plot);
    }

    @Override
    public void changePlotOwner(Plot plot, UUID newOwner, String newOwnerName) {
        if (plot == null || newOwner == null) return;
        isDirty = true;

        UUID oldOwner = plot.getOwner();

        if (oldOwner != null && oldOwner.equals(newOwner)) {
            plot.setOwnerName(newOwnerName);
            savePlot(plot);
            return;
        }

        // Drop the old owner-set entry without de-indexing, then re-home the
        // same instance. getPlotAt keeps finding the plot across the transfer.
        removePlotByIdEverywhere(plot.getPlotId(), false);
        plot.internalSetOwner(newOwner, newOwnerName);

        // A change of hands starts the new owner clean: the previous members,
        // bans, guest passes and the old owner's named heir must not survive
        // a sale or transfer (they would keep access — or reclaim the plot).
        plot.clearPlayerAccess();
        plot.setHeir(null);

        cachePlot(plot);

        savePlot(plot);
    }

    @Override
    /**
     * Atomic bounds update: index the NEW footprint before the bounds flip, so
     * readers on other regions keep finding the plot via its old chunks until
     * the new footprint is live — no window where {@code getPlotAt} misses.
     * Old-only chunk entries are removed afterwards using the recorded
     * footprint, which also fixes stale entries left by in-place bounds
     * mutation elsewhere.
     */
    public void updatePlotBounds(Plot plot, int x1, int z1, int x2, int z2) {
        if (plot == null) return;
        synchronized (ioLock) {
            chunkIndex.rebound(plot, x1, z1, x2, z2);
            plot.setBounds(x1, z1, x2, z2);
            membershipStamp.incrementAndGet();
            savePlot(plot);
        }
    }

    @Override
    public void removeBannedPlots() {
        List<UUID> banned = new ArrayList<>();
        try {
            for (OfflinePlayer player : Bukkit.getBannedPlayers()) {
                if (player != null && player.getUniqueId() != null) banned.add(player.getUniqueId());
            }
        } catch (RuntimeException e) {
            Safe.note("YMLDataStore.removeBannedPlots", e);
            return;
        }
        // PlotDeleteEvent is synchronous. A region or async caller must not
        // fire it; the global region runs the removals (#126).
        scheduleOnGlobalRegion(() -> {
            for (UUID id : banned) removeAllPlots(id);
        });
    }

    private void scheduleOnGlobalRegion(Runnable task) {
        AegisScheduler scheduler = plugin == null ? null : plugin.scheduler();
        if (scheduler == null) {
            task.run();
            return;
        }
        AegisScheduler.DispatchResult result = scheduler.runGlobal(task);
        if (result == null) {
            // Test doubles that do not stub runGlobal.
            task.run();
            return;
        }
        if (!result.accepted()) {
            log.warn("log_storage_wipe_not_scheduled", "Banned-plot wipe was not scheduled ({RESULT})",
                    "RESULT", String.valueOf(result));
        }
    }

    private void cachePlot(Plot plot) {
        // Owner-set cleanup only. De-indexing first opens a window where
        // getPlotAt misses; reindex publishes the new footprint before dropping
        // chunks the previous footprint alone covered.
        boolean alreadyIndexed = chunkIndex.isIndexed(plot.getPlotId());
        removePlotByIdEverywhere(plot.getPlotId(), false);

        Set<Plot> ownerSet = plotsByOwner.computeIfAbsent(plot.getOwner(), k -> ConcurrentHashMap.newKeySet());
        ownerSet.add(plot);
        membershipStamp.incrementAndGet();
        if (alreadyIndexed) chunkIndex.reindex(plot);
        else chunkIndex.index(plot);
    }

    private void deIndexPlot(Plot plot) {
        chunkIndex.deindex(plot);
    }

    /**
     * @param touchChunkIndex false when the same plot is about to be re-added,
     *                         so the chunk index stays live across the move
     * @return the cached instance that was detached, or null
     */
    private Plot removePlotByIdEverywhere(UUID plotId, boolean touchChunkIndex) {
        if (plotId == null) return null;

        Plot removed = null;
        for (Map.Entry<UUID, Set<Plot>> entry : plotsByOwner.entrySet()) {
            Set<Plot> set = entry.getValue();
            if (set == null || set.isEmpty()) continue;

            Plot found = null;
            for (Plot p : set) {
                if (p != null && plotId.equals(p.getPlotId())) {
                    found = p;
                    break;
                }
            }

            if (found != null) {
                set.remove(found);
                if (touchChunkIndex) deIndexPlot(found);
                removed = found;
            }
        }
        membershipStamp.incrementAndGet();
        return removed;
    }

    // ==============================================================
    // --- MISC / CONTRACT ---
    // ==============================================================

    @Override
    public boolean isDirty() {
        return isDirty;
    }

    @Override
    public void setDirty(boolean dirty) {
        this.isDirty = dirty;
    }

    @Override public void logWildernessBlock(Location loc, String o, String n, UUID p) {}
    @Override public void revertWildernessBlocks(long t, int l) {}

    @Override
    public TriState getRoleFlagState(Plot plot, String roleName, String flagKey) {
        if (plot == null) return TriState.INHERIT;
        return plot.getRoleFlagState(roleName, flagKey);
    }

    @Override
    public void setRoleFlagState(Plot plot, String roleName, String flagKey, TriState state) {
        if (plot == null) return;
        isDirty = true;
        plot.setRoleFlagState(roleName, flagKey, state == null ? TriState.INHERIT : state);
        savePlot(plot);
    }

    @Override
    public TriState getMemberFlagState(Plot plot, UUID memberId, String flagKey) {
        if (plot == null) return TriState.INHERIT;
        return plot.getMemberFlagState(memberId, flagKey);
    }

    @Override
    public void setMemberFlagState(Plot plot, UUID memberId, String flagKey, TriState state) {
        if (plot == null) return;
        isDirty = true;
        plot.setMemberFlagState(memberId, flagKey, state == null ? TriState.INHERIT : state);
        savePlot(plot);
    }

    @Override
    public void shutdown() {
        // Disable path: one synchronous flush so a clean shutdown is durable.
        try { saveSync(); } catch (Exception t) {
            log.severe("log_storage_yml_final_save_failed", "Final YML save during shutdown failed: {ERROR}",
                    t, "ERROR", String.valueOf(t));
        }
    }
}

/** The only path from {@link YMLDataStore} to {@code plots.yml}. Tests inject a recorder. */
interface DiskWriter {
    void write(YamlConfiguration cfg, File file) throws IOException;
}
