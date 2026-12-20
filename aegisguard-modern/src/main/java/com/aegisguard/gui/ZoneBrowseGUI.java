package com.aegisguard.gui;

import com.aegisguard.util.Vars;
import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.data.Zone;
import com.aegisguard.economy.ChargeMode;
import com.aegisguard.economy.CurrencyType;
import com.aegisguard.groups.PlotGroup;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import com.aegisguard.util.Safe;

public class ZoneBrowseGUI {

    private final AegisGuard plugin;

    public ZoneBrowseGUI(AegisGuard plugin) {
        this.plugin = plugin;
    }

    public static class ZoneBrowseHolder implements InventoryHolder {
        private final Plot plot;
        private final List<String> zoneNames;
        private final String returnTo;

        public ZoneBrowseHolder(Plot plot, List<String> zoneNames) {
            this(plot, zoneNames, MarketNav.MAIN);
        }

        public ZoneBrowseHolder(Plot plot, List<String> zoneNames, String returnTo) {
            this.plot = plot;
            this.zoneNames = zoneNames == null ? new ArrayList<>() : zoneNames;
            this.returnTo = MarketNav.normalize(returnTo);
        }

        public Plot getPlot() {
            return plot;
        }

        public List<String> getZoneNames() {
            return zoneNames;
        }

        public String getReturnTo() {
            return returnTo;
        }

        @Override
        public Inventory getInventory() {
            return null;
        }
    }

    public void open(Player player) {
        if (player == null) return;
        Plot plot = plugin.store().getPlotAt(player.getLocation());
        if (plot == null) {
            plugin.gui().openMain(player);
            return;
        }
        open(player, plot, MarketNav.MAIN);
    }

    public void open(Player player, Plot plot) {
        open(player, plot, MarketNav.MAIN);
    }

    public void open(Player player, Plot plot, String returnTo) {
        if (player == null || plot == null) return;

        String title = plugin.gui().title(player, "zone_browse_title", "&2Available Zones");
        List<Zone> zones = getBrowsableZones(plot, player);
        List<String> zoneNames = new ArrayList<>();
        for (Zone zone : zones) {
            zoneNames.add(zone.getName());
        }

        Inventory inv = Bukkit.createInventory(new ZoneBrowseHolder(plot, zoneNames, returnTo), 54, title);

        ItemStack filler = GUIManager.getFiller();
        for (int i = 45; i < 54; i++) {
            inv.setItem(i, filler);
        }

        if (zones.isEmpty()) {
            inv.setItem(22, GUIManager.createItem(
                    Material.BARRIER,
                    tr(player, "zone_browse_none_title", "&cNo Zones Available"),
                    trList(player, "zone_browse_none_lore", List.of(
                            "&7This plot has no rentable zones right now.",
                            "&7Check back later or ask the owner."
                    ))
            ));
        } else {
            int slot = 0;
            for (Zone zone : zones) {
                if (slot >= 45) break;

                boolean rented = zone.isRented();
                boolean mine = zone.isRentedBy(player.getUniqueId());
                boolean listed = zone.isListedForRent() && !rented;

                Material icon = mine ? Material.GOLD_BLOCK : listed ? Material.EMERALD : Material.IRON_BARS;
                String status = mine
                        ? tr(player, "zone_browse_status_yours", "&aYour rental")
                        : listed
                        ? tr(player, "zone_status_listed", "&eListed")
                        : tr(player, "zone_browse_status_occupied", "&cOccupied");

                List<String> lore = new ArrayList<>();
                lore.add(GUIManager.color(tr(player, "zone_lore_status", "&7Status: &f{STATUS}")
                        .replace("{STATUS}", status)));
                lore.add(GUIManager.color(tr(player, "zone_lore_dimensions", "&7Size: &f{WIDTH}x{HEIGHT}x{DEPTH}")
                        .replace("{WIDTH}", String.valueOf(zone.getWidth()))
                        .replace("{HEIGHT}", String.valueOf(zone.getHeight()))
                        .replace("{DEPTH}", String.valueOf(zone.getDepth()))));
                lore.add(GUIManager.color(tr(player, "zone_lore_price", "&7Price: &6{PRICE}")
                        .replace("{PRICE}", plugin.eco().format(zone.getRentPrice(), CurrencyType.VAULT))));

                if (rented) {
                    OfflinePlayer renter = Bukkit.getOfflinePlayer(zone.getRenter());
                    String renterName = renter.getName() != null ? renter.getName() : tr(player, "label_unknown", "Unknown");
                    lore.add(GUIManager.color(tr(player, "zone_lore_tenant", "&7Tenant: &f{TENANT}")
                            .replace("{TENANT}", renterName)));
                    lore.add(GUIManager.color(tr(player, "zone_lore_expires", "&7Expires: &f{TIME}")
                            .replace("{TIME}", zone.getRemainingTimeFormatted())));
                }

                lore.add(" ");
                lore.add(GUIManager.color(tr(player, "zone_browse_action_preview", "&eLeft-Click: &7Preview this zone")));
                if (mine) {
                    lore.add(GUIManager.color(tr(player, "zone_browse_action_manage", "&aRight-Click: &7Manage this room")));
                    lore.add(GUIManager.color(tr(player, "zone_browse_action_extend", "&eShift-Right: &7Extend this rental")));
                } else if (listed) {
                    lore.add(GUIManager.color(tr(player, "zone_browse_action_rent", "&aRight-Click: &7Rent this zone")));
                } else {
                    lore.add(GUIManager.color(tr(player, "zone_browse_action_unavailable", "&8Right-Click: &7Currently unavailable")));
                }

                inv.setItem(slot++, GUIManager.createItem(
                        icon,
                        tr(player, "zone_item_name", "&b{ZONE}").replace("{ZONE}", safeZoneName(zone)),
                        lore
                ));
            }
        }

        inv.setItem(45, GUIManager.createItem(
                Material.ARROW,
                tr(player, "button_back", "&fBack"),
                trList(player, "back_lore", List.of("&7Return to the previous page."))
        ));
        inv.setItem(49, GUIManager.createItem(
                Material.COMPASS,
                tr(player, "button_refresh", "&bRefresh"),
                trList(player, "refresh_lore", List.of("&7Reload this menu."))
        ));
        inv.setItem(53, GUIManager.createItem(
                Material.BARRIER,
                tr(player, "button_exit", "&cClose"),
                trList(player, "exit_lore", List.of("&7Close this menu."))
        ));

        player.openInventory(inv);
        plugin.effects().playMenuOpen(player);
    }

    public void handleClick(Player player, InventoryClickEvent e, ZoneBrowseHolder holder) {
        e.setCancelled(true);
        if (e.getCurrentItem() == null) return;
        int rawSlot = e.getRawSlot();
        if (rawSlot < 0 || rawSlot >= e.getInventory().getSize()) return;

        int slot = rawSlot;
        Plot plot = holder.getPlot();
        if (plot == null) return;

        if (slot == 45) {
            plugin.effects().playMenuFlip(player);
            MarketNav.back(plugin, player, holder.getReturnTo(), plot);
            return;
        }

        if (slot == 49) {
            open(player, plot, holder.getReturnTo());
            return;
        }

        if (slot == 53) {
            player.closeInventory();
            plugin.effects().playMenuClose(player);
            return;
        }

        if (slot < 0 || slot >= 45) return;
        if (slot >= holder.getZoneNames().size()) return;

        Zone zone = plot.getZone(holder.getZoneNames().get(slot));
        if (zone == null) {
            plugin.effects().playError(player);
            open(player, plot, holder.getReturnTo());
            return;
        }

        if (e.getClick().isLeftClick() && !e.isShiftClick()) {
            if (zone.getTeleportLocation() != null) {
                var result = plugin.safeTravel().travel(player, zone.getTeleportLocation(),
                        com.aegisguard.travel.SafeTravelService.Kind.ZONE);
                if (!result.isSuccess()) return;
                plugin.effects().playMenuFlip(player);
            }
            return;
        }

        if (!GuiClicks.alternate(e) && !GuiClicks.destructive(e)) return;

        if (zone.isRented()) {
            if (!zone.isRentedBy(player.getUniqueId())) {
                plugin.effects().playError(player);
                send(player, "zone_already_rented", "&cThat zone is already rented by another player.");
                return;
            }
            if (GuiClicks.destructive(e)) {
                plugin.gui().rentConfirm().openZoneRent(player, plot, zone, true, "zone_browse");
                return;
            }
            plugin.gui().zoneTenant().open(player, plot, zone, MarketNav.nest(MarketNav.ZONE_BROWSE, holder.getReturnTo()));
            plugin.effects().playMenuFlip(player);
            return;
        }

        if (!zone.isListedForRent() || zone.getRentPrice() <= 0.0D) {
            plugin.effects().playError(player);
            send(player, "zone_not_rented", "&7Zone is currently available.");
            return;
        }

        plugin.gui().rentConfirm().openZoneRent(player, plot, zone, false, "zone_browse");
    }

    // Serializes rent/extend per zone — the check-then-charge sequence must not
    // interleave across entity threads, or two renters could both be charged for
    // a zone that only one can hold.
    private final java.util.Set<String> activeZoneLeases = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public void executeRentOrExtend(Player player, Plot plot, Zone zone, boolean extend) {
        if (player == null || plot == null || zone == null) return;

        String leaseKey = plot.getPlotId() + ":" + zone.getName();
        if (!activeZoneLeases.add(leaseKey)) {
            send(player, "market-transaction-busy", "&eThat transaction is already being processed. Try again.");
            return;
        }
        try {
            executeRentOrExtendLocked(player, plot, zone, extend);
        } finally {
            activeZoneLeases.remove(leaseKey);
        }
    }

    private void executeRentOrExtendLocked(Player player, Plot plot, Zone zone, boolean extend) {
        if (extend) {
            if (!zone.isRentedBy(player.getUniqueId())) {
                plugin.effects().playError(player);
                send(player, "zone_already_rented", "&cThat zone is already rented by another player.");
                return;
            }
            if (!tryCharge(player, zone.getRentPrice())) {
                return;
            }
            if (!payOwner(plot, zone.getRentPrice())) {
                refundPlayer(player, zone.getRentPrice(), "Refund after failed zone-extend owner payment");
                send(player, "market-payment-failed", "&cPayment to the owner failed — you were refunded.");
                return;
            }
            zone.extendRent(rentalDurationMillis());
            save(plot);
            plugin.effects().playConfirm(player);
            send(player, "zone_extend_success",
                    "&aRental extended for &f{ZONE}&a. New expiry: &f{TIME}",
                    Vars.of("ZONE", safeZoneName(zone), "TIME", zone.getRemainingTimeFormatted()));
            plugin.gui().myRentals().open(player);
            return;
        }

        if (zone.isRented() || !zone.isListedForRent() || zone.getRentPrice() <= 0.0D) {
            plugin.effects().playError(player);
            send(player, "zone_already_rented", "&cThat zone is already rented by another player.");
            return;
        }
        double deposit = resolveDeposit(zone);
        double total = zone.getRentPrice() + deposit;
        if (!tryCharge(player, total)) {
            return;
        }
        if (!payOwner(plot, zone.getRentPrice())) {
            refundPlayer(player, total, "Refund after failed zone-rent owner payment");
            send(player, "market-payment-failed", "&cPayment to the owner failed — you were refunded.");
            return;
        }

        zone.setDeposit(deposit);
        zone.rentTo(player.getUniqueId(), rentalDurationMillis(), deposit);
        plugin.territoryLife().rememberZoneDeposit(plot.getPlotId(), zone.getName(), deposit, deposit);
        save(plot);
        plugin.effects().playConfirm(player);

        send(player, "zone_rented_success",
                "&aYou are now renting &f{ZONE}&a for &6{PRICE}&a.",
                Vars.of("ZONE", safeZoneName(zone),
                        "PRICE", plugin.eco().format(zone.getRentPrice(), CurrencyType.VAULT)));
        if (deposit > 0.0D) {
            send(player, "zone_deposit_held",
                    "&7Security deposit held: &6{DEPOSIT}",
                    Vars.of("DEPOSIT", plugin.eco().format(deposit, CurrencyType.VAULT)));
        }

        Player ownerOnline = Bukkit.getPlayer(plot.getOwner());
        if (ownerOnline != null && !ownerOnline.getUniqueId().equals(player.getUniqueId())) {
            plugin.msg().send(ownerOnline, "zone_rented",
                    Vars.of(
                            "PLAYER", player.getName(),
                            "ZONE", safeZoneName(zone)
                    ));
        }

        plugin.gui().myRentals().open(player);
    }

    private List<Zone> getBrowsableZones(Plot plot, Player viewer) {
        List<Zone> zones = new ArrayList<>();
        if (plot == null || plot.getZones() == null) return zones;

        for (Zone zone : plot.getZones()) {
            if (zone == null) continue;
            if (zone.isListedForRent() || zone.isRented()) {
                zones.add(zone);
            }
        }

        zones.sort(Comparator
                .comparing((Zone zone) -> !zone.isRentedBy(viewer.getUniqueId()))
                .thenComparing((Zone zone) -> !zone.isListedForRent())
                .thenComparing(zone -> safeZoneName(zone).toLowerCase(Locale.ROOT)));
        return zones;
    }

    private boolean tryCharge(Player player, double amount) {
        if (amount <= 0.0D) return true;
        if (plugin.eco().withdraw(player, amount, CurrencyType.VAULT, ChargeMode.REFUNDABLE)) {
            return true;
        }

        plugin.effects().playError(player);
        send(player, "zone_rent_insufficient_funds",
                "&cYou do not have enough money to rent that zone.");
        return false;
    }

    /**
     * Pays the rent onward to the plot owner (or credits group treasuries).
     * Returns false when the payout could not be completed so the caller can
     * refund the renter — a rent that reaches nobody must never be collected.
     */
    private boolean payOwner(Plot plot, double amount) {
        if (plot == null || amount <= 0.0D) return true;

        if (plot.isGroupPlot()) {
            // One pool: the group treasury lives on the linked plot. Crediting
            // the group too would mint the same rent twice — once here, once
            // when the group balance is later settled or withdrawn. Rent is
            // not a member deposit, so the unattributed gap stays with the leader.
            plot.addTreasuryFunds(amount);
            if (plugin.groups() != null && plot.getGroupId() != null) {
                PlotGroup group = plugin.groups().getGroup(plot.getGroupId());
                if (group != null) {
                    group.recordPoolCredit(plot.getTreasuryBalance());
                    plugin.groups().saveAsync();
                }
            }
            return true;
        }

        if (plugin.vault() == null) return false;
        return Safe.get(() -> plugin.vault().deposit(Bukkit.getOfflinePlayer(plot.getOwner()), amount),
                false, "ZoneBrowseGUI.deposit");
    }

    private void refundPlayer(Player player, double amount, String reason) {
        boolean refunded = plugin.vault() != null && plugin.vault().deposit(player, amount);
        if (!refunded && plugin.territoryLife() != null) {
            plugin.territoryLife().addSettlement(player.getUniqueId(), amount, reason);
        }
    }

    private void save(Plot plot) {
        plugin.store().savePlot(plot);
        plugin.store().setDirty(true);
    }

    private long rentalDurationMillis() {
        long days = Math.max(1L, plugin.getConfig().getLong("zoning.default_rental_days", 7L));
        return days * 24L * 60L * 60L * 1000L;
    }

    private double resolveDeposit(Zone zone) {
        double listing = zone.getDeposit() > 0.0D
                ? zone.getDeposit()
                : plugin.getConfig().getDouble("zoning.default_deposit", 0.0D);
        double max = plugin.getConfig().getDouble("zoning.maximum_deposit", 1_000_000.0D);
        if (!Double.isFinite(listing) || listing < 0.0D) listing = 0.0D;
        if (Double.isFinite(max) && max >= 0.0D) listing = Math.min(listing, max);
        return listing;
    }

    private String safeZoneName(Zone zone) {
        String zoneName = zone == null ? null : zone.getName();
        return (zoneName == null || zoneName.isBlank()) ? "Zone" : zoneName;
    }

    private String tr(Player player, String key, String fallback) {
        return plugin.gui().tr(player, key, fallback);
    }

    private List<String> trList(Player player, String key, List<String> fallback) {
        return plugin.gui().trList(player, key, fallback);
    }

    private void send(Player player, String key, String fallback) {
        send(player, key, fallback, null);
    }

    private void send(Player player, String key, String fallback, Map<String, String> vars) {
        String raw = vars == null || vars.isEmpty()
                ? tr(player, key, fallback)
                : plugin.gui().tr(player, key, fallback, vars);
        if (raw == null || raw.isBlank()) return;
        player.sendMessage(GUIManager.color(raw));
    }
}
