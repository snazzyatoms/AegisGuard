package com.aegisguard.gui;

import com.aegisguard.util.Vars;
import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.data.Zone;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

import java.util.List;
import java.util.UUID;

/** Explicit confirmation before a no-cost ownership transfer. */
public class TransferConfirmGUI {
    private final AegisGuard plugin;
    public TransferConfirmGUI(AegisGuard plugin) { this.plugin = plugin; }
    public static final class TransferConfirmHolder implements InventoryHolder {
        private final UUID plotId, recipientId;
        public TransferConfirmHolder(UUID plotId, UUID recipientId) { this.plotId = plotId; this.recipientId = recipientId; }
        public UUID getPlotId() { return plotId; } public UUID getRecipientId() { return recipientId; }
        @Override public Inventory getInventory() { return null; }
    }
    public void open(Player owner, Plot plot, OfflinePlayer recipient) {
        if (owner == null || plot == null || recipient == null || !canTransfer(owner, plot, recipient.getUniqueId())) {
            if (owner != null) plugin.effects().playError(owner);
            return;
        }
        Inventory inv = Bukkit.createInventory(new TransferConfirmHolder(plot.getPlotId(), recipient.getUniqueId()), 27,
                plugin.gui().title(owner, "transfer_confirm_title", "&cConfirm Transfer"));
        for (int i = 0; i < 27; i++) inv.setItem(i, GUIManager.getFiller());
        inv.setItem(13, GUIManager.createItem(Material.WRITABLE_BOOK, tr(owner, "transfer_confirm_details_name", "&eTransfer Ownership"),
                trList(owner, "transfer_confirm_details_lore", List.of(
                        "&7Plot: &f" + plotName(plot),
                        "&7Recipient: &f" + name(recipient),
                        " ",
                        "&cListings clear. Active deposits are",
                        "&crefunded or queued before transfer."))));
        inv.setItem(11, GUIManager.createItem(Material.EMERALD_BLOCK, tr(owner, "transfer_confirm_accept", "&aConfirm Transfer"),
                trList(owner, "transfer_confirm_accept_lore", List.of("&7Transfer this plot now."))));
        inv.setItem(15, GUIManager.createItem(Material.ARROW, tr(owner, "button_back", "&fBack"),
                trList(owner, "back_lore", List.of("&7Return without transferring."))));
        inv.setItem(22, GUIManager.createItem(Material.BARRIER, tr(owner, "button_exit", "&cClose"),
                trList(owner, "exit_lore", List.of("&7Close this menu."))));
        owner.openInventory(inv); plugin.effects().playMenuFlip(owner);
    }
    public void handleClick(Player player, InventoryClickEvent e, TransferConfirmHolder holder) {
        e.setCancelled(true); if (e.getClickedInventory() != e.getView().getTopInventory()) return;
        if (e.getRawSlot() == 15) {
            Plot plot = find(holder.getPlotId());
            if (plot != null) plugin.gui().plotStatus().open(player, plot);
            else plugin.gui().openMain(player);
            return;
        }
        if (e.getRawSlot() == 22) {
            player.closeInventory();
            plugin.effects().playMenuClose(player);
            return;
        }
        if (e.getRawSlot() != 11) return;
        Plot plot = find(holder.getPlotId());
        OfflinePlayer recipient = Bukkit.getOfflinePlayer(holder.getRecipientId());
        if (plot == null || !canTransfer(player, plot, recipient.getUniqueId())) {
            if (plot != null && recipientAtLimit(plot, recipient.getUniqueId())) {
                sendRecipientAtLimit(player, plot, name(recipient));
            }
            plugin.effects().playError(player);
            player.closeInventory();
            return;
        }
        if (plugin.succession() != null && plugin.succession().enabled()
                && !plugin.succession().canTransferNow(plot)) {
            long wait = Math.max(1L, plugin.succession().remainingTransferCooldown(plot.getPlotId()) / 1000L);
            player.sendMessage(GUIManager.color(tr(player, "transfer_cooldown",
                    "&cWait {SECONDS}s before transferring this plot again.")
                    .replace("{SECONDS}", String.valueOf(wait))));
            plugin.effects().playError(player);
            return;
        }
        UUID previous = plot.getOwner();
        String previousName = plot.getOwnerName();
        if (!settleBeforeTransfer(plot, player)) {
            player.sendMessage(GUIManager.color(tr(player, "auction_state_busy",
                    "&eThat auction is busy right now; try again in a moment.")));
            plugin.effects().playError(player);
            return;
        }
        plot.setForSale(false, 0);
        plot.setForRent(false, 0);
        plot.clearRenter();
        plugin.territoryLife().clearOffer(plot.getPlotId());
        Plot.PurchaseRecord paidByGiver = plot.purchaseRecord();
        plugin.store().changePlotOwner(plot, recipient.getUniqueId(), name(recipient));
        plugin.store().savePlot(plot);
        if (plugin.succession() != null) {
            plugin.succession().recordTransfer(plot, previous, previousName, recipient.getUniqueId(), player);
        }
        if (plugin.getMapHooks() != null) plugin.getMapHooks().reload();
        plugin.effects().playConfirm(player);
        player.sendMessage(GUIManager.color(tr(player, "transfer_confirm_success",
                "&aTransferred plot to &f{PLAYER}&a.").replace("{PLAYER}", name(recipient))));
        // The refund stays bound to whoever paid for the claim (#212) — warn
        // the giver that it no longer applies while the recipient owns it.
        if (paidByGiver != null && paidByGiver.payer() != null
                && paidByGiver.payer().equals(player.getUniqueId())
                && paidByGiver.price() > 0.0) {
            double amount = com.aegisguard.economy.RefundMath.amount(
                    paidByGiver.price(), com.aegisguard.economy.RefundMath.percent(plugin));
            player.sendMessage(GUIManager.color(tr(player, "transfer_refund_notice",
                    "&7The unclaim refund of &f{AMOUNT}&7 no longer applies; it returns to you only if you get this claim back.",
                    com.aegisguard.util.Vars.of("AMOUNT",
                            com.aegisguard.economy.RefundMath.format(plugin, amount, paidByGiver.currency())))));
        }
        plugin.gui().openMain(player);
    }

    /**
     * Refund the auction bid, the rental deposit, and zone deposits before
     * ownership changes. Returns false when the plot lock is busy; nothing
     * was mutated and the caller must tell the player to retry.
     */
    private boolean settleBeforeTransfer(Plot plot, Player actor) {
        com.aegisguard.territory.PlotEscrow escrow = plugin.plotEscrow();
        if (escrow == null) return false;
        return escrow.settleBeforeOwnershipChange(plot,
                actor == null ? null : actor.getUniqueId(),
                "Auction ended by plot transfer")
                != com.aegisguard.territory.PlotEscrow.Result.BUSY;
    }

    private boolean canTransfer(Player owner, Plot plot, UUID recipient) {
        return recipient != null && !recipient.equals(owner.getUniqueId()) && plot.isOwner(owner.getUniqueId())
                && plot.canManage(owner, plugin) && plugin.store().getPlotAt(owner.getLocation()) == plot
                && !recipientAtLimit(plot, recipient);
    }

    /**
     * The recipient-side claim cap (#226): alt accounts could farm capped
     * first claims and gift the land to a main account. Only counts when the
     * recipient cannot bypass; the toggle turns the check off entirely.
     */
    private boolean recipientAtLimit(Plot plot, UUID recipient) {
        return com.aegisguard.selection.ClaimLimits.transferClaimLimitEnabled(plugin)
                && !com.aegisguard.selection.ClaimLimits.canReceive(
                        plugin, recipient, Bukkit.getWorld(plot.getWorld()));
    }

    private void sendRecipientAtLimit(Player owner, Plot plot, String recipientName) {
        int max = com.aegisguard.selection.ClaimLimits.maxClaims(plugin, Bukkit.getWorld(plot.getWorld()));
        owner.sendMessage(GUIManager.color(tr(owner, "transfer_recipient_at_limit",
                "&c{PLAYER} already owns the maximum of {MAX} claims.",
                com.aegisguard.util.Vars.of(
                        "PLAYER", recipientName,
                        "MAX", String.valueOf(max)))));
    }
    private Plot find(UUID id) {
        return plugin.store().getAllPlots().stream()
                .filter(p -> p != null && id.equals(p.getPlotId())).findFirst().orElse(null);
    }
    private String plotName(Plot p) {
        return p.getPlotName() == null || p.getPlotName().isBlank() ? "Plot" : p.getPlotName();
    }
    private String name(OfflinePlayer p) {
        return p.getName() == null ? p.getUniqueId().toString() : p.getName();
    }
    private String tr(Player p, String k, String f) { return plugin.gui().tr(p, k, f); }

    private String tr(Player p, String k, String f, java.util.Map<String, String> vars) {
        return plugin.gui().tr(p, k, f, vars);
    }
    private List<String> trList(Player p, String k, List<String> f) { return plugin.gui().trList(p, k, f); }
}
