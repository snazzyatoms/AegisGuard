package com.aegisguard.gui;

import com.aegisguard.util.Vars;
import com.aegisguard.util.Safe;
import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.economy.ChargeMode;
import com.aegisguard.economy.CurrencyType;
import com.aegisguard.economy.Payouts;
import com.aegisguard.market.PinnedQuote;
import com.aegisguard.territory.TerritoryLifeService;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * PlotMarketGUI
 * - A paginated GUI for buying and renting plots.
 * - Fully localized for dynamic language switching.
 *
 * ✅ Title now uses plugin.gui().tr(...) + safe page suffix clamp
 * ✅ All visible strings now go through language keys (with safe fallbacks)
 */
public class PlotMarketGUI {

    private final AegisGuard plugin;
    private final int PLOTS_PER_PAGE = 45;
    private final Set<UUID> activeTransactions = ConcurrentHashMap.newKeySet();

    public PlotMarketGUI(AegisGuard plugin) {
        this.plugin = plugin;
    }

    /** Outcome of {@link #confirmPurchase}. Failure results do not leave a debit behind. */
    public enum BuyResult {
        SUCCESS,
        OWN_PLOT,
        CLAIM_LIMIT,
        BUSY,
        PRICE_CHANGED,
        UNAVAILABLE,
        INSUFFICIENT,
        PAYMENT_FAILED,
        EXPIRED,
        CANCELLED,
        ALREADY_SETTLED
    }

    private record SaleCompleted(UUID sellerId, String sellerName, double price,
                                 boolean refundBasis, double basis, int percent) {}

    public static class PlotMarketHolder implements InventoryHolder {
        private final int page;
        private final List<Plot> plots;
        private final UUID returnPlotId;

        public PlotMarketHolder(List<Plot> plots, int page) {
            this(plots, page, null);
        }

        public PlotMarketHolder(List<Plot> plots, int page, UUID returnPlotId) {
            this.plots = plots;
            this.page = page;
            this.returnPlotId = returnPlotId;
        }

        public int getPage() { return page; }
        public List<Plot> getPlots() { return plots; }
        public UUID getReturnPlotId() { return returnPlotId; }
        @Override public Inventory getInventory() { return null; }
    }

    /* -----------------------------
     * OPEN GUI
     * ----------------------------- */
    public void open(Player player, int page) {
        open(player, page, (Plot) null);
    }

    public void open(Player player, int page, Plot returnPlot) {
        open(player, page, returnPlot == null ? null : returnPlot.getPlotId());
    }

    public void open(Player player, int page, UUID returnPlotId) {
        // 1. Gather all plots (Sale + Rent)
        List<Plot> allPlots = new ArrayList<>();
        allPlots.addAll(plugin.store().getPlotsForSale());
        if (plugin.cfg().raw().getBoolean("full_plot_renting.enabled", true)) {
            plugin.store().getAllPlots().stream()
                    .filter(plot -> plot != null && plot.isForRent() && !plot.hasActiveRental())
                    .filter(plot -> allPlots.stream().noneMatch(existing -> existing.getPlotId().equals(plot.getPlotId())))
                    .forEach(allPlots::add);
        }

        // 2. Sort (Cheapest First)
        allPlots.sort(Comparator.comparingDouble(plot -> plot.isForSale() ? plot.getSalePrice() : plot.getRentPrice()));

        int maxPages = (int) Math.ceil((double) allPlots.size() / PLOTS_PER_PAGE);
        if (page < 0) page = 0;
        if (maxPages > 0 && page >= maxPages) page = maxPages - 1;
        if (maxPages == 0) page = 0;

        // ✅ Title: localized + page suffix, clamped safely to 32 chars
        String baseTitle = plugin.gui().tr(player, "market_gui_title", "&2Real Estate");
        String suffix = GUIManager.color(" &8(" + (page + 1) + "/" + Math.max(1, maxPages) + ")");
        String title = clampTitleWithSuffix(baseTitle, suffix);

        Inventory inv = Bukkit.createInventory(new PlotMarketHolder(allPlots, page, returnPlotId), 54, title);

        // 3. Fill Background (bottom row only, so listings stay empty)
        ItemStack filler = GUIManager.getFiller();
        for (int i = 45; i < 54; i++) inv.setItem(i, filler);

        // 4. Populate Listings
        int startIndex = page * PLOTS_PER_PAGE;
        for (int i = 0; i < PLOTS_PER_PAGE; i++) {
            int plotIndex = startIndex + i;
            if (plotIndex >= allPlots.size()) break;

            Plot plot = allPlots.get(plotIndex);
            boolean isRent = plot.isForRent();
            OfflinePlayer owner = Bukkit.getOfflinePlayer(plot.getOwner());

            double rawPrice = isRent ? plot.getRentPrice() : plot.getSalePrice();
            String priceStr = plugin.eco().format(rawPrice, CurrencyType.VAULT);

            // Localized Type Strings (safe)
            String typeKey = isRent ? "market_type_rent" : "market_type_sale";
            String defaultType = isRent ? "&bFor Rent" : "&aFor Sale";
            String typeStr = GUIManager.safeText(plugin.msg().get(player, typeKey), defaultType);

            String ownerName = (owner.getName() != null ? owner.getName() : "Unknown");
            String sizeStr = (plot.getX2() - plot.getX1() + 1) + "x" + (plot.getZ2() - plot.getZ1() + 1);

            // Localized display name (with safe fallback)
            String nameTpl = plugin.msg().get(player, "market_listing_name", Vars.of(
                    "TYPE", typeStr,
                    "PRICE", priceStr
            ));
            if (nameTpl == null || nameTpl.isBlank()) nameTpl = typeStr + ": &e" + priceStr;

            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta meta = (SkullMeta) head.getItemMeta();
            if (meta != null) {
                Safe.run(() -> { meta.setOwningPlayer(owner); }, "PlotMarketGUI.setOwningPlayer");

                meta.setDisplayName(GUIManager.color(nameTpl));

                List<String> lore = new ArrayList<>();

                // ✅ Localized info lines (safe fallbacks)
                String ownerLine = plugin.msg().get(player, "market_lore_owner", Vars.of("OWNER", ownerName));
                if (ownerLine == null || ownerLine.isBlank()) ownerLine = "&7Owner: &f" + ownerName;
                lore.add(GUIManager.color(ownerLine));

                String worldLine = plugin.msg().get(player, "market_lore_world", Vars.of("WORLD", plot.getWorld()));
                if (worldLine == null || worldLine.isBlank()) worldLine = "&7World: &f" + plot.getWorld();
                lore.add(GUIManager.color(worldLine));

                String sizeLine = plugin.msg().get(player, "market_lore_size", Vars.of("SIZE", sizeStr));
                if (sizeLine == null || sizeLine.isBlank()) sizeLine = "&7Size: &e" + sizeStr;
                lore.add(GUIManager.color(sizeLine));

                if (isRent) {
                    int defaultDays = Math.max(1, plugin.cfg().raw().getInt("full_plot_renting.duration_days", 7));
                    TerritoryLifeService.RentalOffer offer = plugin.territoryLife().getOffer(
                            plot.getPlotId(), plot.getRentPrice(), defaultDays);
                    lore.add(GUIManager.color("&7Rental term: &b" + offer.termDays() + " day"
                            + (offer.termDays() == 1 ? "" : "s")));
                    lore.add(GUIManager.color("&7Security deposit: &6"
                            + plugin.eco().format(offer.deposit(), CurrencyType.VAULT)));
                }

                if (plot.getDescription() != null && !plot.getDescription().isEmpty()) {
                    String noteLine = plugin.msg().get(player, "market_lore_note", Vars.of("NOTE", plot.getDescription()));
                    if (noteLine == null || noteLine.isBlank()) noteLine = "&7Note: &f" + plot.getDescription();
                    lore.add(GUIManager.color(noteLine));
                }

                lore.add(" ");

                // Rentals always confirm. Sales confirm unless the server turned that off,
                // in which case the hint must say the click buys immediately.
                boolean confirms = isRent || requireSaleConfirm();
                String loreKey = confirms ? "market_item_lore" : "market_item_lore_buy";
                List<String> hints = plugin.msg().getList(player, loreKey);
                if (hints == null || hints.isEmpty()) {
                    hints = confirms
                            ? List.of("&eLeft Click: &7Preview claim", "&aRight Click: &7Review and confirm")
                            : List.of("&eLeft Click: &7Preview claim", "&aRight Click: &7Purchase");
                }
                for (String s : hints) lore.add(GUIManager.color(s));

                meta.setLore(lore);
                head.setItemMeta(meta);
            }
            inv.setItem(i, head);
        }

        if (allPlots.isEmpty()) {
            inv.setItem(22, GUIManager.createItem(
                    Material.BARRIER,
                    plugin.gui().tr(player, "market_empty_name", "&7No Listings"),
                    plugin.gui().trList(player, "market_empty_lore", List.of(
                            "&7Nothing is for sale or rent right now.",
                            "&7Check back after owners list a plot."
                    ))
            ));
        }

        // 5. Navigation Buttons

        // Previous page
        if (page > 0) {
            inv.setItem(45, GUIManager.createItem(
                    Material.ARROW,
                    plugin.gui().tr(player, "button_prev_page", "&fPrevious Page"),
                    null
            ));
        }

        // Back to main menu
        inv.setItem(48, GUIManager.createItem(
                Material.NETHER_STAR,
                plugin.gui().tr(player, "button_back", "&fReturn to Menu"),
                plugin.gui().trList(player, "back_lore", List.of("&7Go back to the main dashboard."))
        ));

        // Next page
        if (page < maxPages - 1) {
            inv.setItem(53, GUIManager.createItem(
                    Material.ARROW,
                    plugin.gui().tr(player, "button_next_page", "&fNext Page"),
                    null
            ));
        }

        // Exit
        inv.setItem(49, GUIManager.createItem(
                Material.BARRIER,
                plugin.gui().tr(player, "button_exit", "&c✖ Close"),
                plugin.gui().trList(player, "exit_lore", List.of("&7Close this menu."))
        ));

        player.openInventory(inv);
        plugin.effects().playMenuOpen(player);
    }

    /* -----------------------------
     * HANDLER
     * ----------------------------- */
    public void handleClick(Player player, InventoryClickEvent e, PlotMarketHolder holder) {
        e.setCancelled(true);
        if (e.getCurrentItem() == null) return;

        int slot = e.getSlot();
        int page = holder.getPage();

        // Nav (only act if the clicked item matches)
        if (slot == 45 && e.getCurrentItem().getType() == Material.ARROW) { open(player, page - 1, holder.getReturnPlotId()); return; }
        if (slot == 53 && e.getCurrentItem().getType() == Material.ARROW) { open(player, page + 1, holder.getReturnPlotId()); return; }
        if (slot == 48) {
            Plot origin = MarketNav.findPlot(plugin, holder.getReturnPlotId());
            if (origin != null) plugin.gui().localMarket().open(player, origin);
            else plugin.gui().openMain(player);
            return;
        }
        if (slot == 49) { player.closeInventory(); return; }

        // Listing Click
        if (slot < PLOTS_PER_PAGE && e.getCurrentItem().getType() == Material.PLAYER_HEAD) {
            int index = (page * PLOTS_PER_PAGE) + slot;
            if (index >= holder.getPlots().size()) return;

            Plot plot = holder.getPlots().get(index);
            if (plot == null) return;

            // Teleport (Left Click)
            if (e.getClick().isLeftClick() && !e.isShiftClick()) {
                // 1.4: honor the plot's arrival choice; classic plots skip beacons entirely.
                if (plugin.beacons() != null && plugin.beacons().isEnabled()
                        && plugin.beacons().requiresBeaconArrival(player, plot)
                        && plugin.beacons().handlePublicListingTravel(player, plot,
                        com.aegisguard.beacon.TeleportBeacon.Purpose.MARKET)) {
                    return;
                }
                Location center = plot.getCenter(plugin);
                if (center != null) {
                    var result = plugin.safeTravel().travel(player, center,
                            com.aegisguard.travel.SafeTravelService.Kind.MARKET);
                    if (!result.isSuccess()) return;
                    player.closeInventory();
                    plugin.msg().send(player, "market-teleport", Vars.of("PLAYER", plot.getOwnerName()));
                    plugin.effects().playConfirm(player);
                }
            }
            else if (GuiClicks.alternate(e)) {
                if (plot.isForSale()) {
                    beginSale(player, plot, page, holder.getReturnPlotId());
                } else if (plot.isForRent()) {
                    openRentConfirm(player, plot);
                }
            }
        }
    }

    private void openRentConfirm(Player player, Plot plot) {
        if (!plugin.cfg().raw().getBoolean("full_plot_renting.enabled", true)) {
            plugin.msg().send(player, "market-renting-disabled");
            return;
        }
        if (plot.getOwner().equals(player.getUniqueId())) {
            plugin.msg().send(player, "market-rent-own");
            return;
        }
        double price = plot.getRentPrice();
        if (!plot.isForRent() || plot.hasActiveRental() || !Double.isFinite(price) || price <= 0.0) {
            plugin.msg().send(player, "market-listing-unavailable");
            return;
        }
        int defaultDays = Math.max(1, plugin.cfg().raw().getInt("full_plot_renting.duration_days", 7));
        TerritoryLifeService.RentalOffer offer = plugin.territoryLife().getOffer(plot.getPlotId(), price, defaultDays);
        plugin.gui().rentConfirm().openPlotRent(player, plot, price, offer.deposit(), offer.termDays(), "market");
    }

    /**
     * Right-click on a sale. Confirmation is on by default so the buyer pays
     * the price they were shown, not a price the seller changed while the
     * market menu was open.
     */
    private void beginSale(Player player, Plot plot, int page, UUID returnPlotId) {
        if (player == null || plot == null) return;
        if (requireSaleConfirm()) {
            if (plugin.gui() == null || plugin.gui().saleConfirm() == null) {
                send(player, "market-listing-unavailable", null);
                errorFx(player);
                return;
            }
            plugin.gui().saleConfirm().open(player, plot, page, returnPlotId);
            return;
        }
        confirmPurchase(player, PinnedQuote.live(plot.getPlotId(), player.getUniqueId()), null);
    }

    private boolean requireSaleConfirm() {
        if (plugin.cfg() == null || plugin.cfg().raw() == null) return true;
        return plugin.cfg().raw().getBoolean("market.require_sale_confirm", true);
    }

    public BuyResult confirmPurchase(Player buyer, PinnedQuote quote, UUID expectedOwner) {
        return confirmPurchase(buyer, quote, expectedOwner, System.currentTimeMillis());
    }

    /**
     * Debit {@code quote}'s price and hand the plot over, or charge nothing.
     *
     * <p>The price, the listing, the owner and the balance are re-read under
     * the shared plot lock. The withdraw happens in that same hold, so a
     * reprice, a second buyer, or an auction settlement cannot land between
     * the check and the charge. A failure after the withdraw refunds that
     * same amount once.
     */
    public BuyResult confirmPurchase(Player buyer, PinnedQuote quote, UUID expectedOwner, long nowMillis) {
        if (buyer == null || quote == null || !buyer.getUniqueId().equals(quote.playerId())) {
            return BuyResult.UNAVAILABLE;
        }
        BuyResult early = refuseIfTerminal(buyer, quote, nowMillis);
        if (early != null) return early;

        AtomicReference<BuyResult> result = new AtomicReference<>(BuyResult.BUSY);
        AtomicReference<SaleCompleted> completed = new AtomicReference<>();
        boolean locked = PinnedQuote.underPlotLock(plugin.auctions(), quote.plotId(), () -> {
            BuyResult outcome = purchaseUnderLock(buyer, quote, expectedOwner, nowMillis, completed);
            result.set(outcome);
        });
        if (!locked) {
            send(buyer, "market-transaction-busy", null);
            errorFx(buyer);
            return BuyResult.BUSY;
        }
        BuyResult done = result.get();
        if (done == BuyResult.SUCCESS) {
            afterSuccess(buyer, completed.get());
        }
        return done;
    }

    /**
     * @return a terminal result when the quote can no longer charge, or null
     *         when it is still open. An expiry this call discovers is announced;
     *         one the timeout task already announced is not repeated.
     */
    private BuyResult refuseIfTerminal(Player buyer, PinnedQuote quote, long nowMillis) {
        PinnedQuote.State before = quote.state();
        if (quote.tryExpire(nowMillis)) {
            send(buyer, "market_sale_confirm_expired", null);
            errorFx(buyer);
            return BuyResult.EXPIRED;
        }
        return switch (quote.state()) {
            case EXPIRED -> BuyResult.EXPIRED;
            case CANCELLED -> BuyResult.CANCELLED;
            case CONSUMED -> BuyResult.ALREADY_SETTLED;
            case OPEN -> before == PinnedQuote.State.OPEN ? null : BuyResult.ALREADY_SETTLED;
        };
    }

    private BuyResult purchaseUnderLock(Player buyer, PinnedQuote quote, UUID expectedOwner,
                                        long nowMillis, AtomicReference<SaleCompleted> completed) {
        Plot live = findPlot(quote.plotId());
        if (live == null || (expectedOwner != null && !expectedOwner.equals(live.getOwner()))) {
            return refuseTaken(buyer, quote, nowMillis, BuyResult.UNAVAILABLE, null);
        }
        double livePrice = live.getSalePrice();
        if (quote.pinsValue() && live.isForSale() && !quote.matchesLive(livePrice)) {
            return refuseTaken(buyer, quote, nowMillis, BuyResult.PRICE_CHANGED, Vars.of(
                    "OLD", formatMoney(quote.pinnedValue()),
                    "NEW", formatMoney(livePrice)));
        }
        if (!purchasable(live)) {
            return refuseTaken(buyer, quote, nowMillis, BuyResult.UNAVAILABLE, null);
        }
        if (buyer.getUniqueId().equals(live.getOwner())) {
            return refuseTaken(buyer, quote, nowMillis, BuyResult.OWN_PLOT, null);
        }

        int max = plugin.cfg() == null ? 0 : plugin.cfg().getWorldMaxClaims(buyer.getWorld());
        int current = plugin.store().getPlots(buyer.getUniqueId()).size();
        if (current >= max && max > 0 && !plugin.isAdmin(buyer)) {
            send(buyer, "max_claims_reached", Vars.of("AMOUNT", String.valueOf(max)));
            errorFx(buyer);
            return BuyResult.CLAIM_LIMIT;
        }

        UUID transactionId = live.getPlotId();
        if (!activeTransactions.add(transactionId)) {
            send(buyer, "market-transaction-busy", null);
            errorFx(buyer);
            return BuyResult.BUSY;
        }

        double price = quote.chargeAmount(livePrice);
        UUID sellerId = live.getOwner();
        boolean buyerCharged = false;
        boolean sellerPaid = false;
        Plot.PurchaseRecord previous = null;
        OfflinePlayer seller = null;
        String sellerName = "Unknown";
        try {
            seller = Bukkit.getOfflinePlayer(sellerId);
            String candidateSellerName = seller.getName() == null ? live.getOwnerName() : seller.getName();
            sellerName = candidateSellerName == null || candidateSellerName.isBlank()
                    ? "Unknown" : candidateSellerName;
            if (plugin.eco() == null
                    || !plugin.eco().has(buyer, price, CurrencyType.VAULT, ChargeMode.REFUNDABLE)) {
                send(buyer, "need_vault", Vars.of("AMOUNT", formatMoney(price)));
                errorFx(buyer);
                return BuyResult.INSUFFICIENT;
            }
            // Consume before any debit. A quote that expires or is cancelled
            // here never reaches withdraw.
            if (!takeQuote(buyer, quote, nowMillis)) {
                return mappedTerminal(quote);
            }
            if (!plugin.eco().withdraw(buyer, price, CurrencyType.VAULT, ChargeMode.REFUNDABLE)) {
                // The provider rejected the debit after the balance check, so no
                // money moved. Reopen the same confirm instead of burning it.
                quote.reopen();
                send(buyer, "market_sale_charge_rejected", null);
                errorFx(buyer);
                return BuyResult.INSUFFICIENT;
            }
            buyerCharged = true;

            if (plugin.vault() == null || !plugin.vault().deposit(seller, price)) {
                Payouts.payOrQueue(plugin, buyer.getUniqueId(), price, "Plot sale refund");
                buyerCharged = false;
                if (plugin.console() != null) {
                    plugin.console().warning("log_plot_sale_offline_seller",
                            "Plot sale aborted: could not pay offline seller {SELLER}.",
                            "SELLER", String.valueOf(sellerId));
                }
                send(buyer, "market-payment-failed", null);
                errorFx(buyer);
                return BuyResult.PAYMENT_FAILED;
            }
            sellerPaid = true;

            live.setForSale(false, 0);
            live.setForRent(false, 0);
            previous = live.purchaseRecord();
            plugin.store().changePlotOwner(live, buyer.getUniqueId(), buyer.getName());
            // Real sale: the buyer becomes the refund payer with a basis capped by
            // the original claim price (#212); a rollback restores the record.
            com.aegisguard.economy.PurchaseRebase.afterSale(plugin, live,
                    buyer.getUniqueId(), price, previous);
            plugin.store().savePlot(live);
            if (plugin.territoryLife() != null) {
                plugin.territoryLife().clearOffer(live.getPlotId());
                plugin.territoryLife().logKey(live.getPlotId(), buyer.getUniqueId(), "PLOT_SOLD",
                        "activity_detail_plot_sold",
                        "Ownership transferred from " + sellerName + " to " + buyer.getName() + " for " + price + ".",
                        Vars.of(
                                "SELLER", sellerName,
                                "BUYER", buyer.getName(),
                                "PRICE", String.valueOf(price)));
            }
            if (plugin.getDiscord() != null) {
                plugin.getDiscord().sendEventKey("market_sale",
                        "discord_event_market_sale_title", "Plot sold",
                        "discord_event_market_sale_description",
                        "{BUYER} bought {PLOT} from {SELLER} for {PRICE}.",
                        Vars.of(
                                "BUYER", buyer.getName(),
                                "PLOT", String.valueOf(live.getPlotId()),
                                "SELLER", sellerName,
                                "PRICE", String.valueOf(price)),
                        0x2ECC71);
            }
            if (plugin.getClaimBlockManager() != null) {
                plugin.getClaimBlockManager().invalidateOwnerCache(sellerId);
                plugin.getClaimBlockManager().invalidateOwnerCache(buyer.getUniqueId());
            }
            if (plugin.getMapHooks() != null) plugin.getMapHooks().reload();

            boolean refundBasis = live.getPurchasePrice() > 0.0D;
            double basis = 0.0D;
            int percent = 0;
            if (refundBasis) {
                basis = com.aegisguard.economy.RefundMath.expectedRefund(plugin, live, buyer.getUniqueId());
                percent = (int) com.aegisguard.economy.RefundMath.percent(plugin);
            }
            completed.set(new SaleCompleted(sellerId, sellerName, price, refundBasis, basis, percent));
            return BuyResult.SUCCESS;
        } catch (RuntimeException transactionError) {
            if (plugin.console() != null) {
                plugin.console().severe("log_plot_sale_failed",
                        "Plot sale transaction failed for {ID}: {ERROR}",
                        "ID", String.valueOf(transactionId),
                        "ERROR", transactionError.getMessage() == null ? "" : transactionError.getMessage());
            }
            try {
                if (sellerPaid && plugin.vault() != null && !plugin.vault().charge(seller, price)
                        && plugin.console() != null) {
                    plugin.console().severe("log_plot_sale_reverse_failed",
                            "Could not reverse seller payment for failed plot sale {ID}.",
                            "ID", String.valueOf(transactionId));
                }
            } catch (RuntimeException reverseFailed) {
                if (plugin.console() != null) {
                    plugin.console().severe("log_plot_sale_reverse_failed",
                            "Could not reverse seller payment for failed plot sale {ID}.",
                            "ID", String.valueOf(transactionId));
                }
            }
            if (buyerCharged) {
                Payouts.payOrQueue(plugin, buyer.getUniqueId(), price, "Plot sale rollback");
            }
            try {
                if (buyer.getUniqueId().equals(live.getOwner())) {
                    plugin.store().changePlotOwner(live, sellerId, sellerName);
                    // Only roll the record back when the hand-off actually reached
                    // the buyer — before `previous` is captured it is null, and a
                    // blanket restore would wipe the seller's existing record.
                    live.restorePurchaseRecord(previous);
                }
                live.setForSale(true, price);
                plugin.store().savePlot(live);
            } catch (RuntimeException rollbackFailed) {
                if (plugin.console() != null) {
                    plugin.console().severe("log_plot_sale_failed",
                            "Plot sale transaction failed for {ID}: {ERROR}",
                            "ID", String.valueOf(transactionId),
                            "ERROR", rollbackFailed.getMessage() == null ? "" : rollbackFailed.getMessage());
                }
            }
            send(buyer, "market-payment-failed", null);
            errorFx(buyer);
            return BuyResult.PAYMENT_FAILED;
        } finally {
            activeTransactions.remove(transactionId);
        }
    }

    /** Consume the quote. An expiry discovered here is announced and does not charge. */
    private boolean takeQuote(Player buyer, PinnedQuote quote, long nowMillis) {
        PinnedQuote.State before = quote.state();
        if (quote.tryConsume(nowMillis)) return true;
        if (quote.state() == PinnedQuote.State.EXPIRED && before == PinnedQuote.State.OPEN) {
            send(buyer, "market_sale_confirm_expired", null);
            errorFx(buyer);
        }
        return false;
    }

    private BuyResult mappedTerminal(PinnedQuote quote) {
        return switch (quote.state()) {
            case EXPIRED -> BuyResult.EXPIRED;
            case CANCELLED -> BuyResult.CANCELLED;
            case CONSUMED -> BuyResult.ALREADY_SETTLED;
            case OPEN -> BuyResult.BUSY;
        };
    }

    /**
     * Close the quote, then explain why nothing was charged. If cancel or the
     * timeout won the race, that path already spoke and this stays quiet.
     */
    private BuyResult refuseTaken(Player buyer, PinnedQuote quote, long nowMillis,
                                  BuyResult reason, Map<String, String> vars) {
        if (!takeQuote(buyer, quote, nowMillis)) return mappedTerminal(quote);
        switch (reason) {
            case PRICE_CHANGED -> send(buyer, "market_price_changed", vars);
            case OWN_PLOT -> send(buyer, "market-buy-own", null);
            case UNAVAILABLE -> send(buyer, "market-listing-unavailable", null);
            default -> send(buyer, "market-listing-unavailable", null);
        }
        errorFx(buyer);
        return reason;
    }

    private void afterSuccess(Player buyer, SaleCompleted sale) {
        if (sale == null) return;
        send(buyer, "market-buy-success", Vars.of(
                "PRICE", formatMoney(sale.price),
                "PLAYER", sale.sellerName));
        if (sale.refundBasis) {
            send(buyer, "market-buy-refund-basis", Vars.of(
                    "AMOUNT", com.aegisguard.economy.RefundMath.format(plugin, sale.basis, "VAULT"),
                    "PERCENT", String.valueOf(sale.percent)));
        }
        if (plugin.effects() != null) plugin.effects().playClaimSuccess(buyer);
        buyer.closeInventory();

        OfflinePlayer seller = Bukkit.getOfflinePlayer(sale.sellerId);
        Player sellerPlayer = seller.getPlayer();
        if (sellerPlayer != null && seller.isOnline() && plugin.scheduler() != null) {
            plugin.scheduler().runEntity(sellerPlayer, () -> send(sellerPlayer, "market-sold", Vars.of(
                    "PRICE", formatMoney(sale.price),
                    "PLAYER", buyer.getName())), null);
        }
    }

    private Plot findPlot(UUID plotId) {
        if (plotId == null || plugin.store() == null) return null;
        return plugin.store().getPlotById(plotId);
    }

    private boolean purchasable(Plot plot) {
        if (plot == null || !plot.isForSale() || plot.isForAuction()) return false;
        double price = plot.getSalePrice();
        if (!Double.isFinite(price) || price <= 0.0D) return false;
        if (plot.hasActiveRental()) return false;
        for (var zone : plot.getZones()) {
            if (zone != null && zone.isRented()) return false;
        }
        return true;
    }

    private String formatMoney(double amount) {
        if (plugin.eco() == null) return String.valueOf(amount);
        String formatted = plugin.eco().format(amount, CurrencyType.VAULT);
        return formatted == null || formatted.isBlank() ? String.valueOf(amount) : formatted;
    }

    private void send(Player player, String key, Map<String, String> vars) {
        if (player == null || plugin.msg() == null || key == null) return;
        if (vars == null || vars.isEmpty()) plugin.msg().send(player, key);
        else plugin.msg().send(player, key, vars);
    }

    private void errorFx(Player player) {
        if (player != null && plugin.effects() != null) plugin.effects().playError(player);
    }

    public void executeRent(Player renter, Plot plot) {
        handleRent(renter, plot);
    }

    private void handleRent(Player renter, Plot plot) {
        if (!plugin.cfg().raw().getBoolean("full_plot_renting.enabled", true)) {
            plugin.msg().send(renter, "market-renting-disabled");
            return;
        }
        if (plot.getOwner().equals(renter.getUniqueId())) {
            plugin.msg().send(renter, "market-rent-own");
            return;
        }

        double price = plot.getRentPrice();
        if (!plot.isForRent() || plot.hasActiveRental() || !Double.isFinite(price) || price <= 0.0) {
            plugin.msg().send(renter, "market-listing-unavailable");
            return;
        }

        long activeRentals = plugin.store().getAllPlots().stream()
                .filter(candidate -> candidate != null && candidate.isRentedBy(renter.getUniqueId()))
                .count();
        int maxRentals = Math.max(1, plugin.cfg().raw().getInt("full_plot_renting.max_active_rentals_per_player", 3));
        if (activeRentals >= maxRentals && !renter.hasPermission("aegis.rent.bypass-limit")) {
            plugin.msg().send(renter, "market-rent-limit", Vars.of("AMOUNT", String.valueOf(maxRentals)));
            return;
        }

        UUID transactionId = plot.getPlotId();
        if (!activeTransactions.add(transactionId)) {
            plugin.msg().send(renter, "market-transaction-busy");
            return;
        }

        OfflinePlayer owner = Bukkit.getOfflinePlayer(plot.getOwner());
        int defaultDays = Math.max(1, plugin.cfg().raw().getInt("full_plot_renting.duration_days", 7));
        TerritoryLifeService.RentalOffer offer = plugin.territoryLife().getOffer(plot.getPlotId(), price, defaultDays);
        int days = offer.termDays();
        double total = price + offer.deposit();
        boolean renterCharged = false;
        boolean ownerPaid = false;
        try {
            if (!Double.isFinite(total) || total <= 0.0D
                    || !plugin.eco().withdraw(renter, total, CurrencyType.VAULT, ChargeMode.REFUNDABLE)) {
                plugin.msg().send(renter, "need_vault", Vars.of("AMOUNT", plugin.eco().format(total, CurrencyType.VAULT)));
                return;
            }
            renterCharged = true;

            if (plugin.vault() == null || !plugin.vault().deposit(owner, price)) {
                boolean refunded = plugin.vault() != null && plugin.vault().deposit(renter, total);
                if (!refunded) plugin.territoryLife().addSettlement(renter.getUniqueId(), total,
                        "Refund after failed rental owner payment");
                renterCharged = !refunded;
                plugin.msg().send(renter, "market-payment-failed");
                return;
            }
            ownerPaid = true;

            plot.removeBan(renter.getUniqueId());
            long expires = System.currentTimeMillis() + (days * 86_400_000L);
            plot.setRenter(renter.getUniqueId(), expires);
            plugin.store().savePlot(plot);
            plugin.territoryLife().activateContract(plot.getPlotId(), plot.getOwner(), renter.getUniqueId(), offer, expires);
            plugin.territoryLife().logKey(plot.getPlotId(), renter.getUniqueId(), "RENTAL_STARTED",
                    "activity_detail_rental_started",
                    "Rental started for " + days + " day(s); rent=" + price + ", deposit=" + offer.deposit() + ".",
                    Vars.of(
                            "DAYS", String.valueOf(days),
                            "RENT", String.valueOf(price),
                            "DEPOSIT", String.valueOf(offer.deposit())));
            if (plugin.getDiscord() != null) {
                plugin.getDiscord().sendEventKey("rental_start",
                        "discord_event_rental_start_title", "Plot rental started",
                        "discord_event_rental_start_description",
                        "{PLAYER} rented {PLOT} for {DAYS} day(s).",
                        Vars.of(
                                "PLAYER", renter.getName(),
                                "PLOT", String.valueOf(plot.getPlotId()),
                                "DAYS", String.valueOf(days)),
                        0x3498DB);
            }
            plugin.territoryLife().queueNoticeKey(plot.getOwner(), "rental_plot_rented_owner",
                    "&aYour plot was rented by &f{PLAYER}&a for &e{DAYS} day(s)&a.",
                    Vars.of("PLAYER", renter.getName(), "DAYS", String.valueOf(days)));

            plugin.msg().send(renter, "market-rent-success", Vars.of(
                    "PRICE", plugin.eco().format(price, CurrencyType.VAULT),
                    "DAYS", String.valueOf(days)));
            Player ownerPlayer = owner.getPlayer();
            if (ownerPlayer != null && owner.isOnline()) {
                plugin.runMain(ownerPlayer, () -> plugin.msg().send(ownerPlayer, "market-rented", Vars.of(
                        "PRICE", plugin.eco().format(price, CurrencyType.VAULT),
                        "PLAYER", renter.getName(), "DAYS", String.valueOf(days))));
            }
            plugin.effects().playConfirm(renter);
            renter.closeInventory();
        } catch (RuntimeException transactionError) {
            plugin.console().severe("log_plot_rental_failed",
                    "Plot rental transaction failed for {ID}: {ERROR}",
                    "ID", String.valueOf(transactionId),
                    "ERROR", transactionError.getMessage() == null ? "" : transactionError.getMessage());
            if (ownerPaid && plugin.vault() != null && !plugin.vault().charge(owner, price)) {
                plugin.console().severe("log_plot_rental_reverse_failed",
                        "Could not reverse owner payment for failed plot rental {ID}.",
                        "ID", String.valueOf(transactionId));
            }
            if (renterCharged && (plugin.vault() == null || !plugin.vault().deposit(renter, total))) {
                plugin.territoryLife().addSettlement(renter.getUniqueId(), total,
                        "Refund after failed rental activation");
            }
            plugin.territoryLife().removeContract(plot.getPlotId());
            plot.clearRenter();
            plugin.store().savePlot(plot);
            plugin.msg().send(renter, "market-payment-failed");
        } finally {
            activeTransactions.remove(transactionId);
        }
    }

    // -----------------------------
    // Title clamp helpers
    // -----------------------------
    private String clampTitleWithSuffix(String base, String suffix) {
        final int MAX = 32;
        if (base == null) base = "";
        if (suffix == null) suffix = "";

        String combined = base + suffix;
        if (combined.length() <= MAX) return combined;

        // If suffix alone is too long, clamp it hard.
        if (suffix.length() >= MAX) {
            String cut = suffix.substring(0, MAX);
            return cut.endsWith("§") ? cut.substring(0, MAX - 1) : cut;
        }

        int remainingForBase = MAX - suffix.length();
        String trimmedBase = base.length() > remainingForBase ? base.substring(0, remainingForBase) : base;

        // Avoid cutting off a color code marker.
        if (trimmedBase.endsWith("§")) trimmedBase = trimmedBase.substring(0, Math.max(0, trimmedBase.length() - 1));

        return trimmedBase + suffix;
    }
}
