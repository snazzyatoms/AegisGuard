package com.aegisguard.gui;

import com.aegisguard.AegisGuard;
import com.aegisguard.claimblocks.ClaimBlockManager;
import com.aegisguard.data.Plot;
import com.aegisguard.economy.CurrencyType;
import com.aegisguard.market.PinnedQuote;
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
 * Confirmation step before a plot sale debit. The holder stores the price the
 * buyer was shown ({@link PinnedQuote}). Auction bid confirms (#224) reuse
 * that quote rather than a second pin/lock/timeout mechanism; this screen is
 * the sale-specific presentation (name, size, owner, price, claim consequences).
 */
public class SaleConfirmGUI {

    private final AegisGuard plugin;
    /** The quote currently shown to each buyer. One screen per player. */
    private final ConcurrentHashMap<UUID, PinnedQuote> openByPlayer = new ConcurrentHashMap<>();

    public SaleConfirmGUI(AegisGuard plugin) {
        this.plugin = plugin;
    }

    public static final class SaleConfirmHolder implements InventoryHolder {
        private final PinnedQuote quote;
        private final UUID expectedOwner;
        private final int returnPage;
        /** Local Market plot this browse was opened from, so Back can return there. */
        private final UUID returnPlotId;

        public SaleConfirmHolder(PinnedQuote quote, UUID expectedOwner, int returnPage, UUID returnPlotId) {
            this.quote = quote;
            this.expectedOwner = expectedOwner;
            this.returnPage = returnPage;
            this.returnPlotId = returnPlotId;
        }

        public PinnedQuote getQuote() { return quote; }
        public UUID getExpectedOwner() { return expectedOwner; }
        public int getReturnPage() { return returnPage; }
        public UUID getReturnPlotId() { return returnPlotId; }

        @Override
        public Inventory getInventory() { return null; }
    }

    public void open(Player player, Plot plot, int returnPage) {
        open(player, plot, returnPage, null);
    }

    public void open(Player player, Plot plot, int returnPage, UUID returnPlotId) {
        if (player == null || plot == null) return;
        double price = plot.getSalePrice();
        if (!plot.isForSale() || !Double.isFinite(price) || price <= 0.0D) {
            send(player, "market-listing-unavailable", Vars.of());
            if (plugin.effects() != null) plugin.effects().playError(player);
            return;
        }
        if (player.getUniqueId().equals(plot.getOwner())) {
            send(player, "market-buy-own", Vars.of());
            if (plugin.effects() != null) plugin.effects().playError(player);
            return;
        }

        long now = System.currentTimeMillis();
        PinnedQuote quote = PinnedQuote.pin(
                plot.getPlotId(), player.getUniqueId(), price, now, timeoutMillis());
        remember(quote);

        Inventory inv = Bukkit.createInventory(
                new SaleConfirmHolder(quote, plot.getOwner(), Math.max(0, returnPage), returnPlotId),
                27,
                plugin.gui().title(player, "sale_confirm_title", "&6Confirm Purchase"));

        ItemStack filler = GUIManager.getFiller();
        for (int i = 0; i < 27; i++) inv.setItem(i, filler);

        inv.setItem(13, GUIManager.createItem(
                Material.EMERALD_BLOCK,
                tr(player, "sale_confirm_name", "&aConfirm Purchase"),
                confirmationLore(player, plot, price)));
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

    /**
     * Lines shown on the confirm item: the pinned price (already formatted)
     * plus what the purchase does to the buyer's claim slots and claim blocks.
     */
    public List<String> confirmationLore(Player player, Plot plot, double pinnedPrice) {
        List<String> lore = new ArrayList<>();
        String price = formatPrice(pinnedPrice);
        String owner = ownerName(plot);
        String plotName = plotDisplayName(plot, owner);
        String size = (plot.getX2() - plot.getX1() + 1) + "x" + (plot.getZ2() - plot.getZ1() + 1);
        long area = Math.max(0, plot.getArea());

        lore.add(GUIManager.color(tr(player, "sale_confirm_plot_line", "&7Plot: &f{PLOT}",
                Vars.of("PLOT", plotName))));
        lore.add(GUIManager.color(tr(player, "sale_confirm_size_line", "&7Size: &e{SIZE}",
                Vars.of("SIZE", size))));
        lore.add(GUIManager.color(tr(player, "sale_confirm_owner_line", "&7Owner: &f{OWNER}",
                Vars.of("OWNER", owner))));
        lore.add(GUIManager.color(tr(player, "sale_confirm_price_line", "&7Price: &6{PRICE}",
                Vars.of("PRICE", price))));
        lore.add(" ");
        lore.addAll(claimLines(player, area));
        lore.add(" ");
        lore.add(GUIManager.color(tr(player, "sale_confirm_click_lore",
                "&aClick to pay the price shown above")));
        return lore;
    }

    private List<String> claimLines(Player player, long area) {
        List<String> lines = new ArrayList<>();
        int current = 0;
        if (plugin.store() != null && player != null) {
            current = plugin.store().getPlots(player.getUniqueId()).size();
        }
        int max = 0;
        if (plugin.cfg() != null && player != null) {
            max = plugin.cfg().getWorldMaxClaims(player.getWorld());
        }
        int after = current + 1;
        boolean admin = player != null && plugin.isAdmin(player);
        if (max > 0) {
            lines.add(GUIManager.color(tr(player, "sale_confirm_claims_line",
                    "&7Claim slots after purchase: &f{AFTER}&7/&f{MAX}",
                    Vars.of("AFTER", String.valueOf(after), "MAX", String.valueOf(max)))));
            if (!admin && current >= max) {
                lines.add(GUIManager.color(tr(player, "sale_confirm_claims_blocked_line",
                        "&cYou already hold {CURRENT} of {MAX} claims. Confirming will not buy this plot.",
                        Vars.of("CURRENT", String.valueOf(current), "MAX", String.valueOf(max)))));
            }
        } else {
            lines.add(GUIManager.color(tr(player, "sale_confirm_claims_unlimited_line",
                    "&7This purchase uses one claim slot. This world has no claim limit.")));
        }
        lines.add(GUIManager.color(tr(player, "sale_confirm_blocks_line",
                "&7This plot uses &e{AREA} &7claim blocks, which count against you after you buy.",
                Vars.of("AREA", String.valueOf(area)))));

        boolean blocksOn = plugin.cfg() == null || plugin.cfg().raw() == null
                || plugin.cfg().raw().getBoolean("claim_blocks.enabled", true);
        ClaimBlockManager blocks = plugin.claimBlocks();
        if (blocksOn && blocks != null && player != null) {
            long available = Math.max(0L, blocks.getAvailableBlocks(player.getUniqueId()));
            long left = Math.max(0L, available - area);
            lines.add(GUIManager.color(tr(player, "sale_confirm_blocks_after_line",
                    "&7Free claim blocks after purchase: &e{LEFT}",
                    Vars.of("LEFT", String.valueOf(left)))));
        }
        return lines;
    }

    public void handleClick(Player player, InventoryClickEvent event, SaleConfirmHolder holder) {
        if (player == null || holder == null || event == null) return;
        event.setCancelled(true);
        if (event.getClickedInventory() == null
                || event.getView() == null
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        int slot = event.getRawSlot();
        if (slot == 11) {
            returnToMarket(player, holder);
            return;
        }
        if (slot == 15) {
            cancel(player, holder, true);
            player.closeInventory();
            if (plugin.effects() != null) plugin.effects().playMenuClose(player);
            return;
        }
        if (slot != 13) return;

        PlotMarketGUI.BuyResult result = plugin.gui().market().confirmPurchase(
                player, holder.getQuote(), holder.getExpectedOwner());
        if (result != PlotMarketGUI.BuyResult.SUCCESS
                && result != PlotMarketGUI.BuyResult.INSUFFICIENT
                && result != PlotMarketGUI.BuyResult.BUSY
                && result != PlotMarketGUI.BuyResult.CLAIM_LIMIT) {
            player.closeInventory();
        }
    }

    /**
     * Back, exit, or the inventory closing. A quote that was already consumed
     * (the debit started) or expired is left alone so a close during purchase
     * cannot masquerade as a cancel.
     */
    public void onClose(Player player, SaleConfirmHolder holder) {
        if (holder == null || holder.getQuote() == null) return;
        PinnedQuote quote = holder.getQuote();
        // Drop the tracking entry even when the quote was already consumed,
        // so a finished purchase does not linger until quit.
        openByPlayer.remove(quote.playerId(), quote);
        if (quote.tryCancel() && player != null && player.isOnline()) {
            send(player, "market_sale_confirm_cancelled", Vars.of());
        }
    }

    /** Back returns to the same market page and, when set, the same Local Market plot. */
    public void returnToMarket(Player player, SaleConfirmHolder holder) {
        if (holder == null) return;
        cancel(player, holder, true);
        if (plugin.gui() == null || plugin.gui().market() == null) return;
        plugin.gui().market().open(player, holder.getReturnPage(), holder.getReturnPlotId());
    }

    public void cancel(Player player, SaleConfirmHolder holder, boolean notify) {
        if (holder == null || holder.getQuote() == null) return;
        PinnedQuote quote = holder.getQuote();
        openByPlayer.remove(quote.playerId(), quote);
        if (quote.tryCancel() && notify && player != null) {
            send(player, "market_sale_confirm_cancelled", Vars.of());
        }
    }

    /** Records the quote shown to its player. A previous open quote is cancelled. */
    void remember(PinnedQuote quote) {
        if (quote == null || quote.playerId() == null) return;
        PinnedQuote previous = openByPlayer.put(quote.playerId(), quote);
        if (previous != null && previous != quote && previous.state() == PinnedQuote.State.OPEN) {
            previous.tryCancel();
        }
    }

    /** The quote currently tracked for this player, if any. */
    PinnedQuote tracked(UUID playerId) {
        return playerId == null ? null : openByPlayer.get(playerId);
    }

    /** Quit: drop the open quote without a chat line. The close event may also run. */
    public void onQuit(UUID playerId) {
        if (playerId == null) return;
        PinnedQuote quote = openByPlayer.remove(playerId);
        if (quote != null) quote.tryCancel();
    }

    /**
     * Arm the expiry on the buyer's entity scheduler. The retired callback
     * only flips the quote; it does not touch the inventory, which may already
     * belong to another region.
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

    /** Invoked on the player's region thread when the confirm delay elapses. */
    public void onScheduledExpiry(Player player, PinnedQuote quote) {
        if (quote == null || !quote.expireFromScheduler()) return;
        openByPlayer.remove(quote.playerId(), quote);
        if (player != null && player.isOnline()) {
            send(player, "market_sale_confirm_expired", Vars.of());
            if (plugin.effects() != null) plugin.effects().playError(player);
            closeIfShowing(player, quote);
        }
    }

    private void closeIfShowing(Player player, PinnedQuote quote) {
        try {
            InventoryView view = player.getOpenInventory();
            if (view == null || view.getTopInventory() == null) return;
            InventoryHolder holder = view.getTopInventory().getHolder();
            if (holder instanceof SaleConfirmHolder confirm
                    && confirm.getQuote() == quote) {
                player.closeInventory();
            }
        } catch (RuntimeException closed) {
            // The player may already be disconnecting; the quote is already expired.
            Safe.note("SaleConfirmGUI.closeIfShowing", closed);
        }
    }

    private long timeoutMillis() {
        int seconds = timeoutSeconds();
        if (seconds <= 0) return 0L;
        return seconds * 1000L;
    }

    private long timeoutTicks() {
        int seconds = timeoutSeconds();
        if (seconds <= 0) return 0L;
        return seconds * 20L;
    }

    private int timeoutSeconds() {
        if (plugin.cfg() == null || plugin.cfg().raw() == null) return 60;
        return plugin.cfg().raw().getInt("market.sale_confirm_timeout_seconds", 60);
    }

    private String formatPrice(double price) {
        if (plugin.eco() == null) return String.valueOf(price);
        String formatted = plugin.eco().format(price, CurrencyType.VAULT);
        return formatted == null || formatted.isBlank() ? String.valueOf(price) : formatted;
    }

    private String ownerName(Plot plot) {
        if (plot == null) return "";
        String owner = plot.getOwnerName();
        return owner == null || owner.isBlank() ? "" : owner;
    }

    private String plotDisplayName(Plot plot, String owner) {
        if (plot == null) return owner;
        String name = plot.getPlotName();
        if (name != null && !name.isBlank()) return name;
        return owner == null ? "" : owner;
    }

    private String tr(Player player, String key, String fallback) {
        if (plugin.gui() == null) return fallback;
        return plugin.gui().tr(player, key, fallback);
    }

    private String tr(Player player, String key, String fallback, Map<String, String> placeholders) {
        if (plugin.gui() == null) return fallback;
        return plugin.gui().tr(player, key, fallback, placeholders);
    }

    private List<String> trList(Player player, String key, List<String> fallback) {
        if (plugin.gui() == null) return fallback;
        return plugin.gui().trList(player, key, fallback);
    }

    private void send(Player player, String key, Map<String, String> placeholders) {
        if (player == null || plugin.msg() == null) return;
        if (placeholders == null || placeholders.isEmpty()) plugin.msg().send(player, key);
        else plugin.msg().send(player, key, placeholders);
    }
}
