package com.aegisguard.snapshots;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.gui.GUIManager;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Owner-facing backup browser for /ag backup: every restore point on the plot
 * you own, newest first. Click an entry once to arm the restore, again to
 * confirm — the same confirm-gated flow as /ag backup restore. Honors
 * self_backup.restore_mode (staff mode shows a "contact staff" hint instead).
 */
public final class BackupGUI {

    private static final int SIZE = 54;
    private static final int PER_PAGE = 45;
    private static final int SLOT_NEW = 49;
    private static final int SLOT_CLOSE = 53;
    private static final int SLOT_PREV = 45;
    private static final int SLOT_NEXT = 46;
    private static final SimpleDateFormat FMT = new SimpleDateFormat("MMM d, HH:mm");

    private final AegisGuard plugin;

    public BackupGUI(AegisGuard plugin) {
        this.plugin = plugin;
    }

    public static final class BackupHolder implements InventoryHolder {
        private final UUID plotId;
        private final List<UUID> snapshotIds;
        private final int page;
        private final UUID armed;

        public BackupHolder(UUID plotId, List<UUID> snapshotIds, int page, UUID armed) {
            this.plotId = plotId;
            this.snapshotIds = List.copyOf(snapshotIds);
            this.page = page;
            this.armed = armed;
        }

        public UUID getPlotId() { return plotId; }
        public int getPage() { return page; }
        @Override public Inventory getInventory() { return null; }
    }

    public void open(Player player, Plot plot, int page) {
        open(player, plot, page, null);
    }

    private void open(Player player, Plot plot, int page, UUID armed) {
        if (plot == null || !plot.isOwner(player.getUniqueId()) && !plugin.isAdmin(player)) {
            sendKey(player, "backup_gui_own_plot",
                    "&cYou can only manage backups on a plot you own.");
            return;
        }
        List<ClaimSnapshot> snaps = plugin.snapshots().getSnapshotsForPlot(plot.getPlotId());
        List<UUID> ids = new ArrayList<>();
        for (ClaimSnapshot s : snaps) if (s != null) ids.add(s.getSnapshotId());

        int maxPage = Math.max(0, (ids.size() - 1) / PER_PAGE);
        page = Math.max(0, Math.min(page, maxPage));
        BackupHolder holder = new BackupHolder(plot.getPlotId(), ids, page, armed);
        Inventory inv = Bukkit.createInventory(holder, SIZE,
                title(player, "backup_gui_title", "&6Backups — {PLOT}",
                        Map.of("PLOT", plot.getPlotName() == null ? "plot" : plot.getPlotName())));

        ItemStack filler = GUIManager.getFiller();
        for (int slot : new int[]{45, 47, 48, 50, 51, 52}) inv.setItem(slot, filler);

        List<String> warningLore = new ArrayList<>(trList(player, "backup_warning_lore", List.of(
                "&7Backups save your plot's data — settings,",
                "&7roles, members, bans, boards, and looks.",
                "&7Restoring rewinds those to the point you",
                "&7pick; it never touches money, land size,",
                "&7sales, rentals, levels, or what's in",
                "&7your chests right now.",
                " ")));
        warningLore.addAll(engineNote(player));
        warningLore.addAll(trList(player, "backup_risk_lore", List.of(
                " ",
                "&cUse restores at your own risk.",
                "&7A restore can't be undone — later",
                "&7changes are lost. If something goes",
                "&7wrong, ask a server admin — staff",
                "&7keep their own deeper restore points.")));
        inv.setItem(4, GUIManager.createItem(Material.OAK_SIGN,
                tr(player, "backup_warning_name", "&e⚠ Read before restoring"), warningLore));

        int start = page * PER_PAGE;
        boolean staffMode = "staff".equalsIgnoreCase(
                plugin.getConfig().getString("self_backup.restore_mode", "self"));
        for (int i = 0; i < PER_PAGE && start + i < ids.size(); i++) {
            ClaimSnapshot s = find(snaps, ids.get(start + i));
            if (s == null) continue;
            boolean isArmed = ids.get(start + i).equals(armed);
            List<String> lore = new ArrayList<>();
            lore.add("§7" + (s.getReason() == null
                    ? tr(player, "backup_item_reason_default", "Snapshot") : s.getReason()));
            lore.add("§8" + FMT.format(new Date(s.getTimestamp())));
            lore.add(" ");
            if (staffMode) {
                lore.addAll(trList(player, "backup_item_lore_staff", List.of(
                        "&7Restores go through staff —",
                        "&7ask an admin to roll this back.")));
            } else if (isArmed) {
                lore.addAll(trList(player, "backup_item_lore_armed", List.of(
                        "&e⚠ Click again to restore!",
                        "&7This rewinds the plot to this point.",
                        "&8Can't be undone — later changes are lost.",
                        "&8At your own risk — admins can help if it goes wrong.")));
            } else {
                lore.addAll(trList(player, "backup_item_lore_idle", List.of(
                        "&aClick to arm a restore,",
                        "&aclick again to confirm.")));
            }
            inv.setItem(i, GUIManager.createItem(
                    isArmed ? Material.TNT : Material.CLOCK,
                    tr(player, isArmed ? "backup_item_name_armed" : "backup_item_name",
                            isArmed ? "&c⚠ Restore {TIME}" : "&f{TIME}",
                            Map.of("TIME", FMT.format(new Date(s.getTimestamp())))),
                    lore));
        }

        if (page > 0) inv.setItem(SLOT_PREV, GUIManager.createItem(Material.ARROW,
                tr(player, "button_prev", "&fPrevious Page"),
                trList(player, "button_page", List.of("&7Page: &f{PAGE}"),
                        Map.of("PAGE", String.valueOf(page)))));
        if (page < maxPage) inv.setItem(SLOT_NEXT, GUIManager.createItem(Material.ARROW,
                tr(player, "button_next", "&fNext Page"),
                trList(player, "button_page", List.of("&7Page: &f{PAGE}"),
                        Map.of("PAGE", (page + 2) + "/" + (maxPage + 1)))));
        inv.setItem(SLOT_NEW, GUIManager.createItem(Material.EMERALD,
                tr(player, "backup_new_name", "&a✚ New backup"),
                trList(player, "backup_new_lore", List.of(
                        "&7Snapshot this plot right now.",
                        "&7Same as /ag backup."))));
        inv.setItem(SLOT_CLOSE, GUIManager.createItem(Material.BARRIER,
                tr(player, "button_exit", "&c✖ Close"), List.of()));
        player.openInventory(inv);
    }

    /**
     * Engine-aware dependency note: the built-in engine restores blocks with no add-ons,
     * a WorldEdit/FAWE engine restores through that add-on, and no engine means data-only.
     */
    private List<String> engineNote(Player player) {
        BuildBackupService service = plugin.snapshots() == null
                ? null : plugin.snapshots().buildBackup();
        if (service instanceof NativeBuildBackupService) {
            return trList(player, "backup_engine_native", List.of(
                    "&8Full block restores are built in —",
                    "&8no add-ons needed, even on Folia.",
                    "&8Chests keep what's in them now; signs",
                    "&8get their saved text back."));
        }
        if (service != null && service.isReady()) {
            return trList(player, "backup_engine_worldedit", List.of(
                    "&8Block restores run through this server's",
                    "&8world-edit add-on (WorldEdit or FAWE).",
                    "&8Chests keep what's in them now."));
        }
        return trList(player, "backup_engine_none", List.of(
                "&8This server has no block-restore engine —",
                "&8restores are data-only. Ask staff about",
                "&8enabling the built-in engine or WorldEdit."));
    }

    /** GUIListener dispatch. Owner + permission re-checked on every click. */
    public void handleClick(Player player, InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof BackupHolder holder)) return;
        Plot plot = plugin.store() == null ? null : plugin.store().getPlotById(holder.getPlotId());
        if (plot == null || (!plot.isOwner(player.getUniqueId()) && !plugin.isAdmin(player))
                || (!player.hasPermission("aegis.backup") && !plugin.isAdmin(player))) {
            player.closeInventory();
            sendKey(player, "backup_gui_own_plot",
                    "&cYou can only manage backups on a plot you own.");
            return;
        }
        int slot = e.getRawSlot();
        if (slot == SLOT_CLOSE) { player.closeInventory(); return; }
        if (slot == SLOT_PREV && holder.getPage() > 0) {
            open(player, plot, holder.getPage() - 1);
            return;
        }
        if (slot == SLOT_NEXT) {
            open(player, plot, holder.getPage() + 1);
            return;
        }
        if (slot == SLOT_NEW) {
            player.closeInventory();
            player.performCommand("aegis backup create");
            return;
        }
        if (slot < 0 || slot >= PER_PAGE) return;
        int index = holder.getPage() * PER_PAGE + slot;
        if (index >= holder.snapshotIds.size()) return;
        UUID snapshotId = holder.snapshotIds.get(index);

        if ("staff".equalsIgnoreCase(plugin.getConfig().getString("self_backup.restore_mode", "self"))) {
            sendKey(player, "backup_restore_staff_only",
                    "&cRestores here are staff-approved — ask an admin to roll this plot back.");
            return;
        }
        if (!snapshotId.equals(holder.armed)) {
            open(player, plot, holder.getPage(), snapshotId); // arm it
            return;
        }
        long cooldownLeft = plugin.snapshots().selfRestore().cooldownRemainingMillis(player.getUniqueId());
        if (cooldownLeft > 0L) {
            player.closeInventory();
            sendKey(player, "backup_restore_cooldown",
                    "&eYou can restore again in &f{MINUTES}&e minute(s).",
                    Map.of("MINUTES", String.valueOf(Math.max(1L, cooldownLeft / 60_000L))));
            return;
        }
        player.closeInventory();
        restore(player, plot, snapshotId);
    }

    /** Same self-service restore the command path runs — safe scopes, live chests, durable. */
    private void restore(Player player, Plot plot, UUID snapshotId) {
        sendKey(player, "backup_restoring", "&7Restoring your plot from the snapshot…");
        plugin.snapshots().selfRestore().run(snapshotId, player.getUniqueId())
                .whenComplete((result, error) -> plugin.runMain(player, () -> {
                    if (error != null || result == null || !result.dataRestored()) {
                        sendKey(player, "backup_restore_failed",
                                "&cThe restore did not complete — staff can check the Audit Ledger.");
                        return;
                    }
                    sendKey(player, "backup_restored",
                            "&aRestore complete — your plot is back to how it was.");
                }));
    }

    private ClaimSnapshot find(List<ClaimSnapshot> snaps, UUID id) {
        for (ClaimSnapshot s : snaps) {
            if (s != null && id.equals(s.getSnapshotId())) return s;
        }
        return null;
    }

    private String tr(Player player, String key, String fallback) {
        return plugin.gui() == null ? fallback : plugin.gui().tr(player, key, fallback);
    }

    private String tr(Player player, String key, String fallback, Map<String, String> placeholders) {
        return plugin.gui() == null ? fallback
                : plugin.gui().tr(player, key, fallback, placeholders);
    }

    private String title(Player player, String key, String fallback, Map<String, String> placeholders) {
        return plugin.gui() == null ? fallback
                : plugin.gui().title(player, key, fallback, placeholders);
    }

    private List<String> trList(Player player, String key, List<String> fallback) {
        return plugin.gui() == null ? fallback : plugin.gui().trList(player, key, fallback);
    }

    private List<String> trList(Player player, String key, List<String> fallback,
                                Map<String, String> placeholders) {
        return plugin.gui() == null ? fallback
                : plugin.gui().trList(player, key, fallback, placeholders);
    }

    private void sendKey(Player player, String key, String fallback) {
        sendKey(player, key, fallback, Map.of());
    }

    private void sendKey(Player player, String key, String fallback, Map<String, String> placeholders) {
        String msg = tr(player, key, fallback, placeholders);
        if (msg != null && !msg.isEmpty()) player.sendMessage(msg);
    }
}
