package com.aegisguard.territory;

import com.aegisguard.util.Log;
import com.aegisguard.util.Vars;
import com.aegisguard.AegisGuard;
import com.aegisguard.economy.CurrencyType;
import com.aegisguard.economy.EconomyManager;
import com.aegisguard.economy.Payouts;
import com.aegisguard.api.events.PlotClaimEvent;
import com.aegisguard.api.events.PlotDeleteEvent;
import com.aegisguard.data.Plot;
import com.aegisguard.util.Safe;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

public final class TerritoryLifeService implements Listener {

    public record ActivityEntry(long timestamp, UUID plotId, UUID actorId, String type, String details) {}

    public record RentalOffer(double price, double deposit, int termDays) {}

    /** Zone rental deposit snapshot keyed by plotId + zone name (cross-backend). */
    public record ZoneDepositState(double listingDeposit, double heldDeposit) {}

    public static final class RentalContract {
        private final UUID plotId;
        private final UUID ownerId;
        private final UUID renterId;
        private final double rent;
        private final double deposit;
        private final int termDays;
        private final long startedAt;
        private long expiresAt;
        private boolean reminderSent;
        private boolean autoRenew;

        public RentalContract(UUID plotId, UUID ownerId, UUID renterId, double rent, double deposit,
                              int termDays, long startedAt, long expiresAt, boolean reminderSent) {
            this(plotId, ownerId, renterId, rent, deposit, termDays, startedAt, expiresAt, reminderSent, false);
        }

        public RentalContract(UUID plotId, UUID ownerId, UUID renterId, double rent, double deposit,
                              int termDays, long startedAt, long expiresAt, boolean reminderSent, boolean autoRenew) {
            this.plotId = plotId;
            this.ownerId = ownerId;
            this.renterId = renterId;
            this.rent = rent;
            this.deposit = deposit;
            this.termDays = termDays;
            this.startedAt = startedAt;
            this.expiresAt = expiresAt;
            this.reminderSent = reminderSent;
            this.autoRenew = autoRenew;
        }

        public UUID plotId() { return plotId; }
        public UUID ownerId() { return ownerId; }
        public UUID renterId() { return renterId; }
        public double rent() { return rent; }
        public double deposit() { return deposit; }
        public int termDays() { return termDays; }
        public long startedAt() { return startedAt; }
        public long expiresAt() { return expiresAt; }
        public boolean reminderSent() { return reminderSent; }
        public boolean autoRenew() { return autoRenew; }
        public void setAutoRenew(boolean autoRenew) { this.autoRenew = autoRenew; }
        void extendFrom(long base) {
            expiresAt = Math.max(base, expiresAt) + termDays * 86_400_000L;
            reminderSent = false;
        }
        public void markReminderSent() { reminderSent = true; }
    }

    public record PendingSettlement(UUID playerId, double amount, String reason, long createdAt, CurrencyType type) {
        public PendingSettlement(UUID playerId, double amount, String reason, long createdAt) {
            this(playerId, amount, reason, createdAt, CurrencyType.VAULT);
        }
    }

    public static final class DiscoveryMeta {
        private String category = "other";
        private boolean visible = true;
        private boolean featured;
        private long visits;
        private long lastVisit;

        public String category() { return category; }
        public boolean visible() { return visible; }
        public boolean featured() { return featured; }
        public long visits() { return visits; }
        public long lastVisit() { return lastVisit; }
    }

    private final AegisGuard plugin;
    private final Log log;
    private final File file;
    private final Object ioLock = new Object();
    private final Map<UUID, RentalOffer> offers = new ConcurrentHashMap<>();
    private final Map<UUID, RentalContract> contracts = new ConcurrentHashMap<>();
    private final List<ActivityEntry> activity = new ArrayList<>();
    private final Map<UUID, List<String>> notices = new ConcurrentHashMap<>();
    private final Map<UUID, Set<UUID>> favorites = new ConcurrentHashMap<>();
    private final Map<UUID, DiscoveryMeta> discovery = new ConcurrentHashMap<>();
    private final List<PendingSettlement> settlements = new ArrayList<>();
    private final Map<String, ZoneDepositState> zoneDeposits = new ConcurrentHashMap<>();
    private volatile boolean dirty;

    public TerritoryLifeService(AegisGuard plugin) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "Restore");
        this.file = new File(plugin.getDataFolder(), "territory-life.yml");
        load();
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    public void load() {
        synchronized (ioLock) {
            offers.clear();
            contracts.clear();
            activity.clear();
            notices.clear();
            favorites.clear();
            discovery.clear();
            settlements.clear();
            zoneDeposits.clear();
            if (!file.exists()) return;

            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
            ConfigurationSection offerSection = yaml.getConfigurationSection("rental-offers");
            if (offerSection != null) {
                for (String key : offerSection.getKeys(false)) {
                    UUID id = uuid(key);
                    if (id == null) continue;
                    double price = offerSection.getDouble(key + ".price", 0.0D);
                    double deposit = offerSection.getDouble(key + ".deposit", 0.0D);
                    int days = Math.max(1, offerSection.getInt(key + ".term-days", 7));
                    if (Double.isFinite(price) && price > 0.0D && Double.isFinite(deposit) && deposit >= 0.0D) {
                        offers.put(id, new RentalOffer(price, deposit, days));
                    }
                }
            }

            ConfigurationSection contractSection = yaml.getConfigurationSection("contracts");
            if (contractSection != null) {
                for (String key : contractSection.getKeys(false)) {
                    UUID plotId = uuid(key);
                    UUID ownerId = uuid(contractSection.getString(key + ".owner"));
                    UUID renterId = uuid(contractSection.getString(key + ".renter"));
                    if (plotId == null || ownerId == null || renterId == null) continue;
                    contracts.put(plotId, new RentalContract(
                            plotId, ownerId, renterId,
                            contractSection.getDouble(key + ".rent", 0.0D),
                            contractSection.getDouble(key + ".deposit", 0.0D),
                            Math.max(1, contractSection.getInt(key + ".term-days", 7)),
                            contractSection.getLong(key + ".started-at", 0L),
                            contractSection.getLong(key + ".expires-at", 0L),
                            contractSection.getBoolean(key + ".reminder-sent", false),
                            contractSection.getBoolean(key + ".auto-renew", false)
                    ));
                }
            }

            for (Map<?, ?> raw : yaml.getMapList("activity")) {
                UUID plotId = uuid(string(raw.get("plot")));
                if (plotId == null) continue;
                activity.add(new ActivityEntry(number(raw.get("time")), plotId,
                        uuid(string(raw.get("actor"))), string(raw.get("type")), string(raw.get("details"))));
            }

            ConfigurationSection noticeSection = yaml.getConfigurationSection("notices");
            if (noticeSection != null) {
                for (String key : noticeSection.getKeys(false)) {
                    UUID playerId = uuid(key);
                    if (playerId != null) notices.put(playerId, new CopyOnWriteArrayList<>(noticeSection.getStringList(key)));
                }
            }

            ConfigurationSection favoriteSection = yaml.getConfigurationSection("favorites");
            if (favoriteSection != null) {
                for (String key : favoriteSection.getKeys(false)) {
                    UUID playerId = uuid(key);
                    if (playerId == null) continue;
                    Set<UUID> ids = ConcurrentHashMap.newKeySet();
                    for (String value : favoriteSection.getStringList(key)) {
                        UUID plotId = uuid(value);
                        if (plotId != null) ids.add(plotId);
                    }
                    favorites.put(playerId, ids);
                }
            }

            ConfigurationSection discoverySection = yaml.getConfigurationSection("discovery");
            if (discoverySection != null) {
                for (String key : discoverySection.getKeys(false)) {
                    UUID plotId = uuid(key);
                    if (plotId == null) continue;
                    DiscoveryMeta meta = new DiscoveryMeta();
                    meta.category = normalizeCategory(discoverySection.getString(key + ".category", "other"));
                    meta.visible = discoverySection.getBoolean(key + ".visible", true);
                    meta.featured = discoverySection.getBoolean(key + ".featured", false);
                    meta.visits = Math.max(0L, discoverySection.getLong(key + ".visits", 0L));
                    meta.lastVisit = Math.max(0L, discoverySection.getLong(key + ".last-visit", 0L));
                    discovery.put(plotId, meta);
                }
            }

            for (Map<?, ?> raw : yaml.getMapList("pending-settlements")) {
                UUID playerId = uuid(string(raw.get("player")));
                double amount = decimal(raw.get("amount"));
                if (playerId == null || !Double.isFinite(amount) || amount <= 0.0D) continue;
                settlements.add(new PendingSettlement(playerId, amount, string(raw.get("reason")),
                        number(raw.get("time")), currencyType(raw.get("type"))));
            }

            ConfigurationSection zoneDepositSection = yaml.getConfigurationSection("zone-deposits");
            if (zoneDepositSection != null) {
                for (String key : zoneDepositSection.getKeys(false)) {
                    if (key == null || key.isBlank()) continue;
                    double listing = zoneDepositSection.getDouble(key + ".listing", 0.0D);
                    double held = zoneDepositSection.getDouble(key + ".held", 0.0D);
                    if ((!Double.isFinite(listing) || listing < 0.0D) && (!Double.isFinite(held) || held < 0.0D)) continue;
                    zoneDeposits.put(key, new ZoneDepositState(
                            Double.isFinite(listing) ? Math.max(0.0D, listing) : 0.0D,
                            Double.isFinite(held) ? Math.max(0.0D, held) : 0.0D));
                }
            }
            trimActivity();
            dirty = false;
        }
    }

    public void save() {
        synchronized (ioLock) {
            if (!dirty && file.exists()) return;
            YamlConfiguration yaml = new YamlConfiguration();
            for (Map.Entry<UUID, RentalOffer> entry : offers.entrySet()) {
                String base = "rental-offers." + entry.getKey();
                yaml.set(base + ".price", entry.getValue().price());
                yaml.set(base + ".deposit", entry.getValue().deposit());
                yaml.set(base + ".term-days", entry.getValue().termDays());
            }
            for (RentalContract contract : contracts.values()) {
                String base = "contracts." + contract.plotId();
                yaml.set(base + ".owner", contract.ownerId().toString());
                yaml.set(base + ".renter", contract.renterId().toString());
                yaml.set(base + ".rent", contract.rent());
                yaml.set(base + ".deposit", contract.deposit());
                yaml.set(base + ".term-days", contract.termDays());
                yaml.set(base + ".started-at", contract.startedAt());
                yaml.set(base + ".expires-at", contract.expiresAt());
                yaml.set(base + ".reminder-sent", contract.reminderSent());
                yaml.set(base + ".auto-renew", contract.autoRenew());
            }
            List<Map<String, Object>> activityRows = new ArrayList<>();
            for (ActivityEntry entry : activity) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("time", entry.timestamp());
                row.put("plot", entry.plotId().toString());
                if (entry.actorId() != null) row.put("actor", entry.actorId().toString());
                row.put("type", entry.type());
                row.put("details", entry.details());
                activityRows.add(row);
            }
            yaml.set("activity", activityRows);
            notices.forEach((id, values) -> yaml.set("notices." + id, new ArrayList<>(values)));
            favorites.forEach((id, values) -> yaml.set("favorites." + id,
                    values.stream().map(UUID::toString).sorted().toList()));
            discovery.forEach((id, meta) -> {
                String base = "discovery." + id;
                yaml.set(base + ".category", meta.category);
                yaml.set(base + ".visible", meta.visible);
                yaml.set(base + ".featured", meta.featured);
                yaml.set(base + ".visits", meta.visits);
                yaml.set(base + ".last-visit", meta.lastVisit);
            });
            List<Map<String, Object>> settlementRows = new ArrayList<>();
            for (PendingSettlement settlement : settlements) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("player", settlement.playerId().toString());
                row.put("amount", settlement.amount());
                row.put("reason", settlement.reason());
                row.put("time", settlement.createdAt());
                row.put("type", settlement.type().name());
                settlementRows.add(row);
            }
            yaml.set("pending-settlements", settlementRows);
            for (Map.Entry<String, ZoneDepositState> entry : zoneDeposits.entrySet()) {
                String base = "zone-deposits." + entry.getKey();
                yaml.set(base + ".listing", entry.getValue().listingDeposit());
                yaml.set(base + ".held", entry.getValue().heldDeposit());
            }
            if (!atomicSave(yaml.saveToString())) {
                throw new IllegalStateException("Failed to durably save territory-life.yml");
            }
            dirty = false;
        }
    }

    /**
     * Refund escrow a staff restore is about to overwrite, then clear it.
     * Auction bids are released separately under the auction lock. This covers
     * the full-plot rental deposit and zone deposits, including a zone whose
     * term has expired but whose deposit is still held. Listing offers stay so
     * the restore can rewrite them (#116).
     */
    public void releaseEscrowForRestore(Plot plot, boolean economy, boolean zones) {
        if (plot == null) return;
        if (economy) {
            // Remove first. The rental-expiry task refunds the contract it removes;
            // refunding a contract we merely read pays the deposit twice on Folia.
            RentalContract contract = removeContract(plot.getPlotId());
            if (contract != null) {
                refundDeposit(contract, "Rental deposit released by staff restore");
            }
            plot.clearRenter();
        }
        if (!zones || plot.getZones() == null) return;
        for (com.aegisguard.data.Zone zone : plot.getZones()) {
            if (zone == null) continue;
            UUID renter = zone.getStoredRenter();
            ZoneDepositState indexed = zoneDeposit(plot.getPlotId(), zone.getName());
            double indexedHeld = indexed == null ? 0.0D : indexed.heldDeposit();
            double held = Math.max(zone.getHeldDeposit(), indexedHeld);
            if (held > 0.0D && renter == null) {
                log.warn("log_restore_zone_deposit_held",
                        "Zone {ZONE} on plot {PLOT} holds {HELD} with no renter; leaving the deposit in place.",
                        "ZONE", zone.getName(), "PLOT", String.valueOf(plot.getPlotId()),
                        "HELD", money(held));
                continue;
            }
            zone.takeHeldDeposit();
            clearZoneDeposit(plot.getPlotId(), zone.getName());
            if (renter != null && held > 0.0D) {
                OfflinePlayer player = Bukkit.getOfflinePlayer(renter);
                if (plugin.vault() != null && plugin.vault().deposit(player, held)) {
                    queueNoticeKey(renter, "rental_deposit_refunded",
                            "&aRental deposit refunded: &6{AMOUNT}&a.",
                            Vars.of("AMOUNT", money(held)));
                } else {
                    addSettlement(renter, held, "Zone deposit released by staff restore");
                }
            }
            zone.evict();
        }
    }

    /**
     * Reconcile auxiliary rental and deposit indexes after a snapshot restore.
     * Listings (offer price, zone listing deposit) may be rewritten. The contract,
     * renter, and held deposit are escrow and are never rebuilt from the snapshot.
     * Callers that overwrite economy or zones refund that escrow first via
     * {@link #releaseEscrowForRestore} (#116).
     */
    public void synchronizeRestoredPlot(Plot plot, boolean economy, boolean zones) {
        if (plot == null) return;
        UUID plotId = plot.getPlotId();
        if (economy) {
            if (plot.isForRent() && plot.getRentPrice() > 0D) {
                RentalOffer previous = getOffer(plotId, plot.getRentPrice(), 7);
                setOffer(plotId, plot.getRentPrice(), previous.deposit(), previous.termDays());
            } else {
                clearOffer(plotId);
            }
            if (plot.getCurrentRenter() != null) plot.clearRenter();
            removeContract(plotId);
        }
        if (zones) {
            String prefix = plotId + ":";
            Set<String> kept = new HashSet<>();
            for (com.aegisguard.data.Zone zone : plot.getZones()) {
                if (zone == null) continue;
                String key = zoneDepositKey(plotId, zone.getName());
                ZoneDepositState indexed = key == null ? null : zoneDeposits.get(key);
                double indexedHeld = indexed == null ? 0.0D : indexed.heldDeposit();
                double held = Math.max(zone.getHeldDeposit(), indexedHeld);
                // No payer means the deposit could not be refunded. Replacing the
                // index with zero would destroy it.
                if (held > 0.0D && zone.getStoredRenter() == null) {
                    if (key != null) kept.add(key);
                    log.warn("log_restore_zone_index_held",
                            "Zone deposit index {KEY} still holds {HELD} with no renter; leaving it in place.",
                            "KEY", key, "HELD", money(held));
                    continue;
                }
                zone.clearHeldDeposit();
                if (zone.getStoredRenter() != null) zone.setRentState(null, 0L);
                if (key != null) kept.add(key);
                rememberZoneDeposit(plotId, zone.getName(), zone.getDeposit(), 0.0D);
            }
            zoneDeposits.keySet().removeIf(key -> {
                if (key == null || !key.startsWith(prefix) || kept.contains(key)) return false;
                ZoneDepositState state = zoneDeposits.get(key);
                return state == null || state.heldDeposit() <= 0.0D;
            });
            dirty = true;
        }
    }

    private static String zoneDepositKey(UUID plotId, String zoneName) {
        if (plotId == null || zoneName == null || zoneName.isBlank()) return null;
        return plotId + ":" + zoneName;
    }

    public void rememberZoneDeposit(UUID plotId, String zoneName, double listingDeposit, double heldDeposit) {
        String key = zoneDepositKey(plotId, zoneName);
        if (key == null) return;
        zoneDeposits.put(key, new ZoneDepositState(Math.max(0.0D, listingDeposit), Math.max(0.0D, heldDeposit)));
        dirty = true;
    }

    public void clearZoneDeposit(UUID plotId, String zoneName) {
        String key = zoneDepositKey(plotId, zoneName);
        if (key == null) return;
        if (zoneDeposits.remove(key) != null) dirty = true;
    }

    public ZoneDepositState zoneDeposit(UUID plotId, String zoneName) {
        String key = zoneDepositKey(plotId, zoneName);
        return key == null ? null : zoneDeposits.get(key);
    }

    /** Apply remembered deposits onto an in-memory zone (SQL backends). */
    public void applyZoneDeposit(UUID plotId, com.aegisguard.data.Zone zone) {
        if (zone == null) return;
        ZoneDepositState state = zoneDeposit(plotId, zone.getName());
        if (state == null) return;
        if (state.listingDeposit() > 0.0D) zone.setDeposit(state.listingDeposit());
        if (state.heldDeposit() > 0.0D) zone.setHeldDeposit(state.heldDeposit());
    }

    public RentalOffer getOffer(UUID plotId, double fallbackPrice, int fallbackDays) {
        RentalOffer offer = plotId == null ? null : offers.get(plotId);
        return offer != null ? offer : new RentalOffer(fallbackPrice, 0.0D, Math.max(1, fallbackDays));
    }

    /** Exact offer lookup for snapshot capture; unlike getOffer, this never fabricates a fallback. */
    public RentalOffer offer(UUID plotId) { return plotId == null ? null : offers.get(plotId); }

    /** Replace the complete external rental state from a validated snapshot payload. */
    public void restoreRentalState(UUID plotId, RentalOffer offer, RentalContract contract) {
        if (plotId == null) throw new IllegalArgumentException("Plot ID is required");
        if (contract != null && !plotId.equals(contract.plotId())) {
            throw new IllegalArgumentException("Rental contract belongs to a different plot");
        }
        synchronized (ioLock) {
            if (offer == null) offers.remove(plotId); else offers.put(plotId, offer);
            if (contract == null) contracts.remove(plotId); else contracts.put(plotId, contract);
            dirty = true;
        }
    }

    public void setOffer(UUID plotId, double price, double deposit, int termDays) {
        if (plotId == null || !Double.isFinite(price) || price <= 0.0D || !Double.isFinite(deposit) || deposit < 0.0D) return;
        offers.put(plotId, new RentalOffer(price, deposit, Math.max(1, termDays)));
        dirty = true;
    }

    public void clearOffer(UUID plotId) {
        if (plotId != null && offers.remove(plotId) != null) dirty = true;
    }

    public RentalContract activateContract(UUID plotId, UUID ownerId, UUID renterId, RentalOffer offer, long expiresAt) {
        if (plotId == null || ownerId == null || renterId == null || offer == null) return null;
        RentalContract contract = new RentalContract(plotId, ownerId, renterId, offer.price(), offer.deposit(),
                offer.termDays(), System.currentTimeMillis(), expiresAt, false);
        contracts.put(plotId, contract);
        dirty = true;
        return contract;
    }

    public RentalContract contract(UUID plotId) { return plotId == null ? null : contracts.get(plotId); }

    public List<RentalContract> contracts() { return List.copyOf(contracts.values()); }

    public void renew(UUID plotId) {
        if (plotId == null) return;
        Plot plot = plugin.store() == null ? null : plugin.store().getPlotById(plotId);
        commitRenewal(plotId, plot, System.currentTimeMillis());
    }

    /** Manual renew. Extends the contract and the plot end time together, then persists the plot. */
    public void renew(Plot plot) {
        if (plot == null) return;
        commitRenewal(plot.getPlotId(), plot, System.currentTimeMillis());
    }

    private void commitRenewal(UUID plotId, Plot plot, long now) {
        RentalContract contract = plotId == null ? null : contracts.get(plotId);
        if (contract == null) return;
        RentalRenewal.apply(contract, plot, now);
        dirty = true;
        if (plot != null && plugin.store() != null) plugin.store().savePlot(plot);
    }

    /** Mark dirty so the next save persists in-memory mutations (e.g. auto-renew toggle). */
    public void touch() { dirty = true; }

    public List<PendingSettlement> settlementsFor(UUID playerId) {
        if (playerId == null) return List.of();
        synchronized (ioLock) {
            return settlements.stream().filter(s -> playerId.equals(s.playerId())).toList();
        }
    }

    /**
     * Attempt Vault auto-renew for contracts that opted in and are at/past expiry.
     * Returns the number of contracts successfully renewed.
     */
    public int processAutoRenewals() {
        return processAutoRenewals(System.currentTimeMillis());
    }

    /**
     * Auto-renew using {@code now} so the extension and the expiry pass in the same tick
     * compare against one clock. A paid renewal updates the plot end time before it returns.
     */
    public int processAutoRenewals(long now) {
        if (!plugin.getConfig().getBoolean("full_plot_renting.auto_renew.enabled", true)) return 0;
        if (plugin.vault() == null) return 0;
        Collection<Plot> plots = plugin.store() == null ? List.of() : plugin.store().getAllPlots();
        RentalRenewal.Result result = RentalRenewal.autoRenew(
                contracts.values(), plots, vaultLedger(), now, this::saveRenewedPlot);
        if (result.renewed() > 0) dirty = true;
        for (RentalRenewal.Notice notice : result.notices()) {
            queueNoticeKey(notice.playerId(), notice.key(), notice.fallback(), notice.placeholders());
        }
        for (RentalRenewal.QueuedSettlement settlement : result.settlements()) {
            addSettlement(settlement.playerId(), settlement.amount(), settlement.reason());
        }
        return result.renewed();
    }

    private void saveRenewedPlot(Plot plot) {
        if (plot != null && plugin.store() != null) plugin.store().savePlot(plot);
    }

    private RentalRenewal.Ledger vaultLedger() {
        return new RentalRenewal.Ledger() {
            @Override public boolean has(UUID playerId, double amount) {
                return plugin.vault().has(Bukkit.getOfflinePlayer(playerId), amount);
            }
            @Override public boolean charge(UUID playerId, double amount) {
                return plugin.vault().charge(Bukkit.getOfflinePlayer(playerId), amount);
            }
            @Override public boolean deposit(UUID playerId, double amount) {
                return plugin.vault().deposit(Bukkit.getOfflinePlayer(playerId), amount);
            }
        };
    }

    public RentalContract removeContract(UUID plotId) {
        RentalContract removed = plotId == null ? null : contracts.remove(plotId);
        if (removed != null) dirty = true;
        return removed;
    }

    /**
     * Refund full-plot and zone deposits, evict renters, and clear the rental
     * offer before ownership changes hands. Shared by player transfers and the
     * staff setowner tool so no path can orphan a tenant's money.
     */
    public void settleTenants(@org.jetbrains.annotations.Nullable com.aegisguard.data.Plot plot,
                              @org.jetbrains.annotations.Nullable UUID actorId) {
        if (plot == null) return;
        String plotName = plot.getPlotName() == null || plot.getPlotName().isBlank()
                ? "Plot" : plot.getPlotName();
        RentalContract contract = contract(plot.getPlotId());
        if (contract != null) {
            refundDeposit(contract, "Plot transfer deposit refund");
            removeContract(plot.getPlotId());
            queueNoticeKey(contract.renterId(), "transfer_renter_cleared",
                    "&eYour rental on &f{PLOT} &eended because ownership transferred.",
                    Vars.of("PLOT", plotName));
        }
        if (plot.getZones() != null) {
            for (com.aegisguard.data.Zone zone : plot.getZones()) {
                if (zone == null || !zone.isRented()) continue;
                UUID renter = zone.getRenter();
                double held = zone.takeHeldDeposit();
                if (renter != null && held > 0.0D) {
                    if (plugin.vault() == null
                            || !plugin.vault().deposit(Bukkit.getOfflinePlayer(renter), held)) {
                        addSettlement(renter, held, "Zone deposit refund on plot transfer");
                    }
                }
                zone.evict();
                if (renter != null) {
                    queueNoticeKey(renter, "transfer_zone_renter_cleared",
                            "&eYour zone rental on &f{PLOT} &eended because ownership transferred.",
                            Vars.of("PLOT", plotName));
                }
            }
        }
        plot.clearRenter();
        clearOffer(plot.getPlotId());
        logKey(plot.getPlotId(), actorId, "OWNERSHIP_TRANSFER_SETTLE",
                "activity_detail_transfer_settle",
                "Cleared rentals/deposits before ownership transfer.", Vars.of());
    }

    public void refundDeposit(RentalContract contract, String reason) {
        if (contract == null || contract.deposit() <= 0.0D) return;
        if (Payouts.payOrQueue(plugin, contract.renterId(), contract.deposit(), reason)) {
            queueNoticeKey(contract.renterId(), "rental_deposit_refunded",
                    "&aRental deposit refunded: &6{AMOUNT}&a.",
                    Vars.of("AMOUNT", money(contract.deposit())));
        }
    }

    public void addSettlement(UUID playerId, double amount, String reason) {
        addSettlement(playerId, amount, reason, CurrencyType.VAULT);
    }

    public void addSettlement(UUID playerId, double amount, String reason, CurrencyType type) {
        if (playerId == null || !Double.isFinite(amount) || amount <= 0.0D) return;
        synchronized (ioLock) {
            settlements.add(new PendingSettlement(playerId, amount, safe(reason), System.currentTimeMillis(),
                    type == null ? CurrencyType.VAULT : type));
            dirty = true;
        }
        plugin.console().warning("log_settlement_queued",
                "Queued pending economy settlement of {AMOUNT} for {PLAYER}: {REASON}",
                "AMOUNT", money(amount),
                "PLAYER", String.valueOf(playerId),
                "REASON", reason == null ? "" : reason);
    }

    /** Admin / scheduled retry of every pending settlement. */
    public int retrySettlements() {
        return retrySettlements(null);
    }

    /**
     * Retry pending Vault settlements.
     * @param playerId when non-null, only that player's settlements are retried
     */
    public int retrySettlementsFor(UUID playerId) {
        return retrySettlements(playerId);
    }

    private int retrySettlements(UUID playerId) {
        int settled = 0;
        List<Runnable> deliveries = new ArrayList<>();
        synchronized (ioLock) {
            var iterator = settlements.iterator();
            while (iterator.hasNext()) {
                PendingSettlement settlement = iterator.next();
                if (playerId != null && !playerId.equals(settlement.playerId())) continue;
                if (settlement.type() == CurrencyType.VAULT) {
                    if (plugin.vault() != null && plugin.vault().deposit(
                            Bukkit.getOfflinePlayer(settlement.playerId()), settlement.amount())) {
                        iterator.remove();
                        settled++;
                        queueNotice(settlement.playerId(), settlementDeliveredNotice(settlement));
                        dirty = true;
                    }
                    continue;
                }
                // Non-Vault currencies mutate the player (XP, items) and must
                // run on the recipient's region thread; on Folia this retry can
                // arrive from a global task. The entry is claimed here and
                // re-queued if the entity-thread deposit fails, so concurrent
                // retries cannot pay it twice.
                Player online = Bukkit.getPlayer(settlement.playerId());
                if (online == null || plugin.eco() == null) continue;
                iterator.remove();
                settled++;
                dirty = true;
                deliveries.add(() -> deliverOnEntityThread(online, settlement));
            }
        }
        for (Runnable delivery : deliveries) delivery.run();
        return settled;
    }

    private void deliverOnEntityThread(Player player, PendingSettlement settlement) {
        plugin.runEntity(player, () -> {
            boolean paid = plugin.eco() != null
                    && plugin.eco().depositChecked(player, settlement.amount(), settlement.type());
            if (paid) {
                queueNotice(settlement.playerId(), settlementDeliveredNotice(settlement));
                synchronized (ioLock) { dirty = true; }
            } else {
                synchronized (ioLock) { settlements.add(settlement); dirty = true; }
            }
        });
    }

    public List<PendingSettlement> settlements() {
        synchronized (ioLock) { return List.copyOf(settlements); }
    }

    private String settlementDeliveredNotice(PendingSettlement settlement) {
        String formatted = plugin.eco() != null
                ? plugin.eco().format(settlement.amount(), settlement.type())
                : EconomyManager.formatPlain(settlement.amount());
        String fallback = "&aA pending payment of &6" + formatted + " &ahas been delivered.";
        Player online = Bukkit.getPlayer(settlement.playerId());
        if (online == null || plugin.codex() == null) return fallback;
        String localized = plugin.codex().tr(online, "settlement_delivered",
                Vars.of("AMOUNT", formatted));
        if (localized == null || localized.isBlank() || localized.equals("settlement_delivered")) return fallback;
        return localized;
    }

    public void log(UUID plotId, UUID actorId, String type, String details) {
        if (plotId == null || !plugin.getConfig().getBoolean("territory_activity.enabled", true)) return;
        synchronized (ioLock) {
            activity.add(new ActivityEntry(System.currentTimeMillis(), plotId, actorId,
                    safe(type).toUpperCase(Locale.ROOT), safe(details)));
            trimActivity();
            dirty = true;
        }
    }

    /**
     * Records activity with a localizable details template. TYPE remains a program ID;
     * details are encoded for viewer-language resolution at display time.
     */
    public void logKey(UUID plotId, UUID actorId, String type, String detailsKey,
                       String englishFallback, Map<String, String> placeholders) {
        log(plotId, actorId, type, ActivityText.encode(detailsKey, placeholders, englishFallback));
    }

    public List<ActivityEntry> activity(UUID plotId, int limit) {
        return activity(plotId, null, limit);
    }

    /**
     * Latest entries for a plot, newest first, optionally restricted to a set
     * of activity types. The type filter runs BEFORE the cap so a filtered
     * view still finds older matching entries.
     */
    public List<ActivityEntry> activity(UUID plotId, java.util.Set<String> types, int limit) {
        synchronized (ioLock) {
            return activity.stream()
                    .filter(entry -> plotId == null || plotId.equals(entry.plotId()))
                    .filter(entry -> types == null || types.contains(entry.type()))
                    .sorted(Comparator.comparingLong(ActivityEntry::timestamp).reversed())
                    .limit(Math.max(1, limit)).toList();
        }
    }

    public void queueNotice(UUID playerId, String message) {
        if (playerId == null || message == null || message.isBlank()) return;
        Player online = Bukkit.getPlayer(playerId);
        if (online != null && online.isOnline()) {
            plugin.runMain(online, () -> online.sendMessage(color(message)));
            return;
        }
        notices.computeIfAbsent(playerId, ignored -> new CopyOnWriteArrayList<>()).add(message);
        dirty = true;
    }

    public void queueNoticeKey(UUID playerId, String key, String fallback, Map<String, String> placeholders) {
        if (playerId == null) return;
        Map<String, String> ph = placeholders == null ? Vars.of() : placeholders;
        Player online = Bukkit.getPlayer(playerId);
        String message = null;
        if (plugin.codex() != null) {
            message = Safe.get(() -> (online != null && online.isOnline())
                    ? plugin.codex().tr(online, key, ph)
                    : plugin.codex().tr(key, ph), null, "TerritoryLifeService.message");
        }
        if (message == null || message.isBlank() || message.equals(key)) {
            message = fallback == null ? "" : fallback;
            for (Map.Entry<String, String> entry : ph.entrySet()) {
                message = message.replace("{" + entry.getKey() + "}",
                        entry.getValue() == null ? "" : entry.getValue());
            }
        }
        queueNotice(playerId, message);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        // Non-Vault settlements can only deliver while the player is online.
        retrySettlements(event.getPlayer().getUniqueId());
        List<String> pending = notices.remove(event.getPlayer().getUniqueId());
        if (pending == null || pending.isEmpty()) return;
        dirty = true;
        for (String message : pending) event.getPlayer().sendMessage(color(message));
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlotClaim(PlotClaimEvent event) {
        String world = event.getWorldName() == null ? "" : event.getWorldName();
        logKey(event.getPlotId(), event.getPlayerId(), "PLOT_CLAIMED",
                "activity_detail_plot_claimed",
                "Territory claimed in " + world + ".",
                Vars.of("WORLD", world));
    }

    @EventHandler
    public void onPlotDelete(PlotDeleteEvent event) {
        RentalContract contract = removeContract(event.getPlotId());
        refundDeposit(contract, "Deposit after plot deletion");
        if (contract != null) {
            queueNoticeKey(contract.renterId(), "rental_ended_plot_deleted",
                    "&eYour rental ended because the plot was deleted.",
                    Vars.of());
        }
        // Zone tenants hold deposits on the deleted plot too — refund and clear
        // them or the money disappears with the zones.
        if (event.getPlot() != null && event.getPlot().getZones() != null) {
            for (com.aegisguard.data.Zone zone : event.getPlot().getZones()) {
                if (zone == null) continue;
                UUID renter = zone.getRenter();
                double held = zone.takeHeldDeposit();
                if (renter != null && held > 0.0D) {
                    OfflinePlayer renterOffline = Bukkit.getOfflinePlayer(renter);
                    if (plugin.vault() != null && plugin.vault().deposit(renterOffline, held)) {
                        queueNoticeKey(renter, "rental_deposit_refunded",
                                "&aRental deposit refunded: &6{AMOUNT}&a.",
                                Vars.of("AMOUNT", money(held)));
                    } else {
                        addSettlement(renter, held, "Zone deposit after plot deletion");
                    }
                    queueNoticeKey(renter, "rental_ended_plot_deleted",
                            "&eYour rental ended because the plot was deleted.",
                            Vars.of());
                }
                clearZoneDeposit(event.getPlotId(), zone.getName());
            }
        }
        clearOffer(event.getPlotId());
        // Auction escrow survives the plot object being deleted unless it is
        // refunded here — every removal path (unclaim, staff delete, upkeep,
        // ban wipe, claim merge) fires this event, so this covers them all.
        if (event.getPlot() != null) {
            if (plugin.plotEscrow() != null) {
                plugin.plotEscrow().refundAuctionAfterDeletion(event.getPlot());
            } else if (plugin.auctions() != null) {
                plugin.auctions().refundEscrowForDeletion(event.getPlot(),
                        "Auction escrow after plot deletion");
            }
        }
        logKey(event.getPlotId(), null, "PLOT_DELETED",
                "activity_detail_plot_deleted", "Territory removed.", Vars.of());
    }

    public DiscoveryMeta discovery(UUID plotId) {
        if (plotId == null) return new DiscoveryMeta();
        return discovery.computeIfAbsent(plotId, ignored -> new DiscoveryMeta());
    }

    public void setCategory(UUID plotId, String category) {
        if (plotId == null) return;
        discovery(plotId).category = normalizeCategory(category);
        dirty = true;
    }

    public void setVisible(UUID plotId, boolean visible) {
        if (plotId == null) return;
        discovery(plotId).visible = visible;
        dirty = true;
    }

    public void setFeatured(UUID plotId, boolean featured) {
        if (plotId == null) return;
        discovery(plotId).featured = featured;
        dirty = true;
    }

    public void recordVisit(UUID plotId, UUID visitorId) {
        if (plotId == null) return;
        DiscoveryMeta meta = discovery(plotId);
        meta.visits++;
        meta.lastVisit = System.currentTimeMillis();
        if (plugin.getConfig().getBoolean("territory_activity.log_visits", false)) {
            logKey(plotId, visitorId, "VISIT", "activity_detail_visit",
                    "Plot visited through discovery or travel.", Vars.of());
        }
        if (plugin.horizons() != null) {
            plugin.store().getAllPlots().stream()
                    .filter(plot -> plotId.equals(plot.getPlotId()))
                    .findFirst()
                    .ifPresent(plot -> plugin.horizons().recordVisit(plot, visitorId));
        }
        dirty = true;
    }

    public boolean toggleFavorite(UUID playerId, UUID plotId) {
        if (playerId == null || plotId == null) return false;
        Set<UUID> values = favorites.computeIfAbsent(playerId, ignored -> ConcurrentHashMap.newKeySet());
        boolean added = values.add(plotId);
        if (!added) values.remove(plotId);
        dirty = true;
        return added;
    }

    public boolean isFavorite(UUID playerId, UUID plotId) {
        Set<UUID> values = favorites.get(playerId);
        return values != null && values.contains(plotId);
    }

    public void markReminderSent(UUID plotId) {
        RentalContract contract = contracts.get(plotId);
        if (contract != null) {
            contract.markReminderSent();
            dirty = true;
        }
    }

    public boolean isDirty() { return dirty; }

    private void trimActivity() {
        int max = Math.max(100, plugin.getConfig().getInt("territory_activity.max_entries", 5000));
        if (activity.size() <= max) return;
        activity.sort(Comparator.comparingLong(ActivityEntry::timestamp));
        activity.subList(0, activity.size() - max).clear();
    }

    private boolean atomicSave(String content) {
        try {
            Files.createDirectories(file.toPath().getParent());
            var temp = file.toPath().resolveSibling(file.getName() + ".tmp");
            Files.writeString(temp, content, StandardCharsets.UTF_8);
            try {
                Files.move(temp, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temp, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException error) {
            plugin.console().severe("log_territory_life_save_failed",
                    "Failed to save territory-life.yml: {ERROR}",
                    "ERROR", error.getMessage() == null ? "" : error.getMessage());
            return false;
        }
    }

    private static UUID uuid(String value) {
        try { return value == null || value.isBlank() ? null : UUID.fromString(value); }
        catch (IllegalArgumentException ignored) { return null; }
    }

    private static String string(Object value) { return value == null ? "" : String.valueOf(value); }
    private static long number(Object value) { return value instanceof Number number ? number.longValue() : 0L; }
    private static double decimal(Object value) { return value instanceof Number number ? number.doubleValue() : 0.0D; }
    private static String safe(String value) { return value == null || value.isBlank() ? "unknown" : value; }

    /** Money text for notices and logs — never a raw double (#231). */
    private String money(double amount) {
        return plugin.eco() != null ? plugin.eco().formatMoney(amount)
                : EconomyManager.formatPlain(amount);
    }

    private static CurrencyType currencyType(Object value) {
        if (value == null) return CurrencyType.VAULT;
        try {
            return CurrencyType.valueOf(String.valueOf(value).trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return CurrencyType.VAULT;
        }
    }
    private static String normalizeCategory(String value) {
        String normalized = safe(value).toLowerCase(Locale.ROOT).replace(' ', '_');
        return normalized.matches("[a-z0-9_-]{1,24}") ? normalized : "other";
    }
    private static String color(String value) { return ChatColor.translateAlternateColorCodes('&', value); }
}
