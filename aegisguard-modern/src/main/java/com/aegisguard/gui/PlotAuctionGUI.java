package com.aegisguard.gui;

import com.aegisguard.util.Vars;
import com.aegisguard.util.Safe;
import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.economy.ChargeMode;
import com.aegisguard.economy.CurrencyType;
import com.aegisguard.market.PinnedQuote;
import com.aegisguard.market.PlotAuctionService;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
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
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * PlotAuctionGUI
 * - Allows players to bid on expired plots.
 * - Fully localized (title + items + lore + navigation + feedback).
 *
 * ✅ Uses GUIManager.color() (public) and safe localized fallbacks.
 * ✅ Title clamped safely with page suffix.
 */
public class PlotAuctionGUI {

    private final AegisGuard plugin;
    private static final int PLOTS_PER_PAGE = 45;

    public PlotAuctionGUI(AegisGuard plugin) {
        this.plugin = plugin;
    }

    public static class PlotAuctionHolder implements InventoryHolder {
        private final int page;
        private final List<Plot> plots;

        public PlotAuctionHolder(List<Plot> plots, int page) {
            this.plots = plots;
            this.page = page;
        }

        public int getPage() { return page; }
        public List<Plot> getPlots() { return plots; }
        @Override public Inventory getInventory() { return null; }
    }

    public void open(Player player, int page) {
        List<Plot> allPlots = new ArrayList<>(plugin.store().getPlotsForAuction());
        sortEndingSoonest(allPlots);

        int maxPages = (int) Math.ceil((double) allPlots.size() / PLOTS_PER_PAGE);
        if (page < 0) page = 0;
        if (maxPages > 0 && page >= maxPages) page = maxPages - 1;
        if (maxPages == 0) page = 0;

        // Base title (already safe + colorized + clamped)
        String baseTitle = plugin.gui().title(
                player,
                "auction_gui_title",
                "&6🏷 Plot Auctions"
        );

        // Add page suffix and clamp again
        String suffix = GUIManager.color(" &8(" + (page + 1) + "/" + Math.max(1, maxPages) + ")");
        String title = clampTitleWithSuffix(baseTitle, suffix);

        Inventory inv = Bukkit.createInventory(new PlotAuctionHolder(allPlots, page), 54, title);

        // Footer background
        ItemStack filler = GUIManager.getFiller();
        for (int i = 45; i < 54; i++) inv.setItem(i, filler);

        // Common localized words
        String noneWord = word(player, "none", "None");
        String unknownWord = word(player, "unknown_player", "Unknown");

        // Listings
        int startIndex = page * PLOTS_PER_PAGE;
        for (int i = 0; i < PLOTS_PER_PAGE; i++) {
            int plotIndex = startIndex + i;
            if (plotIndex >= allPlots.size()) break;

            Plot plot = allPlots.get(plotIndex);
            OfflinePlayer owner = Bukkit.getOfflinePlayer(plot.getOwner());

            UUID bidderId = plot.getCurrentBidder();
            OfflinePlayer currentBidder = (bidderId != null) ? Bukkit.getOfflinePlayer(bidderId) : null;

            String bidderName = (currentBidder != null && currentBidder.getName() != null)
                    ? currentBidder.getName()
                    : (bidderId == null ? noneWord : unknownWord);

            String ownerName = (plot.getOwnerName() != null && !plot.getOwnerName().isBlank())
                    ? plot.getOwnerName()
                    : unknownWord;

            String plotName = (plot.getPlotName() != null && !plot.getPlotName().isBlank())
                    ? plot.getPlotName()
                    : ownerName;

            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta meta = (SkullMeta) head.getItemMeta();
            if (meta != null) {
                Safe.run(() -> { meta.setOwningPlayer(owner); }, "PlotAuctionGUI.setOwningPlayer");

                // Localized Item Name
                String itemName = line(player,
                        "auction_item_name",
                        "&6{PLOT}",
                        Vars.of("PLOT", plotName, "OWNER", ownerName)
                );
                meta.setDisplayName(itemName);

                List<String> lore = listingLore(player, plot, System.currentTimeMillis(), bidderName);
                lore.add(" ");

                // Action hints — the right-click line must match reality:
                // with require_confirm off, the click bids immediately.
                boolean confirm = plugin.auctions() == null
                        || plugin.auctions().requireConfirm();
                lore.addAll(lines(player,
                        confirm ? "auction_item_lore" : "auction_item_lore_instant",
                        List.of(
                                "&eLeft-click: &7Teleport to the plot.",
                                confirm
                                        ? "&cRight-click: &7Review and confirm a bid."
                                        : "&cRight-click: &7Place a bid."
                        )
                ));

                meta.setLore(lore);
                head.setItemMeta(meta);
            }
            inv.setItem(i, head);
        }

        if (allPlots.isEmpty()) {
            inv.setItem(22, GUIManager.createItem(
                    Material.BARRIER,
                    safeName(player, "auction_empty_name", "&7No Auctions"),
                    safeLore(player, "auction_empty_lore", List.of(
                            "&7There are no plots on auction.",
                            "&7Owners can list from Claim Settings."
                    ))
            ));
        }

        // Navigation
        if (page > 0) {
            inv.setItem(45, GUIManager.createItem(
                    Material.ARROW,
                    safeName(player, "button_prev_page", "&fPrevious"),
                    null
            ));
        }

        inv.setItem(48, GUIManager.createItem(
                Material.NETHER_STAR,
                safeName(player, "button_back", "&fBack"),
                safeLore(player, "back_lore", List.of("&7Return to the previous menu."))
        ));

        if (page < maxPages - 1) {
            inv.setItem(53, GUIManager.createItem(
                    Material.ARROW,
                    safeName(player, "button_next_page", "&fNext"),
                    null
            ));
        }

        inv.setItem(49, GUIManager.createItem(
                Material.BARRIER,
                safeName(player, "button_exit", "&cClose"),
                safeLore(player, "exit_lore", List.of("&7Close this menu."))
        ));

        player.openInventory(inv);
        plugin.effects().playMenuOpen(player);
    }

    public void handleClick(Player player, InventoryClickEvent e, PlotAuctionHolder holder) {
        e.setCancelled(true);
        if (e.getCurrentItem() == null) return;

        int slot = e.getSlot();
        int currentPage = holder.getPage();

        // Nav
        if (slot == 45 && e.getCurrentItem().getType() == Material.ARROW) { open(player, currentPage - 1); return; }
        if (slot == 53 && e.getCurrentItem().getType() == Material.ARROW) { open(player, currentPage + 1); return; }
        if (slot == 48) { plugin.gui().openMain(player); return; }
        if (slot == 49) { player.closeInventory(); return; }

        // Listing Click
        if (slot < PLOTS_PER_PAGE && e.getCurrentItem().getType() == Material.PLAYER_HEAD) {
            int index = (currentPage * PLOTS_PER_PAGE) + slot;
            if (index >= holder.getPlots().size()) return;

            Plot plot = holder.getPlots().get(index);
            if (plot == null) return;

            if (e.getClick().isLeftClick() && !e.isShiftClick()) {
                // 1.4: honor the plot's arrival choice; classic plots skip beacons entirely.
                if (plugin.beacons() != null && plugin.beacons().isEnabled()
                        && plugin.beacons().requiresBeaconArrival(player, plot)
                        && plugin.beacons().handlePublicListingTravel(player, plot,
                        com.aegisguard.beacon.TeleportBeacon.Purpose.AUCTION)) {
                    return;
                }
                Location loc = plot.getCenter(plugin);
                if (loc != null) {
                    var result = plugin.safeTravel().travel(player, loc,
                            com.aegisguard.travel.SafeTravelService.Kind.MARKET);
                    if (!result.isSuccess()) return;
                    player.closeInventory();
                    plugin.msg().send(player, "market-teleport", Vars.of("PLAYER", plot.getOwnerName()));
                    plugin.effects().playConfirm(player);
                }
            } else if (GuiClicks.alternate(e)) {
                if (beginBid(player, plot, currentPage)) return;
                bidOnPlot(player, plot);
                open(player, currentPage);
            }
        }
    }

    public enum BidResult {
        ACCEPTED, BUSY, ENDED, OWN_PLOT, ALREADY_HIGHEST, CLAIM_LIMIT,
        CHANGED, INSUFFICIENT, REJECTED, DELETED, EXPIRED, CANCELLED,
        FAILED, UNAVAILABLE
    }

    /** Ending soonest first. Listings with no end time sort last. */
    public static void sortEndingSoonest(List<Plot> plots) {
        if (plots == null || plots.size() < 2) return;
        plots.sort(Comparator
                .comparingLong(PlotAuctionGUI::endKey)
                .thenComparing(plot -> plot.getPlotId() == null ? "" : plot.getPlotId().toString()));
    }

    private static long endKey(Plot plot) {
        if (plot == null) return Long.MAX_VALUE;
        long end = plot.getAuctionEndTime();
        return end <= 0L ? Long.MAX_VALUE : end;
    }

    /**
     * Listing lines: world, size, current bid, time left, the next bid, and
     * the seller cut / house fee on that next bid.
     */
    public List<String> listingLore(Player player, Plot plot, long nowMillis, String bidderName) {
        List<String> lore = new ArrayList<>();
        if (plot == null) return lore;
        String world = plot.getWorld() == null ? "" : plot.getWorld();
        lore.add(line(player, "auction_lore_world", "&7World: &f{WORLD}", Vars.of("WORLD", world)));
        int sizeX = plot.getX2() - plot.getX1() + 1;
        int sizeZ = plot.getZ2() - plot.getZ1() + 1;
        lore.add(line(player, "auction_lore_size", "&7Size: &a{X}x{Z}",
                Vars.of("X", String.valueOf(sizeX), "Z", String.valueOf(sizeZ))));
        lore.add(" ");
        lore.add(line(player, "auction_current_bid", "&7Current Bid: &e{AMOUNT}",
                Vars.of("AMOUNT", PlotAuctionService.money(plugin, plot.getCurrentBid()))));
        lore.add(line(player, "auction_highest_bidder", "&7Highest Bidder: &f{PLAYER}",
                Vars.of("PLAYER", bidderName == null ? "" : bidderName)));
        lore.add(line(player, "auction_lore_time", "&7Time left: &f{TIME}",
                Vars.of("TIME", formatRemaining(player, plot, nowMillis))));

        PlotAuctionService auctions = plugin.auctions();
        if (auctions == null) return lore;
        double next = PlotAuctionService.nextBidAmount(plot, auctions.minBidIncrease());
        double percent = auctions.ownerCutPercent();
        lore.add(line(player, "auction_lore_next_bid", "&7Next bid: &e{AMOUNT}",
                Vars.of("AMOUNT", PlotAuctionService.money(plugin, next))));
        lore.add(line(player, "auction_lore_seller_cut",
                "&7If the next bid wins, seller receives &a{PERCENT}% &7(&6{CUT}&7)",
                Vars.of("PERCENT", PlotAuctionService.percentText(percent),
                        "CUT", PlotAuctionService.money(plugin, auctions.sellerProceeds(next)))));
        lore.add(line(player, "auction_lore_house_fee",
                "&7House fee: &c{FEE} &7({FEE_PERCENT}%)",
                Vars.of("FEE", PlotAuctionService.money(plugin, auctions.houseFee(next)),
                        "FEE_PERCENT", PlotAuctionService.percentText(100.0D - percent))));
        return lore;
    }

    /**
     * Right-click. When confirmation is required, open that screen and do not
     * charge. Returns true when the auction list must not be redrawn over it.
     */
    private boolean beginBid(Player player, Plot plot, int page) {
        PlotAuctionService auctions = plugin.auctions();
        if (auctions == null || !auctions.requireConfirm()) return false;
        if (plugin.gui() == null || plugin.gui().bidConfirm() == null) {
            send(player, "auction_disabled", null);
            error(player);
            return true;
        }
        plugin.gui().bidConfirm().open(player, plot, page);
        return true;
    }

    // Bids serialize on PlotAuctionService's shared per-plot lock so the
    // check-then-charge sequence below can never interleave with the
    // settlement sweep, a cancel, or a transfer clearing auction state on
    // another region thread (#104).
    private void bidOnPlot(Player bidder, Plot plot) {
        if (bidder == null || plot == null || plot.getPlotId() == null) return;
        if (plot.getOwner() != null && plot.getOwner().equals(bidder.getUniqueId())) {
            send(bidder, "auction-bid-own", null);
            error(bidder);
            return;
        }
        confirmBid(bidder, plot, PinnedQuote.live(plot.getPlotId(), bidder.getUniqueId()),
                plot.getCurrentBid(), plot.getCurrentBidder(), false, System.currentTimeMillis());
    }

    /**
     * Charge {@code quote}'s bid under the plot lock, or charge nothing.
     * A pinned quote is refused when the current bid (or the next amount)
     * moved. The quote is consumed before withdraw; a rejected withdraw is
     * reopened; a failure after money moved refunds that amount once.
     * The new bid, including any anti-snipe extension, is saved before the
     * previous bidder is refunded (#223).
     */
    public BidResult confirmBid(Player bidder, Plot fallback, PinnedQuote quote, double expectedCurrentBid,
                                UUID expectedBidder, boolean enforceSnapshot, long nowMillis) {
        if (bidder == null || quote == null || !bidder.getUniqueId().equals(quote.playerId())) {
            return BidResult.UNAVAILABLE;
        }
        BidResult early = refuseIfTerminal(bidder, quote, nowMillis);
        if (early != null) return early;

        PlotAuctionService auctions = plugin.auctions();
        if (auctions == null || quote.plotId() == null) {
            send(bidder, "market-transaction-busy", null);
            error(bidder);
            return BidResult.BUSY;
        }
        AtomicReference<BidResult> result = new AtomicReference<>(BidResult.BUSY);
        boolean locked = PinnedQuote.underPlotLock(auctions, quote.plotId(), () ->
                result.set(bidUnderLock(bidder, fallback, quote, expectedCurrentBid, expectedBidder,
                        enforceSnapshot, nowMillis, auctions)));
        if (!locked) {
            send(bidder, "market-transaction-busy", null);
            error(bidder);
            return BidResult.BUSY;
        }
        return result.get();
    }

    private BidResult bidUnderLock(Player bidder, Plot fallback, PinnedQuote quote, double expectedCurrentBid,
                                   UUID expectedBidder, boolean enforceSnapshot, long nowMillis,
                                   PlotAuctionService auctions) {
        Plot live = resolvePlot(quote, fallback);
        if (live == null || !live.isForAuction() || ended(live, nowMillis)) {
            return refuse(bidder, quote, nowMillis, BidResult.ENDED, null);
        }
        if (bidder.getUniqueId().equals(live.getOwner())) {
            return refuse(bidder, quote, nowMillis, BidResult.OWN_PLOT, null);
        }
        if (bidder.getUniqueId().equals(live.getCurrentBidder())) {
            return refuse(bidder, quote, nowMillis, BidResult.ALREADY_HIGHEST, null);
        }

        double liveNext = PlotAuctionService.nextBidAmount(live, auctions.minBidIncrease());
        if (quote.pinsValue() && !quote.matchesLive(liveNext)) {
            return refuse(bidder, quote, nowMillis, BidResult.CHANGED, Vars.of(
                    "OLD", PlotAuctionService.money(plugin, quote.pinnedValue()),
                    "NEW", PlotAuctionService.money(plugin, liveNext)));
        }
        if (enforceSnapshot && (Double.compare(live.getCurrentBid(), expectedCurrentBid) != 0
                || !Objects.equals(live.getCurrentBidder(), expectedBidder))) {
            return refuse(bidder, quote, nowMillis, BidResult.CHANGED, Vars.of(
                    "OLD", PlotAuctionService.money(plugin, quote.pinsValue()
                            ? quote.pinnedValue() : expectedCurrentBid),
                    "NEW", PlotAuctionService.money(plugin, liveNext)));
        }
        if (!(liveNext > 0.0D) || !Double.isFinite(liveNext) || !quote.matchesLive(liveNext)) {
            return refuse(bidder, quote, nowMillis, BidResult.UNAVAILABLE, null);
        }

        int max = plugin.cfg() == null ? 0 : plugin.cfg().getWorldMaxClaims(bidder.getWorld());
        int held = plugin.store() == null ? 0 : plugin.store().getPlots(bidder.getUniqueId()).size();
        if (max > 0 && !plugin.isAdmin(bidder) && held >= max) {
            send(bidder, "max_claims_reached", Vars.of("AMOUNT", String.valueOf(max)));
            error(bidder);
            return BidResult.CLAIM_LIMIT;
        }

        double newBid = quote.chargeAmount(liveNext);
        if (plugin.eco() == null
                || !plugin.eco().has(bidder, newBid, CurrencyType.VAULT, ChargeMode.REFUNDABLE)) {
            send(bidder, "need_vault", Vars.of("AMOUNT", PlotAuctionService.money(plugin, newBid)));
            error(bidder);
            return BidResult.INSUFFICIENT;
        }
        // Consume before any debit. A quote that expires or is cancelled here
        // never reaches withdraw.
        if (!takeQuote(bidder, quote, nowMillis)) return mapped(quote);
        if (!plugin.eco().withdraw(bidder, newBid, CurrencyType.VAULT, ChargeMode.REFUNDABLE)) {
            // The provider rejected the debit, so no money moved. Reopen the
            // same confirm instead of burning it.
            quote.reopen();
            send(bidder, "auction_charge_rejected", null);
            error(bidder);
            return BidResult.REJECTED;
        }

        // A delete can win the race after the charge. That helper refunds once;
        // do not refund again and do not reopen (#122).
        if (auctions.abortBidIfPlotDeleted(live, bidder.getUniqueId(), newBid)) {
            send(bidder, "auction-ended", null);
            error(bidder);
            return BidResult.DELETED;
        }

        double previousBid = live.getCurrentBid();
        UUID previousBidder = live.getCurrentBidder();
        long previousEnd = live.getAuctionEndTime();
        int previousExtensions = live.getAuctionExtensions();
        boolean extended = false;
        try {
            live.setCurrentBid(newBid, bidder.getUniqueId());
            extended = auctions.applyAntiSnipe(live, nowMillis);
            plugin.store().savePlotSync(live);
            plugin.store().setDirty(true);
        } catch (RuntimeException stateFailed) {
            live.setCurrentBid(previousBid, previousBidder);
            live.setAuctionEndTime(previousEnd);
            live.setAuctionExtensions(previousExtensions);
            // Money already moved. Refund it once. Do not reopen the quote.
            auctions.refundBidder(bidder.getUniqueId(), newBid,
                    "Auction bid refunded: bid write failed");
            send(bidder, "auction_bid_failed", null);
            error(bidder);
            return BidResult.FAILED;
        }

        // Refund the previous high bidder only after the new bid is durable (#223).
        if (previousBidder != null && previousBid > 0.0D) {
            auctions.refundBidder(previousBidder, previousBid, "Outbid refund");
            OfflinePlayer oldBidder = Bukkit.getOfflinePlayer(previousBidder);
            Player oldOnline = oldBidder.getPlayer();
            if (oldOnline != null) {
                plugin.runMain(oldOnline, () ->
                        send(oldOnline, "auction-outbid", Vars.of("PLAYER", bidder.getName())));
            }
        }

        send(bidder, "auction-bid-success",
                Vars.of("AMOUNT", PlotAuctionService.money(plugin, newBid)));
        if (extended) {
            int left = Math.max(0, auctions.antiSnipeMaxExtensions() - live.getAuctionExtensions());
            send(bidder, "auction_bid_extended", Vars.of(
                    "SECONDS", String.valueOf(auctions.antiSnipeExtendSeconds()),
                    "LEFT", String.valueOf(left)));
        }
        if (plugin.effects() != null) plugin.effects().playConfirm(bidder);
        return BidResult.ACCEPTED;
    }

    private boolean ended(Plot plot, long nowMillis) {
        if (plot == null || !plot.isForAuction()) return true;
        long end = plot.getAuctionEndTime();
        return end > 0L && end <= nowMillis;
    }

    /**
     * The store's copy when the plot is still indexed. A store that cannot
     * list plots ({@code getAllPlots} null) keeps {@code fallback}. A store
     * that lists plots and does not contain this id has dropped it.
     */
    private Plot resolvePlot(PinnedQuote quote, Plot fallback) {
        if (quote == null || plugin.store() == null) return fallback;
        try {
            Collection<Plot> all = plugin.store().getAllPlots();
            if (all == null) return fallback;
            for (Plot candidate : all) {
                if (candidate != null && quote.plotId().equals(candidate.getPlotId())) return candidate;
            }
            return null;
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private BidResult refuseIfTerminal(Player bidder, PinnedQuote quote, long nowMillis) {
        PinnedQuote.State before = quote.state();
        if (quote.tryExpire(nowMillis)) {
            send(bidder, "auction_confirm_expired", null);
            error(bidder);
            return BidResult.EXPIRED;
        }
        return switch (quote.state()) {
            case EXPIRED -> BidResult.EXPIRED;
            case CANCELLED -> BidResult.CANCELLED;
            case CONSUMED -> BidResult.CANCELLED;
            case OPEN -> before == PinnedQuote.State.OPEN ? null : BidResult.CANCELLED;
        };
    }

    private boolean takeQuote(Player bidder, PinnedQuote quote, long nowMillis) {
        PinnedQuote.State before = quote.state();
        if (quote.tryConsume(nowMillis)) return true;
        if (quote.state() == PinnedQuote.State.EXPIRED && before == PinnedQuote.State.OPEN) {
            send(bidder, "auction_confirm_expired", null);
            error(bidder);
        }
        return false;
    }

    private BidResult mapped(PinnedQuote quote) {
        return switch (quote.state()) {
            case EXPIRED -> BidResult.EXPIRED;
            case CANCELLED -> BidResult.CANCELLED;
            case CONSUMED -> BidResult.CANCELLED;
            case OPEN -> BidResult.BUSY;
        };
    }

    private BidResult refuse(Player bidder, PinnedQuote quote, long nowMillis,
                             BidResult reason, Map<String, String> vars) {
        if (!takeQuote(bidder, quote, nowMillis)) return mapped(quote);
        switch (reason) {
            case CHANGED -> send(bidder, "auction_bid_changed", vars);
            case OWN_PLOT -> send(bidder, "auction-bid-own", null);
            case ALREADY_HIGHEST -> send(bidder, "auction-already-highest", null);
            case UNAVAILABLE -> send(bidder, "auction-ended", null);
            default -> send(bidder, "auction-ended", null);
        }
        error(bidder);
        return reason;
    }

    private String formatRemaining(Player player, Plot plot, long nowMillis) {
        long end = plot == null ? 0L : plot.getAuctionEndTime();
        long remain = end <= 0L ? 0L : Math.max(0L, end - nowMillis);
        if (remain <= 0L) {
            return line(player, "auction_time_ended", "&cEnded", null);
        }
        long seconds = remain / 1000L;
        return line(player, "auction_time_format",
                "{DAYS}d {HOURS}h {MINUTES}m {SECONDS}s",
                Vars.of(
                        "DAYS", String.valueOf(seconds / 86_400L),
                        "HOURS", String.valueOf((seconds % 86_400L) / 3_600L),
                        "MINUTES", String.valueOf((seconds % 3_600L) / 60L),
                        "SECONDS", String.valueOf(seconds % 60L)));
    }

    private void send(Player player, String key, Map<String, String> vars) {
        if (player == null || plugin.msg() == null || key == null) return;
        if (vars == null || vars.isEmpty()) plugin.msg().send(player, key);
        else plugin.msg().send(player, key, vars);
    }

    private void error(Player player) {
        if (player != null && plugin.effects() != null) plugin.effects().playError(player);
    }

    // --------------------------------------------------
    // Localization + Title Safety Helpers
    // --------------------------------------------------

    private String safeName(Player p, String key, String fallback) {
        String s = null;
        s = Safe.get(() -> plugin.msg().get(p, key), s, "PlotAuctionGUI.get");
        if (s == null || s.isBlank() || s.equalsIgnoreCase(key) || s.contains("[Missing")) s = fallback;
        return s;
    }

    private List<String> safeLore(Player p, String key, List<String> fallback) {
        List<String> list = null;
        list = Safe.get(() -> plugin.msg().getList(p, key), list, "PlotAuctionGUI.getList");
        return (list == null || list.isEmpty()) ? (fallback == null ? List.of() : fallback) : list;
    }

    private String word(Player p, String key, String fallback) {
        String s = null;
        s = Safe.get(() -> plugin.msg().get(p, key), s, "PlotAuctionGUI.plainLine");
        if (s == null || s.isBlank() || s.equalsIgnoreCase(key) || s.contains("[Missing")) s = fallback;
        // Return as plain text (no color noise in names)
        return ChatColor.stripColor(GUIManager.color(s));
    }

    private String line(Player p, String key, String fallback, Map<String, String> vars) {
        String s = Safe.get(() -> (vars == null || vars.isEmpty())
                ? plugin.msg().get(p, key) : plugin.msg().get(p, key, vars),
                null, "PlotAuctionGUI.line");

        if (s == null || s.isBlank() || s.equalsIgnoreCase(key) || s.contains("[Missing")) {
            s = fallback == null ? "" : fallback;
            if (vars != null) {
                for (Map.Entry<String, String> entry : vars.entrySet()) {
                    String value = entry.getValue() == null ? "" : entry.getValue();
                    s = s.replace("{" + entry.getKey() + "}", value);
                }
            }
        }
        return GUIManager.color(s);
    }

    private List<String> lines(Player p, String key, List<String> fallback) {
        List<String> list = null;
        list = Safe.get(() -> plugin.msg().getList(p, key), list, "PlotAuctionGUI.plainLines");
        if (list == null || list.isEmpty()) list = (fallback == null ? List.of() : fallback);

        List<String> out = new ArrayList<>();
        for (String s : list) out.add(GUIManager.color(s));
        return out;
    }

    private String clampTitleWithSuffix(String base, String suffix) {
        final int MAX = 32;
        if (base == null) base = "";
        if (suffix == null) suffix = "";

        String combined = base + suffix;
        if (combined.length() <= MAX) return combined;

        if (suffix.length() >= MAX) {
            String cut = suffix.substring(0, MAX);
            return cut.endsWith("§") ? cut.substring(0, MAX - 1) : cut;
        }

        int remainingForBase = MAX - suffix.length();
        String trimmedBase = base.length() > remainingForBase ? base.substring(0, remainingForBase) : base;
        if (trimmedBase.endsWith("§")) trimmedBase = trimmedBase.substring(0, Math.max(0, trimmedBase.length() - 1));

        return trimmedBase + suffix;
    }
}
