package com.aegisguard.gui;

import com.aegisguard.util.Vars;
import com.aegisguard.AegisGuard;
import com.aegisguard.admin.AdminDiagnostics;
import com.aegisguard.admin.DoctorRepairService;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public final class DoctorRepairGUI {

    public static final class DoctorHolder implements InventoryHolder {
        private final UUID requestId;
        private final DoctorRepairService.ScanResult result;
        private final boolean repairConfirmation;

        DoctorHolder(UUID requestId, DoctorRepairService.ScanResult result, boolean repairConfirmation) {
            this.requestId = requestId;
            this.result = result;
            this.repairConfirmation = repairConfirmation;
        }

        public UUID getRequestId() { return requestId; }
        public DoctorRepairService.ScanResult getResult() { return result; }
        public boolean isRepairConfirmation() { return repairConfirmation; }
        @Override public Inventory getInventory() { return null; }
    }

    private static final int SLOT_SUMMARY = 13;
    private static final int SLOT_SCAN = 20;
    private static final int SLOT_REPORT = 22;
    private static final int SLOT_REPAIR = 24;
    private static final int SLOT_SETTLEMENTS = 38;
    private static final int SLOT_DELINQUENTS = 40;
    private static final int SLOT_STORAGE = 42;
    private static final int SLOT_BACK = 45;
    private static final int SLOT_EXIT = 53;
    private final AegisGuard plugin;

    public DoctorRepairGUI(AegisGuard plugin) {
        this.plugin = plugin;
    }

    public void open(Player player) {
        if (player == null) return;
        if (!player.hasPermission("aegis.admin")) {
            player.sendMessage(GUIManager.color(plugin.gui().tr(player, "no_permission", "&cYou do not have permission.")));
            return;
        }
        scanAndOpen(player);
    }

    public void handleClick(Player player, InventoryClickEvent event, DoctorHolder holder) {
        if (player == null || holder == null) return;
        ItemStack clicked = event.getCurrentItem();
        String action = plugin.gui().getAction(clicked);
        if (action == null) return;

        switch (action) {
            case "doctor_back" -> plugin.gui().admin().open(player, com.aegisguard.gui.AdminGUI.Category.RECOVERY);
            case "doctor_exit" -> {
                player.closeInventory();
                plugin.effects().playMenuClose(player);
            }
            case "doctor_scan" -> scanAndOpen(player);
            case "doctor_report" -> generateReport(player);
            case "doctor_repair" -> {
                if (!player.hasPermission("aegis.admin.doctor.repair")) {
                    send(player, "doctor_repair_no_permission", "&cYou cannot run automatic Doctor repairs.");
                    plugin.effects().playError(player);
                    return;
                }
                openResult(player, holder.getResult(), true, holder.getRequestId());
            }
            case "doctor_repair_confirm" -> repairAndOpen(player);
            case "doctor_settlements" -> plugin.gui().settlementsInbox().openAdmin(player);
            case "doctor_delinquents" -> openDelinquents(player);
            case "doctor_storage_migrate" -> plugin.gui().storageMigrate().openFromDoctor(player);
            default -> { }
        }
    }

    private void scanAndOpen(Player player) {
        UUID requestId = UUID.randomUUID();
        openLoading(player, requestId, "doctor_scan_running", "&bScanning territory consistency...");
        plugin.runSync(() -> {
            DoctorRepairService.ScanResult result = DoctorRepairService.scan(plugin);
            plugin.runMain(player, () -> {
                if (isCurrentRequest(player, requestId)) openResult(player, result, false, requestId);
            });
        });
    }

    private void repairAndOpen(Player player) {
        if (!player.hasPermission("aegis.admin.doctor.repair")) {
            send(player, "doctor_repair_no_permission", "&cYou cannot run automatic Doctor repairs.");
            return;
        }
        UUID requestId = UUID.randomUUID();
        openLoading(player, requestId, "doctor_repair_running", "&eApplying deterministic Doctor repairs...");
        plugin.runSync(() -> {
            DoctorRepairService.RepairResult result = DoctorRepairService.repair(plugin);
            plugin.runMain(player, () -> {
                send(player, "doctor_repair_complete", "&aDoctor repaired {PLOTS} plot(s); {REMAINING} issue(s) remain.", Vars.of(
                        "PLOTS", Integer.toString(result.repairedPlots()),
                        "REMAINING", Integer.toString(result.after().issues().size())
                ));
                if (isCurrentRequest(player, requestId)) openResult(player, result.after(), false, requestId);
            });
        });
    }

    private void generateReport(Player player) {
        send(player, "doctor_report_running", "&bGenerating Doctor report...");
        plugin.runGlobalAsync(() -> {
            try {
                Path report = AdminDiagnostics.writeReport(plugin);
                plugin.runMain(player, () -> send(player, "doctor_report_saved", "&aDoctor report saved: &f{FILE}",
                        Vars.of("FILE", report.getFileName().toString())));
            } catch (IOException | RuntimeException error) {
                plugin.runMain(player, () -> send(player, "doctor_report_failed", "&cDoctor report failed: {ERROR}",
                        Vars.of("ERROR", safe(error.getMessage()))));
            }
        });
    }

    private void openLoading(Player player, UUID requestId, String messageKey, String fallback) {
        String title = plugin.gui().title(player, "doctor_menu_title", "&4Territory Doctor");
        Inventory inventory = Bukkit.createInventory(new DoctorHolder(requestId, null, false), 27, title);
        fill(inventory);
        inventory.setItem(13, item(player, Material.CLOCK, messageKey, fallback,
                "doctor_loading_lore", List.of("&7Please wait. You may safely use", "&7Back or Exit while this runs."), "doctor_loading"));
        inventory.setItem(18, navigation(player, Material.ARROW, "button_back_admin", "&eBack to Admin",
                "back_admin_lore", List.of("&7Return to the admin tools."), "doctor_back"));
        inventory.setItem(26, navigation(player, Material.BARRIER, "button_exit", "&cClose",
                "exit_lore", List.of("&7Close this menu."), "doctor_exit"));
        player.openInventory(inventory);
    }

    private void openResult(Player player, DoctorRepairService.ScanResult result, boolean confirmation, UUID requestId) {
        if (result == null) {
            scanAndOpen(player);
            return;
        }
        String title = plugin.gui().title(player, confirmation ? "doctor_confirm_title" : "doctor_menu_title",
                confirmation ? "&4Confirm Doctor Repair" : "&4Territory Doctor");
        Inventory inventory = Bukkit.createInventory(new DoctorHolder(requestId, result, confirmation), 54, title);
        fill(inventory);

        Map<String, String> summary = Vars.of(
                "PLOTS", Integer.toString(result.plotsScanned()),
                "ISSUES", Integer.toString(result.issues().size()),
                "CRITICAL", Long.toString(result.criticalCount()),
                "REPAIRABLE", Long.toString(result.repairableCount())
        );
        ItemStack summaryItem = GUIManager.createItem(Material.HEART_OF_THE_SEA,
                plugin.gui().tr(player, "doctor_summary_name", "&bTerritory Health"),
                plugin.gui().trList(player, "doctor_summary_lore", List.of(
                        "&7Plots scanned: &f{PLOTS}",
                        "&7Issues: &e{ISSUES}",
                        "&7Critical: &c{CRITICAL}",
                        "&7Automatically repairable: &a{REPAIRABLE}"
                ), summary));
        inventory.setItem(SLOT_SUMMARY, summaryItem);

        inventory.setItem(SLOT_SCAN, item(player, Material.SPYGLASS, "doctor_scan_name", "&aScan Again",
                "doctor_scan_lore", List.of(
                        "&7What: recheck plots, contracts, market,",
                        "&7world, overlap, and payment consistency.",
                        "&7When: after migrations, crashes, or odd claim state.",
                        " ",
                        "&eClick to scan"), "doctor_scan"));
        inventory.setItem(SLOT_REPORT, item(player, Material.WRITABLE_BOOK, "doctor_report_name", "&eWrite Full Report",
                "doctor_report_lore", List.of(
                        "&7What: write full diagnostics to",
                        "&7plugins/AegisGuard/reports/.",
                        "&7When: sharing a support pack or auditing health.",
                        " ",
                        "&eClick to create report"), "doctor_report"));

        if (confirmation) {
            inventory.setItem(SLOT_REPAIR, item(player, Material.RED_CONCRETE, "doctor_repair_confirm_name", "&cConfirm Safe Repairs",
                    "doctor_repair_confirm_lore", List.of(
                            "&7Snapshots are created before changes.",
                            "&7Only deterministic issues are repaired.",
                            "&7Ambiguous damage is never guessed.",
                            " ",
                            "&cClick to confirm repair"), "doctor_repair_confirm"));
        } else {
            inventory.setItem(SLOT_REPAIR, item(player, Material.ANVIL, "doctor_repair_name", "&cRepair Deterministic Issues",
                    "doctor_repair_lore", List.of(
                            "&7What: fix states with one safe answer.",
                            "&7When: Doctor lists repairable issues above.",
                            " ",
                            "&7Requires a second confirmation.",
                            "&cDoes not invent ownership or clear overlaps.",
                            " ",
                            "&eClick to review repair"), "doctor_repair"));
        }
        inventory.setItem(SLOT_SETTLEMENTS, item(player, Material.GOLD_INGOT, "doctor_settlements_name",
                "&6Pending Settlements", "doctor_settlements_lore",
                List.of(
                        "&7What: queued Vault payouts that failed to deliver.",
                        "&7When: after sales, rents, or refunds look stuck.",
                        " ",
                        "&eClick to review and retry deliveries.",
                        "&8Staff can retry all pending settlements."
                ), "doctor_settlements"));
        inventory.setItem(SLOT_DELINQUENTS, item(player, Material.CLOCK, "doctor_delinquents_name",
                "&eRental Delinquents", "doctor_delinquents_lore",
                List.of(
                        "&7What: rentals expired or due within 24 hours.",
                        "&7When: chasing late tenants or cleanup work.",
                        " ",
                        "&eClick to browse the watch list.",
                        "&8Does not cancel rentals by itself."
                ), "doctor_delinquents"));
        inventory.setItem(SLOT_STORAGE, item(player, Material.CHEST_MINECART, "doctor_storage_migrate_name",
                "&bStorage Migration", "doctor_storage_migrate_lore",
                List.of(
                        "&7What: convert plot data between YML and SQL.",
                        "&7When: changing storage.backend during maintenance.",
                        " ",
                        "&cCreates a backup, then rewrites storage.",
                        "&eClick to open the migration assistant."
                ), "doctor_storage_migrate"));

        int slot = 28;
        for (DoctorRepairService.Issue issue : result.issues().stream().limit(7).toList()) {
            Material material = switch (issue.severity()) {
                case CRITICAL -> Material.REDSTONE_BLOCK;
                case WARNING -> Material.YELLOW_CONCRETE;
                case INFO -> Material.LIGHT_BLUE_STAINED_GLASS;
            };
            String code = issue.code().toLowerCase(Locale.ROOT);
            Map<String, String> values = Vars.of(
                    "CODE", issue.code(),
                    "PLOT", issue.plotId() == null ? "-" : issue.plotId().toString(),
                    "DETAIL", issue.message()
            );
            inventory.setItem(slot++, GUIManager.createItem(material,
                    plugin.gui().tr(player, "doctor_issue_name", "&e{CODE}", values),
                    plugin.gui().trList(player, "doctor_issue_" + code,
                            List.of("&7" + issue.message(), "&8Plot: {PLOT}"), values)));
        }
        if (result.issues().isEmpty()) {
            inventory.setItem(31, GUIManager.createItem(Material.LIME_CONCRETE,
                    plugin.gui().tr(player, "doctor_no_issues", "&aNo Consistency Issues"),
                    plugin.gui().trList(player, "doctor_no_issues_lore", List.of("&7Territory state passed this scan."))));
        }

        inventory.setItem(SLOT_BACK, navigation(player, Material.ARROW, "button_back_admin", "&eBack to Admin",
                "back_admin_lore", List.of("&7Return to the admin tools."), "doctor_back"));
        inventory.setItem(SLOT_EXIT, navigation(player, Material.BARRIER, "button_exit", "&cClose",
                "exit_lore", List.of("&7Close this menu."), "doctor_exit"));
        player.openInventory(inventory);
        plugin.effects().playMenuOpen(player);
    }

    private void openDelinquents(Player player) {
        long now = System.currentTimeMillis();
        long threshold = now + 86_400_000L;
        List<com.aegisguard.territory.TerritoryLifeService.RentalContract> entries = plugin.territoryLife().contracts().stream()
                .filter(contract -> contract.expiresAt() <= threshold).toList();
        Inventory inventory = Bukkit.createInventory(new DoctorHolder(UUID.randomUUID(), null, false), 54,
                plugin.gui().title(player, "doctor_delinquents_title", "&4Rental Delinquents"));
        fill(inventory);
        int slot = 0;
        for (var contract : entries) {
            if (slot >= 45) break;
            long remainingHours = Math.max(0L, (contract.expiresAt() - now) / 3_600_000L);
            boolean expired = contract.expiresAt() <= now;
            Map<String, String> vars = Vars.of(
                    "PLOT", String.valueOf(contract.plotId()),
                    "RENTER", String.valueOf(contract.renterId()),
                    "HOURS", Long.toString(remainingHours)
            );
            inventory.setItem(slot++, GUIManager.createItem(
                    expired ? Material.REDSTONE_BLOCK : Material.YELLOW_CONCRETE,
                    plugin.gui().tr(player, "doctor_delinquent_entry_name", "&e{PLOT}", vars),
                    plugin.gui().trList(player, expired ? "doctor_delinquent_entry_expired_lore" : "doctor_delinquent_entry_due_lore",
                            expired
                                    ? List.of("&7Renter: &f{RENTER}", "&cExpired — follow up or cancel via staff tools.")
                                    : List.of("&7Renter: &f{RENTER}", "&eExpires in &f{HOURS}&eh.", "&7Monitor or prepare a staff cancel if needed."),
                            vars)));
        }
        if (entries.isEmpty()) {
            inventory.setItem(22, GUIManager.createItem(Material.LIME_CONCRETE,
                    plugin.gui().tr(player, "doctor_delinquents_empty_name", "&aNo Delinquent Rentals"),
                    plugin.gui().trList(player, "doctor_delinquents_empty_lore",
                            List.of("&7No rental expires within 24 hours.", "&7Check again later or use /agadmin rentals."))));
        }
        inventory.setItem(SLOT_BACK, navigation(player, Material.ARROW, "button_back_doctor", "&eBack to Doctor",
                "doctor_back_lore", List.of("&7Return to Territory Doctor."), "doctor_scan"));
        inventory.setItem(SLOT_EXIT, navigation(player, Material.BARRIER, "button_exit", "&cClose",
                "exit_lore", List.of("&7Close this menu."), "doctor_exit"));
        player.openInventory(inventory);
    }

    private boolean isCurrentRequest(Player player, UUID requestId) {
        InventoryHolder holder = player.getOpenInventory().getTopInventory().getHolder();
        return holder instanceof DoctorHolder doctorHolder && requestId.equals(doctorHolder.getRequestId());
    }

    private ItemStack item(Player player, Material material, String nameKey, String fallbackName,
                           String loreKey, List<String> fallbackLore, String action) {
        ItemStack item = GUIManager.createItem(material, plugin.gui().tr(player, nameKey, fallbackName),
                plugin.gui().trList(player, loreKey, fallbackLore));
        plugin.gui().tagAction(item, action);
        return item;
    }

    private ItemStack navigation(Player player, Material material, String nameKey, String fallbackName,
                                 String loreKey, List<String> fallbackLore, String action) {
        return item(player, material, nameKey, fallbackName, loreKey, fallbackLore, action);
    }

    private void fill(Inventory inventory) {
        for (int slot = 0; slot < inventory.getSize(); slot++) inventory.setItem(slot, GUIManager.getFiller());
    }

    private void send(Player player, String key, String fallback) {
        send(player, key, fallback, Vars.of());
    }

    private void send(Player player, String key, String fallback, Map<String, String> values) {
        player.sendMessage(GUIManager.color(plugin.gui().tr(player, key, fallback, values)));
    }

    private static String safe(String value) {
        return value == null || value.isBlank() ? "unknown error" : ChatColor.stripColor(value);
    }
}
