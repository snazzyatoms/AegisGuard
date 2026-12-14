package com.aegisguard.gui;

import com.aegisguard.AegisGuard;

// --- IMPORTS (Holders) ---
import com.aegisguard.audit.AuditAdminGUI.AuditHolder;
import com.aegisguard.expansions.ExpansionInstantApprovalsGUI.InstantApprovalsHolder;
import com.aegisguard.expansions.ExpansionRequestAdminGUI.ExpansionAdminHolder;
import com.aegisguard.expansions.ExpansionRequestGUI.ExpansionHolder;
import com.aegisguard.guestpass.GuestPassGUI.GuestPassMenuHolder;
import com.aegisguard.guestpass.GuestPassGUI.GuestPassAddHolder;
import com.aegisguard.guestpass.GuestPassGUI.GuestPassPresetHolder;
import com.aegisguard.guestpass.GuestPassGUI.GuestPassDurationHolder;
import com.aegisguard.guestpass.GuestPassGUI.GuestPassModeHolder;
import com.aegisguard.guestpass.GuestPassGUI.GuestPassConfirmHolder;
import com.aegisguard.guestpass.GuestPassGUI.GuestPassDetailHolder;
import com.aegisguard.lockdown.LockdownGUI.LockdownMenuHolder;
import com.aegisguard.lockdown.LockdownGUI.LockdownOptionsHolder;
import com.aegisguard.lockdown.LockdownGUI.LockdownConfirmHolder;
import com.aegisguard.profile.RealmProfileGUI.RealmProfileMenuHolder;
import com.aegisguard.profile.RealmProfileGUI.NoticeboardHolder;
import com.aegisguard.guidance.FirstClaimWalkthroughGUI.WalkthroughHolder;
import com.aegisguard.routes.RoutesGUI.RoutesMenuHolder;
import com.aegisguard.routes.RoutesGUI.RouteDetailHolder;
import com.aegisguard.routes.RouteAdminGUI.RouteAdminHolder;
import com.aegisguard.routes.RouteAdminGUI.RouteEditHolder;
import com.aegisguard.gui.TravelHubGUI.TravelHubHolder;
import com.aegisguard.gui.NetworkServersGUI.NetworkServersHolder;
import com.aegisguard.season.SeasonAdminGUI;
import com.aegisguard.alliance.AllianceAccessGUI.AllianceMenuHolder;
import com.aegisguard.alliance.AllianceAccessGUI.AllianceConfirmHolder;
import com.aegisguard.alliance.AllianceAccessGUI.AllianceRosterHolder;
import com.aegisguard.arena.ArenaGUI.ArenaMenuHolder;
import com.aegisguard.arena.ArenaGUI.ArenaDetailHolder;
import com.aegisguard.arena.ArenaAdminGUI.ArenaAdminHolder;
import com.aegisguard.arena.ArenaAdminGUI.ArenaAdminEditHolder;
import com.aegisguard.arena.ArenaAdminGUI.ArenaAdminRunsHolder;
import com.aegisguard.beacon.BeaconGUI.ListHolder;
import com.aegisguard.beacon.BeaconGUI.ArrivalHolder;
import com.aegisguard.beacon.BeaconGUI.UnbindHolder;
import com.aegisguard.beacon.BeaconGUI.SetupHolder;
import com.aegisguard.beacon.BeaconGUI.EditHolder;
import com.aegisguard.beacon.BeaconGUI.LinkHolder;
import com.aegisguard.beacon.BeaconGUI.ConfirmHolder;
import com.aegisguard.succession.StewardshipGUI;
import com.aegisguard.caravans.CaravanGUI;
import com.aegisguard.gatherings.GatheringGUI;
import com.aegisguard.gui.AdminGUI.AdminHolder;
import com.aegisguard.gui.AdminPlotInspectGUI.InspectHolder;
import com.aegisguard.gui.AdminPlotListGUI.PlotListHolder;
import com.aegisguard.gui.ClaimBlockExchangeGUI.ExchangeHolder;
import com.aegisguard.gui.DoctorRepairGUI.DoctorHolder;
import com.aegisguard.gui.InfoGUI.InfoHolder;
import com.aegisguard.gui.LevelingGUI.LevelingHolder;
import com.aegisguard.gui.LocalMarketGUI.LocalMarketHolder;
import com.aegisguard.gui.MigrationAdminGUI.MigrationMainHolder;
import com.aegisguard.gui.MigrationAdminGUI.MigrationPreviewHolder;
import com.aegisguard.gui.PlayerGUI.PlayerMenuHolder;
import com.aegisguard.gui.PlotAuctionGUI.PlotAuctionHolder;
import com.aegisguard.gui.PlotCosmeticsGUI.CosmeticsHolder;
import com.aegisguard.gui.BiomeGUI.BiomeHolder;
import com.aegisguard.gui.PlotFlagsGUI.PlotFlagsHolder;
import com.aegisguard.gui.PlotFlagsGUI.PlotFlagsPresetConfirmHolder;
import com.aegisguard.gui.PlotMarketGUI.PlotMarketHolder;
import com.aegisguard.gui.PlotStatusGUI.PlotStatusHolder;
import com.aegisguard.gui.RolesGUI.PlotSelectorHolder;
import com.aegisguard.gui.RolesGUI.RoleAddHolder;
import com.aegisguard.gui.RolesGUI.RoleManageHolder;
import com.aegisguard.gui.RolesGUI.RoleFlagsHolder;
import com.aegisguard.gui.RolesGUI.MemberFlagsHolder;
import com.aegisguard.gui.RolesGUI.RolesMenuHolder;
import com.aegisguard.gui.SettingsGUI.SettingsGUIHolder;
import com.aegisguard.gui.LanguageSelectGUI.LanguageSelectHolder;
import com.aegisguard.gui.StallBrowseGUI.StallListHolder;
import com.aegisguard.gui.StallBrowseGUI.StallManageHolder;
import com.aegisguard.gui.StallBrowseGUI.StallPreviewHolder;
import com.aegisguard.gui.StallPurchaseConfirmGUI.StallBuyConfirmHolder;
import com.aegisguard.gui.VisitGUI.VisitHolder;
import com.aegisguard.gui.WorldControlsGUI.WorldControlsHolder;
import com.aegisguard.gui.ZoningGUI.ZoningHolder;
import com.aegisguard.gui.ZoneBrowseGUI.ZoneBrowseHolder;
import com.aegisguard.gui.ZoneTenantGUI.ZoneTenantHolder;
import com.aegisguard.gui.RentConfirmGUI.RentConfirmHolder;
import com.aegisguard.gui.SaleConfirmGUI.SaleConfirmHolder;
import com.aegisguard.gui.BidConfirmGUI.BidConfirmHolder;
import com.aegisguard.gui.MyRentalsGUI.MyRentalsHolder;
import com.aegisguard.gui.ModerationGUI.ModerationHolder;
import com.aegisguard.gui.MyTenantsGUI.MyTenantsHolder;
import com.aegisguard.gui.SettlementsInboxGUI.SettlementsHolder;
import com.aegisguard.gui.GroupPlotsGUI.GroupPlotsHolder;
import com.aegisguard.gui.TransferConfirmGUI.TransferConfirmHolder;
import com.aegisguard.gui.ConvertToServerGUI.StaffWandHolder;
import com.aegisguard.gui.ConvertToServerGUI.ConvertSelectHolder;
import com.aegisguard.gui.ConvertToServerGUI.ConvertConfirmHolder;
import com.aegisguard.gui.ClaimMergeGUI.ClaimMergeHolder;
import com.aegisguard.gui.GiftBlocksGUI.GiftBlocksHolder;
import com.aegisguard.gui.StorageMigrateGUI.StorageMigrateHolder;
import com.aegisguard.snapshots.SnapshotAdminGUI.SnapshotHolder;
import com.aegisguard.snapshots.SnapshotAdminGUI.OperationHolder;
import com.aegisguard.snapshots.BackupGUI.BackupHolder;
import com.aegisguard.snapshots.RestoreRequestAdminGUI.QueueHolder;

import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import com.aegisguard.util.Log;
import com.aegisguard.util.Safe;

/**
 * GUIListener (1.2.6 QoL pass)
 * - Central click router for ALL AegisGuard GUIs.
 * - Strictly blocks inventory movement while our menus are open.
 *
 * 1.2.6 improvements:
 * - Folia-safe: only reacts to top-inventory clicks; cancels everything; ignores player-inventory clicks.
 * - Reload interception is now primarily PDC-driven (aegis_action) with a safer legacy fallback.
 * - Supports distinct reload intents:
 *     reload_all / reload_settings / reload  -> full reload pipeline
 *     refresh_lang / refresh                -> language-only refresh (Codex reload)
 * - Heavy work runs async; GUI reopen happens on main thread.
 */
public class GUIListener implements Listener {

    private final AegisGuard plugin;
    private final Log log;
    private final NamespacedKey actionKey;
    private final com.aegisguard.util.CooldownMap<UUID> lastMenuClick =
            new com.aegisguard.util.CooldownMap<>(256, 60_000L, System::nanoTime);
    private static final long CLICK_GUARD_NANOS = 150_000_000L;

    public GUIListener(AegisGuard plugin) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "GUIListener");
        this.actionKey = new NamespacedKey(plugin, "aegis_action");
    }

    private boolean isAegisGuiHolder(InventoryHolder holder) {
        return holder instanceof PlayerMenuHolder
                || holder instanceof VisitHolder
                || holder instanceof InfoHolder
                || holder instanceof SettingsGUIHolder
                || holder instanceof LanguageSelectHolder
                || holder instanceof AdminHolder
                || holder instanceof DoctorHolder
                || holder instanceof WorldControlsHolder
                || holder instanceof PlotListHolder
                || holder instanceof InspectHolder
                || holder instanceof PlotSelectorHolder
                || holder instanceof RolesMenuHolder
                || holder instanceof RoleAddHolder
                || holder instanceof RoleManageHolder
                || holder instanceof RoleFlagsHolder
                || holder instanceof MemberFlagsHolder
                || holder instanceof PlotFlagsHolder
                || holder instanceof PlotFlagsPresetConfirmHolder
                || holder instanceof CosmeticsHolder
                || holder instanceof BiomeHolder
                || holder instanceof LevelingHolder
                || holder instanceof ZoningHolder
                || holder instanceof PlotMarketHolder
                || holder instanceof PlotAuctionHolder
                || holder instanceof ExpansionHolder
                || holder instanceof ExpansionAdminHolder
                || holder instanceof InstantApprovalsHolder
                || holder instanceof PlotStatusHolder
                || holder instanceof ExchangeHolder
                || holder instanceof MigrationMainHolder
                || holder instanceof MigrationPreviewHolder
                || holder instanceof ZoneBrowseHolder
                || holder instanceof ZoneTenantHolder
                || holder instanceof RentConfirmHolder
                || holder instanceof SaleConfirmHolder
                || holder instanceof BidConfirmHolder
                || holder instanceof MyRentalsHolder
                || holder instanceof ModerationHolder
                || holder instanceof MyTenantsHolder
                || holder instanceof SettlementsHolder
                || holder instanceof GroupPlotsHolder
                || holder instanceof TransferConfirmHolder
                || holder instanceof StewardshipGUI.Holder
                || holder instanceof CaravanGUI.Holder
                || holder instanceof GatheringGUI.Holder
                || holder instanceof StaffWandHolder
                || holder instanceof ConvertSelectHolder
                || holder instanceof ConvertConfirmHolder
                || holder instanceof ClaimMergeHolder
                || holder instanceof GiftBlocksHolder
                || holder instanceof StorageMigrateHolder
                || holder instanceof LocalMarketHolder
                || holder instanceof StallListHolder
                || holder instanceof StallManageHolder
                || holder instanceof StallPreviewHolder
                || holder instanceof StallBuyConfirmHolder
                || holder instanceof SnapshotHolder
                || holder instanceof BackupHolder
                || holder instanceof QueueHolder
                || holder instanceof OperationHolder
                || holder instanceof AuditHolder
                || holder instanceof GuestPassMenuHolder
                || holder instanceof GuestPassAddHolder
                || holder instanceof GuestPassPresetHolder
                || holder instanceof GuestPassDurationHolder
                || holder instanceof GuestPassModeHolder
                || holder instanceof GuestPassConfirmHolder
                || holder instanceof GuestPassDetailHolder
                || holder instanceof LockdownMenuHolder
                || holder instanceof LockdownOptionsHolder
                || holder instanceof LockdownConfirmHolder
                || holder instanceof RealmProfileMenuHolder
                || holder instanceof NoticeboardHolder
                || holder instanceof WalkthroughHolder
                || holder instanceof RoutesMenuHolder
                || holder instanceof TravelHubHolder
                || holder instanceof NetworkServersHolder
                || holder instanceof RouteDetailHolder
                || holder instanceof RouteAdminHolder
                || holder instanceof RouteEditHolder
                || holder instanceof SeasonAdminGUI.Holder
                || holder instanceof AllianceMenuHolder
                || holder instanceof AllianceConfirmHolder
                || holder instanceof AllianceRosterHolder
                || holder instanceof ArenaMenuHolder
                || holder instanceof ArenaDetailHolder
                || holder instanceof ArenaAdminHolder
                || holder instanceof ArenaAdminEditHolder
                || holder instanceof ArenaAdminRunsHolder
                || holder instanceof ListHolder
                || holder instanceof ArrivalHolder
                || holder instanceof SetupHolder
                || holder instanceof EditHolder
                || holder instanceof LinkHolder
                || holder instanceof UnbindHolder
                || holder instanceof ConfirmHolder;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onInventoryClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player player)) return;

        Inventory top = player.getOpenInventory().getTopInventory();
        if (top == null) return;

        InventoryHolder holder = top.getHolder();
        if (holder == null || !isAegisGuiHolder(holder)) return;

        // Always cancel while our GUIs are open
        e.setCancelled(true);

        // Ignore clicks in the player's own inventory entirely (prevents weird swaps/moves)
        if (e.getClickedInventory() != null && e.getClickedInventory().equals(player.getInventory())) return;

        Inventory clickedInv = e.getClickedInventory();
        if (clickedInv == null || !clickedInv.equals(top)) return;

        // Outside click / invalid slot
        if (e.getRawSlot() < 0 || e.getRawSlot() >= top.getSize()) return;

        ItemStack clicked = e.getCurrentItem();
        if (clicked == null || clicked.getType().isAir()) return;
        if (GUIManager.isFiller(clicked)) return;

        // 1.2.6: block spammy / inventory-manipulation click types
        ClickType click = e.getClick();
        switch (click) {
            case NUMBER_KEY, DOUBLE_CLICK, MIDDLE -> {
                return;
            }
            default -> { /* continue; DROP / SWAP_OFFHAND are used by Bedrock-friendly menus */ }
        }

        if (lastMenuClick.isCooling(player.getUniqueId(), CLICK_GUARD_NANOS)) return;
        lastMenuClick.mark(player.getUniqueId());

        // 1.2.6: PDC-first reload detection (with legacy fallback)
        ReloadIntent intent = detectReloadIntent(clicked);
        if (intent != null) {
            boolean soft = (click == ClickType.RIGHT || click == ClickType.SHIFT_RIGHT);
            handleGuiReload(player, holder, intent, soft);
            return;
        }

        // Route to specific GUI handler
        if (holder instanceof PlayerMenuHolder) {
            plugin.gui().player().handleClick(player, e);
        }
        else if (holder instanceof VisitHolder castHolder) {
            plugin.gui().visit().handleClick(player, e, castHolder);
        }
        else if (holder instanceof InfoHolder) {
            plugin.gui().info().handleClick(player, e);
        }
        else if (holder instanceof SettingsGUIHolder) {
            plugin.gui().settings().handleClick(player, e);
        }
        else if (holder instanceof LanguageSelectHolder castHolder) {
            plugin.gui().languageSelect().handleClick(player, e, castHolder);
        }
        else if (holder instanceof AdminHolder) {
            plugin.gui().admin().handleClick(player, e);
        }
        else if (holder instanceof DoctorHolder castHolder) {
            plugin.gui().doctor().handleClick(player, e, castHolder);
        }
        else if (holder instanceof WorldControlsHolder castHolder) {
            plugin.gui().worldControls().handleClick(player, e, castHolder);
        }
        else if (holder instanceof PlotListHolder castHolder) {
            plugin.gui().plotList().handleClick(player, e, castHolder);
        }
        else if (holder instanceof InspectHolder castHolder) {
            plugin.gui().adminInspect().handleClick(player, e, castHolder);
        }
        else if (holder instanceof PlotSelectorHolder castHolder) {
            plugin.gui().roles().handlePlotSelectorClick(player, e, castHolder);
        }
        else if (holder instanceof RolesMenuHolder castHolder) {
            plugin.gui().roles().handleRolesMenuClick(player, e, castHolder);
        }
        else if (holder instanceof RoleAddHolder castHolder) {
            plugin.gui().roles().handleAddTrustedClick(player, e, castHolder);
        }
        else if (holder instanceof RoleManageHolder castHolder) {
            plugin.gui().roles().handleManageRoleClick(player, e, castHolder);
        }
        else if (holder instanceof RoleFlagsHolder castHolder) {
            plugin.gui().roles().handleRoleFlagsClick(player, e, castHolder);
        }
        else if (holder instanceof MemberFlagsHolder castHolder) {
            plugin.gui().roles().handleMemberFlagsClick(player, e, castHolder);
        }
        else if (holder instanceof PlotFlagsHolder castHolder) {
            plugin.gui().flags().handleClick(player, e, castHolder);
        }
        else if (holder instanceof PlotFlagsPresetConfirmHolder castHolder) {
            plugin.gui().flags().handlePresetConfirmClick(player, e, castHolder);
        }
        else if (holder instanceof CosmeticsHolder castHolder) {
            plugin.gui().cosmetics().handleClick(player, e, castHolder);
        }
        else if (holder instanceof BiomeHolder castHolder) {
            plugin.gui().biome().handleClick(player, e, castHolder);
        }
        else if (holder instanceof LevelingHolder castHolder) {
            plugin.gui().leveling().handleClick(player, e, castHolder);
        }
        else if (holder instanceof ZoningHolder castHolder) {
            plugin.gui().zoning().handleClick(player, e, castHolder);
        }
        else if (holder instanceof ZoneBrowseHolder castHolder) {
            plugin.gui().zoneBrowse().handleClick(player, e, castHolder);
        }
        else if (holder instanceof ZoneTenantHolder castHolder) {
            plugin.gui().zoneTenant().handleClick(player, e, castHolder);
        }
        else if (holder instanceof RentConfirmHolder castHolder) {
            plugin.gui().rentConfirm().handleClick(player, e, castHolder);
        }
        else if (holder instanceof SaleConfirmHolder castHolder) {
            plugin.gui().saleConfirm().handleClick(player, e, castHolder);
        }
        else if (holder instanceof BidConfirmHolder castHolder) {
            if (plugin.gui().bidConfirm() != null) {
                plugin.gui().bidConfirm().handleClick(player, e, castHolder);
            }
        }
        else if (holder instanceof MyRentalsHolder castHolder) {
            plugin.gui().myRentals().handleClick(player, e, castHolder);
        }
        else if (holder instanceof ModerationHolder castHolder) {
            plugin.gui().moderation().handleClick(player, e, castHolder);
        }
        else if (holder instanceof MyTenantsHolder castHolder) {
            plugin.gui().myTenants().handleClick(player, e, castHolder);
        }
        else if (holder instanceof SettlementsHolder castHolder) {
            plugin.gui().settlementsInbox().handleClick(player, e, castHolder);
        }
        else if (holder instanceof GroupPlotsHolder castHolder) {
            plugin.gui().groupPlots().handleClick(player, e, castHolder);
        }
        else if (holder instanceof TransferConfirmHolder castHolder) {
            plugin.gui().transferConfirm().handleClick(player, e, castHolder);
        }
        else if (holder instanceof StewardshipGUI.Holder castHolder) {
            plugin.gui().stewardship().handleClick(player, e, castHolder);
        }
        else if (holder instanceof CaravanGUI.Holder castHolder) {
            plugin.gui().caravans().handleClick(player, e, castHolder);
        }
        else if (holder instanceof GatheringGUI.Holder castHolder) {
            plugin.gui().gatherings().handleClick(player, e, castHolder);
        }
        else if (holder instanceof StaffWandHolder) {
            plugin.gui().convertToServer().handleStaffWandClick(player, e);
        }
        else if (holder instanceof ConvertSelectHolder castHolder) {
            plugin.gui().convertToServer().handleSelectClick(player, e, castHolder);
        }
        else if (holder instanceof ConvertConfirmHolder castHolder) {
            plugin.gui().convertToServer().handleConfirmClick(player, e, castHolder);
        }
        else if (holder instanceof ClaimMergeHolder castHolder) {
            plugin.gui().claimMerge().handleClick(player, e, castHolder);
        }
        else if (holder instanceof GiftBlocksHolder castHolder) {
            plugin.gui().giftBlocks().handleClick(player, e, castHolder);
        }
        else if (holder instanceof StorageMigrateHolder castHolder) {
            plugin.gui().storageMigrate().handleClick(player, e, castHolder);
        }
        else if (holder instanceof PlotMarketHolder castHolder) {
            plugin.gui().market().handleClick(player, e, castHolder);
        }
        else if (holder instanceof LocalMarketHolder castHolder) {
            plugin.gui().localMarket().handleClick(player, e, castHolder);
        }
        else if (holder instanceof StallListHolder castHolder) {
            plugin.gui().stallBrowse().handleListClick(player, e, castHolder);
        }
        else if (holder instanceof StallManageHolder castHolder) {
            plugin.gui().stallBrowse().handleManageClick(player, e, castHolder);
        }
        else if (holder instanceof StallPreviewHolder castHolder) {
            plugin.gui().stallBrowse().handlePreviewClick(player, e, castHolder);
        }
        else if (holder instanceof StallBuyConfirmHolder castHolder) {
            plugin.gui().stallBuyConfirm().handleClick(player, e, castHolder);
        }
        else if (holder instanceof PlotAuctionHolder castHolder) {
            plugin.gui().auction().handleClick(player, e, castHolder);
        }
        else if (holder instanceof ExpansionHolder) {
            plugin.gui().expansionRequest().handleClick(player, e);
        }
        else if (holder instanceof ExpansionAdminHolder) {
            plugin.gui().expansionAdmin().handleClick(player, e);
        }
        else if (holder instanceof InstantApprovalsHolder) {
            plugin.gui().expansionInstantApprovals().handleClick(player, e);
        }
        else if (holder instanceof PlotStatusHolder castHolder) {
            plugin.gui().plotStatus().handleClick(player, e, castHolder);
        }
        else if (holder instanceof ExchangeHolder castHolder) {
            if (plugin.gui().exchange() != null) {
                plugin.gui().exchange().handleClick(player, e, castHolder);
            }
        }
        else if (holder instanceof MigrationMainHolder castHolder) {
            if (plugin.gui().migration() != null) {
                plugin.gui().migration().handleClick(player, e, castHolder);
            }
        }
        else if (holder instanceof MigrationPreviewHolder castHolder) {
            if (plugin.gui().migration() != null) {
                plugin.gui().migration().handlePreviewClick(player, e, castHolder);
            }
        }
        else if (holder instanceof SnapshotHolder || holder instanceof OperationHolder) {
            if (plugin.gui().snapshotAdmin() != null) {
                plugin.gui().snapshotAdmin().handleClick(player, e);
            }
        }
        else if (holder instanceof BackupHolder) {
            if (plugin.gui().backup() != null) {
                plugin.gui().backup().handleClick(player, e);
            }
        }
        else if (holder instanceof QueueHolder) {
            if (plugin.gui().restoreRequests() != null) {
                plugin.gui().restoreRequests().handleClick(player, e);
            }
        }
        else if (holder instanceof AuditHolder) {
            if (plugin.gui().audit() != null) {
                plugin.gui().audit().handleClick(player, e);
            }
        }
        else if (holder instanceof GuestPassMenuHolder castHolder) {
            plugin.gui().guestPasses().handleMenuClick(player, e, castHolder);
        }
        else if (holder instanceof GuestPassAddHolder castHolder) {
            plugin.gui().guestPasses().handleAddClick(player, e, castHolder);
        }
        else if (holder instanceof GuestPassPresetHolder castHolder) {
            plugin.gui().guestPasses().handlePresetClick(player, e, castHolder);
        }
        else if (holder instanceof GuestPassDurationHolder castHolder) {
            plugin.gui().guestPasses().handleDurationClick(player, e, castHolder);
        }
        else if (holder instanceof GuestPassModeHolder castHolder) {
            plugin.gui().guestPasses().handleModeClick(player, e, castHolder);
        }
        else if (holder instanceof GuestPassConfirmHolder castHolder) {
            plugin.gui().guestPasses().handleConfirmClick(player, e, castHolder);
        }
        else if (holder instanceof GuestPassDetailHolder castHolder) {
            plugin.gui().guestPasses().handleDetailClick(player, e, castHolder);
        }
        else if (holder instanceof LockdownMenuHolder castHolder) {
            plugin.gui().lockdownGui().handleMenuClick(player, e, castHolder);
        }
        else if (holder instanceof LockdownOptionsHolder castHolder) {
            plugin.gui().lockdownGui().handleOptionsClick(player, e, castHolder);
        }
        else if (holder instanceof LockdownConfirmHolder castHolder) {
            plugin.gui().lockdownGui().handleConfirmClick(player, e, castHolder);
        }
        else if (holder instanceof RealmProfileMenuHolder castHolder) {
            plugin.gui().realmProfile().handleMenuClick(player, e, castHolder);
        }
        else if (holder instanceof NoticeboardHolder castHolder) {
            plugin.gui().realmProfile().handleNoticeboardClick(player, e, castHolder);
        }
        else if (holder instanceof WalkthroughHolder castHolder) {
            plugin.gui().walkthrough().handleClick(player, e, castHolder);
        }
        else if (holder instanceof TravelHubHolder castHolder) {
            plugin.gui().travelHub().handleClick(player, e, castHolder);
        }
        else if (holder instanceof NetworkServersHolder castHolder) {
            plugin.gui().networkServers().handleClick(player, e, castHolder);
        }
        else if (holder instanceof RoutesMenuHolder castHolder) {
            plugin.gui().routes().handleMenuClick(player, e, castHolder);
        }
        else if (holder instanceof RouteDetailHolder castHolder) {
            plugin.gui().routes().handleDetailClick(player, e, castHolder);
        }
        else if (holder instanceof RouteAdminHolder castHolder) {
            plugin.gui().routeAdmin().handleListClick(player, e, castHolder);
        }
        else if (holder instanceof SeasonAdminGUI.Holder) {
            plugin.gui().seasons().handleClick(player, e);
        }
        else if (holder instanceof RouteEditHolder castHolder) {
            plugin.gui().routeAdmin().handleEditClick(player, e, castHolder);
        }
        else if (holder instanceof AllianceMenuHolder castHolder) {
            plugin.gui().allianceAccess().handleMenuClick(player, e, castHolder);
        }
        else if (holder instanceof AllianceConfirmHolder castHolder) {
            plugin.gui().allianceAccess().handleConfirmClick(player, e, castHolder);
        }
        else if (holder instanceof AllianceRosterHolder castHolder) {
            plugin.gui().allianceAccess().handleRosterClick(player, e, castHolder);
        }
        else if (holder instanceof ArenaMenuHolder
                || holder instanceof ArenaDetailHolder) {
            if (plugin.gui().arena() != null) plugin.gui().arena().handleClick(e);
        }
        else if (holder instanceof ArenaAdminHolder
                || holder instanceof ArenaAdminEditHolder
                || holder instanceof ArenaAdminRunsHolder) {
            if (plugin.gui().arenaAdmin() != null) plugin.gui().arenaAdmin().handleClick(e);
        }
        else if (holder instanceof ListHolder
                || holder instanceof ArrivalHolder
                || holder instanceof SetupHolder
                || holder instanceof EditHolder
                || holder instanceof LinkHolder
                || holder instanceof UnbindHolder
                || holder instanceof ConfirmHolder) {
            if (plugin.gui().beacons() != null) plugin.gui().beacons().handleClick(player, e);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onInventoryDrag(InventoryDragEvent e) {
        if (!(e.getWhoClicked() instanceof Player player)) return;

        Inventory top = player.getOpenInventory().getTopInventory();
        if (top == null) return;

        InventoryHolder holder = top.getHolder();
        if (holder == null || !isAegisGuiHolder(holder)) return;

        // Strict: block ALL dragging while a menu is open
        e.setCancelled(true);
    }

    @EventHandler
    public void onInventoryClose(InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof ExchangeHolder
                && plugin.gui().exchange() != null) {
            plugin.gui().exchange().closeSession(event.getPlayer().getUniqueId());
        }
        if (event.getPlayer() instanceof Player closing
                && event.getInventory().getHolder() instanceof SaleConfirmHolder saleHolder
                && plugin.gui().saleConfirm() != null) {
            plugin.gui().saleConfirm().onClose(closing, saleHolder);
        }
        if (event.getPlayer() instanceof Player closingBid
                && event.getInventory().getHolder() instanceof BidConfirmHolder bidHolder
                && plugin.gui().bidConfirm() != null) {
            plugin.gui().bidConfirm().onClose(closingBid, bidHolder);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        lastMenuClick.clear(playerId);
        com.aegisguard.hooks.BedrockClients.forget(playerId);
        plugin.clearBypass(playerId);
        if (plugin.gui().exchange() != null) {
            plugin.gui().exchange().closeSession(playerId);
        }
        if (plugin.gui().caravans() != null) {
            plugin.gui().caravans().clearSession(playerId);
        }
        if (plugin.gui().migration() != null) {
            plugin.gui().migration().clearSession(playerId);
        }
        if (plugin.gui().storageMigrate() != null) {
            plugin.gui().storageMigrate().clearSession(playerId);
        }
        if (plugin.gui().saleConfirm() != null) {
            plugin.gui().saleConfirm().onQuit(playerId);
        }
        if (plugin.gui().bidConfirm() != null) {
            plugin.gui().bidConfirm().onQuit(playerId);
        }
        com.aegisguard.guidance.DenialGuidance.evict(playerId);
        if (plugin.codex() != null) {
            plugin.codex().evictPlayerStyle(playerId);
        }
    }

    // --------------------------
    // Reload / Refresh (1.2.6)
    // --------------------------

    private enum ReloadIntent {
        FULL_RELOAD,
        LANG_REFRESH
    }

    private ReloadIntent detectReloadIntent(ItemStack item) {
        if (item == null || item.getType().isAir()) return null;

        // 1) PDC-first detection
        String action = getAction(item);
        if (action != null) {
            switch (action) {
                case "reload", "reload_all", "reload_settings" -> { return ReloadIntent.FULL_RELOAD; }
                case "refresh", "refresh_lang" -> { return ReloadIntent.LANG_REFRESH; }
            }
        }

        // 2) Legacy fallback (material + display name keywords)
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return null;

        Material type = item.getType();
        boolean allowedMat =
                type == Material.REDSTONE ||
                type == Material.RECOVERY_COMPASS ||
                type == Material.COMMAND_BLOCK ||
                type == Material.REPEATING_COMMAND_BLOCK ||
                type == Material.CHAIN_COMMAND_BLOCK;

        if (!allowedMat) return null;

        String name = meta.hasDisplayName() ? meta.getDisplayName() : "";
        name = ChatColor.stripColor(ChatColor.translateAlternateColorCodes('&', name));
        if (name == null) name = "";
        String n = name.toLowerCase(Locale.ROOT);

        // Favor "refresh/lang" if present, otherwise treat as full reload
        if (n.contains("refresh") || n.contains("refrescar") || n.contains("actualizar") || n.contains("language")) {
            return ReloadIntent.LANG_REFRESH;
        }
        if (n.contains("reload") || n.contains("recargar")) {
            return ReloadIntent.FULL_RELOAD;
        }

        return null;
    }

    private void handleGuiReload(Player player, InventoryHolder holder, ReloadIntent intent, boolean soft) {
        // Soft is only meaningful for FULL reload. For language refresh, always reopen (it’s fast and expected).
        if (intent == ReloadIntent.LANG_REFRESH) {
            plugin.effects().playMenuFlip(player);
            sendKey(player, "admin_refreshing_lang", "&aRefreshing language packs...");

            plugin.runGlobalAsync(() -> {
                try {
                    plugin.runMainGlobal(() -> {
                        try {
                            if (plugin.codex() != null) plugin.codex().reload();
                        } catch (RuntimeException t) {
                            log.warn("log_guilistener_codex_refresh_failed", "Codex refresh failed: {ERROR}", t);
                        }
                    });
                } catch (RuntimeException t) {
                    log.warn("log_guilistener_refresh_block_failed", "runMainGlobal refresh block failed: {ERROR}", t);
                }

                plugin.runMain(player, () -> {
                    plugin.effects().playConfirm(player);
                    sendKey(player, "admin_refresh_lang_complete", "&aLanguage packs refreshed.");
                    tryReopenSameGui(player, holder);
                });
            });
            return;
        }

        // FULL reload
        if (soft) {
            plugin.effects().playMenuFlip(player);
            sendKey(player, "admin_reloading_soft", "&eReloading (soft)...");

            plugin.runGlobalAsync(() -> {
                try {
                    plugin.runMainGlobal(() -> tryInvokeReloadAegisGuard(false));
                    plugin.runMain(player, () -> plugin.effects().playConfirm(player));
                } catch (RuntimeException t) {
                    plugin.runMain(player, () -> {
                        plugin.effects().playError(player);
                        player.sendMessage(ChatColor.translateAlternateColorCodes('&',
                                "&cReload failed: &7" + (t.getMessage() == null ? "unknown" : t.getMessage())));
                    });
                }
            });
            return;
        }

        plugin.effects().playMenuFlip(player);
        sendKey(player, "admin_reloading", "&eReloading AegisGuard...");

        plugin.runGlobalAsync(() -> {
            try {
                plugin.runMainGlobal(() -> tryInvokeReloadAegisGuard(true));
            } catch (RuntimeException t) {
                plugin.runMain(player, () -> {
                    plugin.effects().playError(player);
                    player.sendMessage(ChatColor.translateAlternateColorCodes('&',
                            "&cReload failed: &7" + (t.getMessage() == null ? "unknown" : t.getMessage())));
                });
                return;
            }

            plugin.runMain(player, () -> {
                plugin.effects().playConfirm(player);
                sendKey(player, "admin_reload_complete", "&aReload complete.");
                tryReopenSameGui(player, holder);
            });
        });
    }

    private String getAction(ItemStack item) {
        return Safe.get(() -> {
            ItemMeta meta = item.getItemMeta();
            if (meta == null) return null;
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            if (!pdc.has(actionKey, PersistentDataType.STRING)) return null;
            String v = pdc.get(actionKey, PersistentDataType.STRING);
            return v == null ? null : v.trim().toLowerCase(Locale.ROOT);
        }, null, "GUIListener.getAction");
    }

    private void sendKey(Player p, String key, String fallback) {
        String msg = Safe.get(() -> {
            if (plugin.codex() != null) {
                String tr = plugin.codex().tr(p, key);
                if (tr != null && !tr.isBlank() && !tr.equalsIgnoreCase(key)) return tr;
            }
            return fallback;
        }, fallback, "GUIListener.sendKey");

        p.sendMessage(ChatColor.translateAlternateColorCodes('&', msg));
    }

    private void tryInvokeReloadAegisGuard(boolean refreshMenus) {
        try {
            // Prefer reloadAegisGuard(boolean) if present
            Method m = plugin.getClass().getMethod("reloadAegisGuard", boolean.class);
            m.setAccessible(true);
            m.invoke(plugin, refreshMenus);
        } catch (ReflectiveOperationException | RuntimeException t) {
            // If it exists but fails, bubble up
            throw new RuntimeException(t);
        }
    }

    // --------------------------
    // Reopen logic (unchanged core, kept compatible)
    // --------------------------

    private void tryReopenSameGui(Player player, InventoryHolder holder) {
        if (holder instanceof PlayerMenuHolder) {
            plugin.gui().openMain(player);
            return;
        }
        if (holder instanceof InfoHolder) {
            safeInvokeOpen(plugin.gui().info(), player);
            return;
        }
        if (holder instanceof SettingsGUIHolder castHolder) {
            plugin.gui().settings().open(player, castHolder.getPlot(), castHolder.getReturnTo());
            return;
        }
        if (holder instanceof LanguageSelectHolder castHolder) {
            plugin.gui().languageSelect().open(player, castHolder.getPlot(),
                    castHolder.getReturnTo(), castHolder.getSettingsReturn());
            return;
        }
        if (holder instanceof AdminHolder) {
            safeInvokeOpen(plugin.gui().admin(), player);
            return;
        }
        if (holder instanceof DoctorHolder) {
            plugin.gui().doctor().open(player);
            return;
        }
        if (holder instanceof ExchangeHolder) {
            plugin.gui().openClaimBlockExchange(player);
            return;
        }

        if (holder instanceof SnapshotHolder castHolder) {
            if (plugin.gui().snapshotAdmin() != null) {
                int page = castHolder.getPage();
                if (!safeInvokeOpen(plugin.gui().snapshotAdmin(), player, page)) {
                    safeInvokeOpen(plugin.gui().snapshotAdmin(), player);
                }
            }
            return;
        }

        if (holder instanceof AuditHolder castHolder) {
            if (plugin.gui().audit() != null) {
                plugin.gui().audit().open(player, castHolder.getFilter(), castHolder.getPage());
            }
            return;
        }

        if (holder instanceof GuestPassMenuHolder castHolder) {
            plugin.gui().guestPasses().openMenu(player, castHolder.getPlot(), castHolder.getPage());
            return;
        }
        if (holder instanceof GuestPassAddHolder || holder instanceof GuestPassPresetHolder
                || holder instanceof GuestPassDurationHolder || holder instanceof GuestPassModeHolder
                || holder instanceof GuestPassConfirmHolder || holder instanceof GuestPassDetailHolder) {
            Object plot = readHolderValue(holder, "getPlot");
            if (plot instanceof com.aegisguard.data.Plot p) {
                plugin.gui().guestPasses().openMenu(player, p, 0);
            } else {
                plugin.gui().openMain(player);
            }
            return;
        }

        if (holder instanceof LockdownMenuHolder castHolder) {
            plugin.gui().lockdownGui().openMenu(player, castHolder.getPlot());
            return;
        }
        if (holder instanceof LockdownConfirmHolder castHolder) {
            plugin.gui().lockdownGui().openMenu(player, castHolder.getPlot());
            return;
        }

        if (holder instanceof RealmProfileMenuHolder castHolder) {
            plugin.gui().realmProfile().openMenu(player, castHolder.getPlot());
            return;
        }
        if (holder instanceof NoticeboardHolder castHolder) {
            plugin.gui().realmProfile().openNoticeboard(player, castHolder.getPlot());
            return;
        }

        if (holder instanceof WalkthroughHolder castHolder) {
            plugin.gui().walkthrough().open(player, castHolder.getPage());
            return;
        }

        if (holder instanceof TravelHubHolder) {
            plugin.gui().travelHub().open(player);
            return;
        }
        if (holder instanceof NetworkServersHolder castHolder) {
            plugin.gui().networkServers().open(player, castHolder.getPage());
            return;
        }
        if (holder instanceof RoutesMenuHolder castHolder) {
            plugin.gui().routes().open(player, castHolder.getPage());
            return;
        }
        if (holder instanceof RouteDetailHolder castHolder) {
            plugin.gui().routes().openDetail(player, castHolder.getRoute());
            return;
        }
        if (holder instanceof RouteAdminHolder castHolder) {
            plugin.gui().routeAdmin().open(player, castHolder.getPage());
            return;
        }
        if (holder instanceof RouteEditHolder castHolder) {
            plugin.gui().routeAdmin().openEdit(player, castHolder.getRoute());
            return;
        }
        if (holder instanceof SeasonAdminGUI.Holder) {
            plugin.gui().seasons().open(player);
            return;
        }

        if (holder instanceof AllianceMenuHolder castHolder) {
            plugin.gui().allianceAccess().openMenu(player, castHolder.getPlot());
            return;
        }
        if (holder instanceof AllianceConfirmHolder castHolder) {
            plugin.gui().allianceAccess().openMenu(player, castHolder.getPlot());
            return;
        }
        if (holder instanceof AllianceRosterHolder castHolder) {
            plugin.gui().allianceAccess().openRoster(player, castHolder.getPlot(), castHolder.getAllianceId());
            return;
        }

        Object page = readHolderValue(holder, "getPage", "page", "getCurrentPage", "currentPage");
        Object plot = readHolderValue(holder, "getPlot", "plot", "getSelectedPlot", "selectedPlot");
        Object isAdmin = readHolderValue(holder, "isAdmin", "getAdmin", "admin", "isAdminView");
        Object mode = readHolderValue(holder, "getMode", "mode");

        if (holder instanceof VisitHolder) {
            if (!safeInvokeOpen(plugin.gui().visit(), player, page, mode)) {
                if (!safeInvokeOpen(plugin.gui().visit(), player, page, isAdmin)) {
                    if (!safeInvokeOpen(plugin.gui().visit(), player, page, Boolean.FALSE)) {
                        if (!safeInvokeOpen(plugin.gui().visit(), player, page)) {
                            safeInvokeOpen(plugin.gui().visit(), player);
                        }
                    }
                }
            }
            return;
        }

        if (holder instanceof PlotListHolder) {
            if (!safeInvokeOpen(plugin.gui().plotList(), player, page)) {
                safeInvokeOpen(plugin.gui().plotList(), player);
            }
            return;
        }

        if (holder instanceof PlotSelectorHolder || holder instanceof RolesMenuHolder || holder instanceof RoleAddHolder || holder instanceof RoleManageHolder) {
            if (!safeInvokeOpen(plugin.gui().roles(), player, plot)) {
                if (!safeInvokeOpen(plugin.gui().roles(), player)) {
                    plugin.gui().openMain(player);
                }
            }
            return;
        }

        if (holder instanceof PlotFlagsHolder) {
            if (!safeInvokeOpen(plugin.gui().flags(), player, plot)) safeInvokeOpen(plugin.gui().flags(), player);
            return;
        }
        if (holder instanceof CosmeticsHolder) {
            if (!safeInvokeOpen(plugin.gui().cosmetics(), player, plot)) safeInvokeOpen(plugin.gui().cosmetics(), player);
            return;
        }
        if (holder instanceof BiomeHolder) {
            if (!safeInvokeOpen(plugin.gui().biome(), player, plot)) safeInvokeOpen(plugin.gui().biome(), player);
            return;
        }
        if (holder instanceof LevelingHolder) {
            if (!safeInvokeOpen(plugin.gui().leveling(), player, plot)) safeInvokeOpen(plugin.gui().leveling(), player);
            return;
        }
        if (holder instanceof ZoningHolder) {
            if (!safeInvokeOpen(plugin.gui().zoning(), player, plot)) safeInvokeOpen(plugin.gui().zoning(), player);
            return;
        }
        if (holder instanceof ZoneBrowseHolder) {
            if (!safeInvokeOpen(plugin.gui().zoneBrowse(), player, plot)) safeInvokeOpen(plugin.gui().zoneBrowse(), player);
            return;
        }
        if (holder instanceof ZoneTenantHolder castHolder) {
            Object zoneName = readHolderValue(castHolder, "getZoneName", "zoneName");
            Object zone = null;
            if (plot instanceof com.aegisguard.data.Plot p && zoneName instanceof String zn) {
                zone = p.getZone(zn);
            }
            if (zone != null && safeInvokeOpen(plugin.gui().zoneTenant(), player, plot, zone)) {
                return;
            }
            if (!safeInvokeOpen(plugin.gui().zoneBrowse(), player, plot)) {
                plugin.gui().openMain(player);
            }
            return;
        }
        if (holder instanceof PlotMarketHolder) {
            if (!safeInvokeOpen(plugin.gui().market(), player, page)) safeInvokeOpen(plugin.gui().market(), player);
            return;
        }
        if (holder instanceof BidConfirmHolder castHolder) {
            // Refresh must not pin a new bid. Return to the auction page.
            if (!safeInvokeOpen(plugin.gui().auction(), player, castHolder.getReturnPage())) {
                plugin.gui().openMain(player);
            }
            return;
        }
        if (holder instanceof SaleConfirmHolder castHolder) {
            // The confirm screen has no reload control. If a refresh still lands
            // here, return to the market page instead of pinning a new price.
            UUID origin = castHolder.getReturnPlotId();
            if (origin != null && safeInvokeOpen(plugin.gui().market(), player,
                    castHolder.getReturnPage(), origin)) {
                return;
            }
            if (!safeInvokeOpen(plugin.gui().market(), player, castHolder.getReturnPage())) {
                plugin.gui().openMain(player);
            }
            return;
        }
        if (holder instanceof LocalMarketHolder) {
            if (!safeInvokeOpen(plugin.gui().localMarket(), player, plot)) safeInvokeOpen(plugin.gui().localMarket(), player);
            return;
        }
        if (holder instanceof StallListHolder) {
            if (!safeInvokeOpen(plugin.gui().stallBrowse(), player, plot)) safeInvokeOpen(plugin.gui().localMarket(), player, plot);
            return;
        }
        if (holder instanceof StallManageHolder castHolder) {
            Object stallKey = readHolderValue(castHolder, "getStallKey", "stallKey");
            if (!safeInvokeOpen(plugin.gui().stallBrowse(), player, plot, stallKey)) {
                if (!safeInvokeOpen(plugin.gui().stallBrowse(), player, plot)) {
                    safeInvokeOpen(plugin.gui().localMarket(), player, plot);
                }
            }
            return;
        }
        if (holder instanceof StallPreviewHolder castHolder) {
            Object stallKey = readHolderValue(castHolder, "getStallKey", "stallKey");
            if (!safeInvokeOpen(plugin.gui().stallBrowse(), player, plot, stallKey)) {
                if (!safeInvokeOpen(plugin.gui().stallBrowse(), player, plot)) {
                    safeInvokeOpen(plugin.gui().localMarket(), player, plot);
                }
            }
            return;
        }
        if (holder instanceof StallBuyConfirmHolder castHolder) {
            Object stallKey = readHolderValue(castHolder, "getStallKey", "stallKey");
            if (!safeInvokeOpen(plugin.gui().stallBrowse(), player, plot, stallKey)) {
                if (!safeInvokeOpen(plugin.gui().stallBrowse(), player, plot)) {
                    safeInvokeOpen(plugin.gui().localMarket(), player, plot);
                }
            }
            return;
        }
        if (holder instanceof PlotAuctionHolder) {
            if (!safeInvokeOpen(plugin.gui().auction(), player, page)) safeInvokeOpen(plugin.gui().auction(), player);
            return;
        }

        if (holder instanceof ExpansionHolder) {
            safeInvokeOpen(plugin.gui().expansionRequest(), player);
            return;
        }
        if (holder instanceof ExpansionAdminHolder) {
            safeInvokeOpen(plugin.gui().expansionAdmin(), player);
            return;
        }
        if (holder instanceof InstantApprovalsHolder) {
            safeInvokeOpen(plugin.gui().expansionInstantApprovals(), player);
            return;
        }

        if (holder instanceof PlotStatusHolder) {
            if (!safeInvokeOpen(plugin.gui().plotStatus(), player, plot)) safeInvokeOpen(plugin.gui().plotStatus(), player);
            return;
        }

        plugin.gui().openMain(player);
    }

    private Object readHolderValue(Object holder, String... methodCandidates) {
        if (holder == null || methodCandidates == null) return null;
        for (String name : methodCandidates) {
            if (name == null || name.isBlank()) continue;
            try {
                Method m = holder.getClass().getMethod(name);
                return m.invoke(holder);
            } catch (ReflectiveOperationException | RuntimeException e) {
                Safe.note("GUIListener.readHolderValue", e);
            }
        }
        return null;
    }

    private boolean safeInvokeOpen(Object gui, Object... args) {
        if (gui == null) return false;
        if (args == null) args = new Object[0];

        List<Object[]> attempts = new ArrayList<>();

        if (args.length >= 1 && args[0] instanceof Player p) {
            Object page = (args.length >= 2) ? args[1] : null;
            Object third = (args.length >= 3) ? args[2] : null;

            if (page instanceof Number && third instanceof Boolean) {
                attempts.add(new Object[]{p, ((Number) page).intValue(), (Boolean) third});
            }
            if (page instanceof Number && third != null && !(third instanceof Boolean)) {
                attempts.add(new Object[]{p, ((Number) page).intValue(), third});
            }
            if (page instanceof Number) {
                attempts.add(new Object[]{p, ((Number) page).intValue()});
            }

            Object plot = (args.length >= 2) ? args[1] : null;
            if (plot != null && !(plot instanceof Number) && !(plot instanceof Boolean)) {
                attempts.add(new Object[]{p, plot});
            }

            attempts.add(new Object[]{p});
        } else {
            attempts.add(args);
        }

        for (Object[] attempt : attempts) {
            if (attempt == null) continue;
            if (tryInvoke(gui, "open", attempt)) return true;
        }

        return false;
    }

    private boolean tryInvoke(Object target, String methodName, Object[] args) {
        try {
            Method[] methods = target.getClass().getMethods();
            for (Method m : methods) {
                if (!m.getName().equals(methodName)) continue;

                Class<?>[] ptypes = m.getParameterTypes();
                if (ptypes.length != args.length) continue;

                boolean ok = true;
                for (int i = 0; i < ptypes.length; i++) {
                    Object a = args[i];
                    Class<?> pt = ptypes[i];

                    if (a == null) { ok = false; break; }

                    if (pt.isPrimitive()) {
                        if (pt == int.class && a instanceof Integer) continue;
                        if (pt == int.class && a instanceof Number) { args[i] = ((Number) a).intValue(); continue; }
                        if (pt == boolean.class && a instanceof Boolean) continue;
                        ok = false; break;
                    }

                    if (!pt.isAssignableFrom(a.getClass())) {
                        if (Number.class.isAssignableFrom(pt) && a instanceof Number) continue;
                        ok = false;
                        break;
                    }
                }

                if (!ok) continue;

                m.invoke(target, args);
                return true;
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            Safe.note("GUIListener.invokeBool", e);
        }
        return false;
    }
}
