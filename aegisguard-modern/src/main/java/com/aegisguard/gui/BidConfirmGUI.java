package com.aegisguard.gui;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.gui.PlotAuctionGUI.BidResult;
import com.aegisguard.market.PinnedQuote;
import com.aegisguard.market.PlotAuctionService;
import com.aegisguard.util.Safe;
import com.aegisguard.util.Vars;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Confirmation step before an auction bid debit. The holder stores the next
 * bid the player was shown ({@link PinnedQuote}) plus the current bid that
 * produced it. The charge reuses the sale confirm's consume-then-withdraw
 * rules: reopen only when the withdraw moved no money, refund exactly once
 * if a later step fails, and drop closed quotes from {@link #openByPlayer}.
 */
public class BidConfirmGUI {

    private final AegisGuard plugin;
    /** The quote currently shown to each bidder. One screen per player. */
    private final ConcurrentHashMap<UUID, PinnedQuote> openByPlayer = new ConcurrentHashMap<>();

    public BidConfirmGUI(AegisGuard plugin) {
        this.plugin = plugin;
    }

    public static final class BidConfirmHolder implements InventoryHolder {
        private final PinnedQuote quote;
        private final double expectedCurrentBid;
        private final UUID expectedBidder;
        private final int returnPage;

        public BidConfirmHolder(PinnedQuote quote, double expectedCurrentBid,
                                UUID expectedBidder, int returnPage) {
            this.quote = quote;
            this.expectedCurrentBid = expectedCurrentBid;
            this.expectedBidder = expectedBidder;
            this.returnPage = returnPage;
        }

        public PinnedQuote getQuote() { return quote; }
        public double getExpectedCurrentBid() { return expectedCurrentBid; }
        public UUID getExpectedBidder() { return expectedBidder; }
        public int getReturnPage() { return returnPage; }

        @Override
        public Inventory getInventory() { return null; }
    }

    public void open(Player player, Plot plot, int returnPage) {
        if (player == null || plot == null || plot.getPlotId() == null) return;
        PlotAuctionService auctions = plugin.auctions();
        if (auctions == null || !plot.isForAuction() || auctions.isEnded(plot)) {
            send(player, "auction-ended", null);
            error(player);
            return;
        }
        if (player.getUniqueId().equals(plot.getOwner())) {
            send(player, "auction-bid-own", null);
            error(player);
            return;
        }
        if (player.getUniqueId().equals(plot.getCurrentBidder())) {
            send(player, "auction-already-highest", null);
            error(player);
            return;
        }
        double next = PlotAuctionService.nextBidAmount(plot, auctions.minBidIncrease());
        if (!(next > 0.0D) || !Double.isFinite(next)) {
            send(player, "auction-ended", null);
            error(player);
            return;
        }

        long now = System.currentTimeMillis();
        PinnedQuote quote = PinnedQuote.pin(
                plot.getPlotId(), player.getUniqueId(), next, now, timeoutMillis());
        remember(quote);

        Inventory inv = Bukkit.createInventory(
                new BidConfirmHolder(quote, plot.getCurrentBid(), plot.getCurrentBidder(), Math.max(0, returnPage)),
                27,
                plugin.gui().title(player, "bid_confirm_title", "&6Confirm Bid"));

        ItemStack filler = GUIManager.getFiller();
        for (int i = 0; i < 27; i++) inv.setItem(i, filler);
        inv.setItem(13, GUIManager.createItem(
                Material.GOLD_BLOCK,
                tr(player, "bid_confirm_name", "&aConfirm Bid"),
                confirmationLore(player, plot, next, now)));
        inv.setItem(11, GUIManager.createItem(
                Material.ARROW,
                tr(player, "button_back", "&fBack"),
                trList(player, "back_lore", List.of("&7Return without paying."))));
        inv.setItem(15, GUIManager.createItem(
                Material.BARRIER,
                tr(player, "button_exit", "&cClose"),
                trList(player, "exit_lore", List.of("&7Close this menu."))));

        player.openInventory(inv);
        if (plugin.effects() != null) plugin.effects().playMenuFlip(player);
        scheduleExpiry(player, quote);
    }

    /** Lines on the confirm item: pinned charge, time left, and the house fee. */
    public List<String> confirmationLore(Player player, Plot plot, double pinnedBid, long nowMillis) {
        List<String> lore = new ArrayList<>();
        PlotAuctionService auctions = plugin.auctions();
        double percent = auctions == null ? 50.0D : auctions.ownerCutPercent();
        String owner = plot.getOwnerName() == null ? "" : plot.getOwnerName();
        String plotName = plot.getPlotName() != null && !plot.getPlotName().isBlank()
                ? plot.getPlotName() : owner;
        lore.add(GUIManager.color(tr(player, "bid_confirm_plot_line", "&7Plot: &f{PLOT}",
                Vars.of("PLOT", plotName))));
        lore.add(GUIManager.color(tr(player, "bid_confirm_current_line", "&7Current bid: &e{AMOUNT}",
                Vars.of("AMOUNT", PlotAuctionService.money(plugin, plot.getCurrentBid())))));
        lore.add(GUIManager.color(tr(player, "bid_confirm_charge_line", "&7You will pay: &6{AMOUNT}",
                Vars.of("AMOUNT", PlotAuctionService.money(plugin, pinnedBid)))));
        lore.add(GUIManager.color(tr(player, "bid_confirm_time_line", "&7Time left: &f{TIME}",
                Vars.of("TIME", formatRemaining(player, plot, nowMillis)))));
        lore.add(GUIManager.color(tr(player, "bid_confirm_cut_line",
                "&7Seller receives: &a{CUT} &7({PERCENT}%)",
                Vars.of("CUT", PlotAuctionService.money(plugin,
                                PlotAuctionService.sellerCut(pinnedBid, percent)),
                        "PERCENT", PlotAuctionService.percentText(percent)))));
        lore.add(GUIManager.color(tr(player, "bid_confirm_fee_line",
                "&7House fee on this bid: &c{FEE} &7({FEE_PERCENT}%)",
                Vars.of("FEE", PlotAuctionService.money(plugin,
                                PlotAuctionService.houseFee(pinnedBid, percent)),
                        "FEE_PERCENT", PlotAuctionService.percentText(100.0D - percent)))));
        lore.add(" ");
        lore.add(GUIManager.color(tr(player, "bid_confirm_click_lore",
                "&aClick to place the bid shown above")));
        return lore;
    }

    public void handleClick(Player player, InventoryClickEvent event, BidConfirmHolder holder) {
        if (player == null || holder == null || event == null) return;
        event.setCancelled(true);
        if (event.getClickedInventory() == null
                || event.getView() == null
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        int slot = event.getRawSlot();
        if (slot == 11) {
            returnToAuctions(player, holder);
            return;
        }
        if (slot == 15) {
            cancel(player, holder, true);
            player.closeInventory();
            if (plugin.effects() != null) plugin.effects().playMenuClose(player);
            return;
        }
        if (slot != 13 || plugin.gui() == null || plugin.gui().auction() == null) return;

        BidResult result = plugin.gui().auction().confirmBid(
                player, null, holder.getQuote(), holder.getExpectedCurrentBid(),
                holder.getExpectedBidder(), true, System.currentTimeMillis());
        if (result != BidResult.INSUFFICIENT
                && result != BidResult.REJECTED
                && result != BidResult.BUSY
                && result != BidResult.CLAIM_LIMIT) {
            openByPlayer.remove(holder.getQuote().playerId(), holder.getQuote());
            player.closeInventory();
        }
    }

    public void onClose(Player player, BidConfirmHolder holder) {
        if (holder == null || holder.getQuote() == null) return;
        PinnedQuote quote = holder.getQuote();
        openByPlayer.remove(quote.playerId(), quote);
        if (quote.tryCancel() && player != null && player.isOnline()) {
            send(player, "auction_confirm_cancelled", null);
        }
    }

    public void returnToAuctions(Player player, BidConfirmHolder holder) {
        if (holder == null) return;
        cancel(player, holder, true);
        if (plugin.gui() == null || plugin.gui().auction() == null) return;
        plugin.gui().auction().open(player, holder.getReturnPage());
    }

    public void cancel(Player player, BidConfirmHolder holder, boolean notify) {
        if (holder == null || holder.getQuote() == null) return;
        PinnedQuote quote = holder.getQuote();
        openByPlayer.remove(quote.playerId(), quote);
        if (quote.tryCancel() && notify && player != null) {
            send(player, "auction_confirm_cancelled", null);
        }
    }

    void remember(PinnedQuote quote) {
        if (quote == null || quote.playerId() == null) return;
        PinnedQuote previous = openByPlayer.put(quote.playerId(), quote);
        if (previous != null && previous != quote && previous.state() == PinnedQuote.State.OPEN) {
            previous.tryCancel();
        }
    }

    PinnedQuote tracked(UUID playerId) {
        return playerId == null ? null : openByPlayer.get(playerId);
    }

    public void onQuit(UUID playerId) {
        if (playerId == null) return;
        PinnedQuote quote = openByPlayer.remove(playerId);
        if (quote != null) quote.tryCancel();
    }

    /**
     * Arm expiry on the bidder's entity scheduler. The retired callback only
     * flips the quote; it does not touch an inventory that may belong to
     * another region.
     */
    public void scheduleExpiry(Player player, PinnedQuote quote) {
        if (player == null || quote == null || plugin.scheduler() == null) return;
        long ticks = timeoutTicks();
        if (ticks <= 0L) return;
        plugin.scheduler().runEntityLater(player,
                () -> onScheduledExpiry(player, quote),
                () -> {
                    if (quote.expireFromScheduler()) {
                        openByPlayer.remove(quote.playerId(), quote);
                    }
                },
                ticks);
    }

    public void onScheduledExpiry(Player player, PinnedQuote quote) {
        if (quote == null || !quote.expireFromScheduler()) return;
        openByPlayer.remove(quote.playerId(), quote);
        if (player != null && player.isOnline()) {
            send(player, "auction_confirm_expired", null);
            error(player);
            closeIfShowing(player, quote);
        }
    }

    private void closeIfShowing(Player player, PinnedQuote quote) {
        try {
            InventoryView view = player.getOpenInventory();
            if (view == null || view.getTopInventory() == null) return;
            InventoryHolder holder = view.getTopInventory().getHolder();
            if (holder instanceof BidConfirmHolder confirm && confirm.getQuote() == quote) {
                player.closeInventory();
            }
        } catch (RuntimeException closed) {
            Safe.note("BidConfirmGUI.closeIfShowing", closed);
        }
    }

    private String formatRemaining(Player player, Plot plot, long nowMillis) {
        long end = plot == null ? 0L : plot.getAuctionEndTime();
        long remain = end <= 0L ? 0L : Math.max(0L, end - nowMillis);
        if (remain <= 0L) return tr(player, "auction_time_ended", "&cEnded");
        long seconds = remain / 1000L;
        return tr(player, "auction_time_format", "{DAYS}d {HOURS}h {MINUTES}m {SECONDS}s",
                Vars.of(
                        "DAYS", String.valueOf(seconds / 86_400L),
                        "HOURS", String.valueOf((seconds % 86_400L) / 3_600L),
                        "MINUTES", String.valueOf((seconds % 3_600L) / 60L),
                        "SECONDS", String.valueOf(seconds % 60L)));
    }

    private long timeoutMillis() {
        int seconds = timeoutSeconds();
        return seconds <= 0 ? 0L : seconds * 1000L;
    }

    private long timeoutTicks() {
        int seconds = timeoutSeconds();
        return seconds <= 0 ? 0L : seconds * 20L;
    }

    private int timeoutSeconds() {
        if (plugin.getConfig() == null) return 60;
        int seconds = plugin.getConfig().getInt("auction.confirm_timeout_seconds", 60);
        if (seconds < 0) return 0;
        return Math.min(seconds, 3_600);
    }

    private String tr(Player player, String key, String fallback) {
        if (plugin.gui() == null) return fallback;
        return plugin.gui().tr(player, key, fallback);
    }

    private String tr(Player player, String key, String fallback, Map<String, String> placeholders) {
        if (plugin.gui() == null) return apply(fallback, placeholders);
        return plugin.gui().tr(player, key, fallback, placeholders);
    }

    private List<String> trList(Player player, String key, List<String> fallback) {
        if (plugin.gui() == null) return fallback;
        return plugin.gui().trList(player, key, fallback);
    }

    private static String apply(String text, Map<String, String> placeholders) {
        if (text == null || placeholders == null) return text;
        for (Map.Entry<String, String> entry : placeholders.entrySet()) {
            String value = entry.getValue() == null ? "" : entry.getValue();
            text = text.replace("{" + entry.getKey() + "}", value);
        }
        return text;
    }

    private void send(Player player, String key, Map<String, String> placeholders) {
        if (player == null || plugin.msg() == null || key == null) return;
        if (placeholders == null || placeholders.isEmpty()) plugin.msg().send(player, key);
        else plugin.msg().send(player, key, placeholders);
    }

    private void error(Player player) {
        if (player != null && plugin.effects() != null) plugin.effects().playError(player);
    }
}
