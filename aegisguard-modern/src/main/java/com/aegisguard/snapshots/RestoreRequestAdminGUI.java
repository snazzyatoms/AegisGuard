package com.aegisguard.snapshots;

import com.aegisguard.util.Vars;
import com.aegisguard.AegisGuard;
import com.aegisguard.gui.GUIManager;
import com.aegisguard.gui.GuiClicks;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Recovery-menu browser for pending owner restore requests.
 * Left-click arms a ticket, a second left-click approves it, right-click denies it.
 */
public final class RestoreRequestAdminGUI {

    private static final int SIZE = 54;
    private static final int PER_PAGE = 45;
    private static final int SLOT_PREV = 45;
    private static final int SLOT_BACK = 49;
    private static final int SLOT_NEXT = 53;

    private final AegisGuard plugin;

    public RestoreRequestAdminGUI(AegisGuard plugin) {
        this.plugin = plugin;
    }

    public static final class QueueHolder implements InventoryHolder {
        private final List<UUID> requestIds;
        private final int page;
        private final UUID armed;

        public QueueHolder(List<UUID> requestIds, int page, UUID armed) {
            this.requestIds = List.copyOf(requestIds);
            this.page = page;
            this.armed = armed;
        }

        public int page() { return page; }
        @Override public Inventory getInventory() { return null; }
    }

    public void open(Player player) {
        open(player, 0, null);
    }

    public void open(Player player, int page, UUID armed) {
        if (player == null) return;
        RestoreRequestService requests = plugin.restoreRequests();
        if (requests == null || !requests.canReview(player)) {
            if (plugin.gui() != null) {
                player.sendMessage(ChatColor.translateAlternateColorCodes('&',
                        plugin.gui().tr(player, "backup_restore_staff_denied_perm",
                                "&cYou cannot review restore requests.")));
            }
            plugin.effects().playError(player);
            return;
        }
        List<RestoreRequest> pending = requests.pending();
        List<UUID> ids = pending.stream().map(RestoreRequest::id).toList();
        int maxPage = Math.max(0, (ids.size() - 1) / PER_PAGE);
        page = Math.max(0, Math.min(page, maxPage));
        QueueHolder holder = new QueueHolder(ids, page, armed);
        Inventory inv = Bukkit.createInventory(holder, SIZE,
                plugin.gui().title(player, "restore_queue_title", "&dRestore Requests"));
        ItemStack filler = GUIManager.getFiller();
        for (int slot = 45; slot < SIZE; slot++) inv.setItem(slot, filler);

        if (pending.isEmpty()) {
            inv.setItem(22, GUIManager.createItem(Material.BARRIER,
                    plugin.gui().tr(player, "restore_queue_empty_name", "&7No pending requests"),
                    plugin.gui().trList(player, "restore_queue_empty_lore", List.of(
                            "&7Owners have not asked to roll a plot back."))));
        } else {
            int start = page * PER_PAGE;
            for (int i = 0; i < PER_PAGE && start + i < pending.size(); i++) {
                RestoreRequest request = pending.get(start + i);
                boolean isArmed = request.id().equals(armed);
                String when = new SimpleDateFormat("MMM d, HH:mm", Locale.ROOT)
                        .format(new Date(request.snapshotTimestamp()));
                Map<String, String> ph = Vars.of(
                        "PLAYER", request.requesterName(),
                        "PLOT", request.plotName(),
                        "TIME", when,
                        "ID", request.shortId());
                inv.setItem(i, GUIManager.createItem(
                        isArmed ? Material.LIME_DYE : Material.PAPER,
                        plugin.gui().tr(player, "restore_queue_item_name", "&f{PLAYER}", ph),
                        plugin.gui().trList(player,
                                isArmed ? "restore_queue_item_lore_armed" : "restore_queue_item_lore",
                                isArmed
                                        ? List.of("&7Plot: &f{PLOT}", "&7Point: &f{TIME}", "&7Id: &f{ID}",
                                        " ", "&eLeft-click to approve this restore.", "&cRight-click to deny it.")
                                        : List.of("&7Plot: &f{PLOT}", "&7Point: &f{TIME}", "&7Id: &f{ID}",
                                        " ", "&aLeft-click again to approve.", "&cRight-click to deny."),
                                ph)));
            }
        }
        if (page > 0) {
            inv.setItem(SLOT_PREV, GUIManager.createItem(Material.ARROW,
                    plugin.gui().tr(player, "button_prev", "&fPrevious Page"), List.of()));
        }
        if (page < maxPage) {
            inv.setItem(SLOT_NEXT, GUIManager.createItem(Material.ARROW,
                    plugin.gui().tr(player, "button_next", "&fNext Page"), List.of()));
        }
        inv.setItem(SLOT_BACK, GUIManager.createItem(Material.ARROW,
                plugin.gui().tr(player, "button_back_staff", "&fReturn to Staff Tools"),
                plugin.gui().trList(player, "back_staff_lore",
                        List.of("&7Return to the staff tool categories."))));
        player.openInventory(inv);
    }

    public void handleClick(Player player, InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof QueueHolder holder)) return;
        event.setCancelled(true);
        RestoreRequestService requests = plugin.restoreRequests();
        if (requests == null || !requests.canReview(player)) {
            player.closeInventory();
            return;
        }
        int slot = event.getRawSlot();
        if (slot == SLOT_BACK) {
            player.closeInventory();
            plugin.gui().admin().open(player, com.aegisguard.gui.AdminGUI.Category.RECOVERY);
            return;
        }
        if (slot == SLOT_PREV && holder.page() > 0) {
            open(player, holder.page() - 1, null);
            return;
        }
        if (slot == SLOT_NEXT) {
            open(player, holder.page() + 1, null);
            return;
        }
        if (slot < 0 || slot >= PER_PAGE) return;
        int index = holder.page() * PER_PAGE + slot;
        if (index >= holder.requestIds.size()) return;
        UUID id = holder.requestIds.get(index);
        String token = id.toString();
        if (GuiClicks.alternate(event)) {
            requests.deny(player, token);
            open(player, holder.page(), null);
            return;
        }
        if (!GuiClicks.primary(event)) return;
        if (!id.equals(holder.armed)) {
            open(player, holder.page(), id);
            return;
        }
        requests.approve(player, token);
        open(player, holder.page(), null);
    }
}
