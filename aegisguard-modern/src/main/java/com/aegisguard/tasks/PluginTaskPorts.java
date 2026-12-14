package com.aegisguard.tasks;

import com.aegisguard.AegisGuard;
import com.aegisguard.config.Modules;
import com.aegisguard.data.Plot;
import com.aegisguard.territory.PlotDeletionService;
import com.aegisguard.territory.TerritoryLifeService;
import com.aegisguard.util.Vars;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Production wiring between {@code AegisGuard} and the recurring task classes
 * (#128). Keeping the economy and mutation calls here — rather than in lambdas
 * on the plugin class — is what lets {@code ArchitectureRulesTest} forbid
 * {@code VaultHook.charge} / {@code Plot.clearRenter} inside {@code AegisGuard}.
 */
public final class PluginTaskPorts {

    private PluginTaskPorts() { }

    /** Upkeep settings re-read every cycle so a reload applies without restart (#113). */
    public static UpkeepCollector.Settings upkeepSettings(AegisGuard plugin, long intervalMs) {
        return new UpkeepCollector.Settings() {
            @Override public boolean moduleOn() {
                return plugin.modules().on(Modules.Id.UPKEEP);
            }
            @Override public double costPerPlot() {
                return plugin.getConfig().getDouble("upkeep.cost_per_plot",
                        plugin.getConfig().getDouble("economy.upkeep.cost", 0.0));
            }
            @Override public long intervalMs() {
                return intervalMs;
            }
            @Override public long graceMs() {
                return Math.max(0L, plugin.getConfig().getLong("upkeep.grace_period_days", 7L)) * 86400_000L;
            }
            @Override public boolean unclaimOnFail() {
                return plugin.getConfig().getBoolean("upkeep.unclaim_on_fail",
                        plugin.getConfig().getBoolean("economy.upkeep.unclaim_on_fail", false));
            }
            @Override public int maxArrearsPeriods() {
                int configured = plugin.getConfig().getInt("upkeep.max_arrears_periods", -1);
                if (configured >= 0) return configured;
                long interval = intervalMs();
                long grace = graceMs();
                return interval <= 0L ? 1 : (int) Math.min(Integer.MAX_VALUE, (grace / interval) + 1);
            }
            @Override public boolean forgiveArrears() {
                return plugin.getConfig().getBoolean("upkeep.forgive_arrears", false);
            }
        };
    }

    public static UpkeepCollector.Ports upkeepPorts(AegisGuard plugin) {
        return new UpkeepCollector.Ports() {
            @Override public boolean vaultReady() {
                return plugin.eco() != null && plugin.eco().isVaultEnabled();
            }
            @Override public boolean charge(UUID owner, double amount) {
                return plugin.vault() != null
                        && plugin.vault().charge(Bukkit.getOfflinePlayer(owner), amount);
            }
            @Override public void notifyDue(Plot plot, double amount) {
                notifyUpkeepDue(plugin, plot, amount);
            }
            @Override public void notifyArrears(Plot plot, double totalDue, long periods) {
                notifyUpkeepArrears(plugin, plot, totalDue, periods);
            }
            @Override public void unclaim(Plot plot) {
                plugin.plotDeletion().delete(plot, PlotDeletionService.DeletionReason.UPKEEP, null);
            }
            @Override public void warnUnclaim(Plot plot) {
                plugin.console().warning("log_upkeep_unclaim",
                        "Upkeep unpaid past grace — unclaiming plot {PLOT} (owner {OWNER})",
                        "PLOT", plot.getId().toString(),
                        "OWNER", String.valueOf(plot.getOwner()));
            }
            @Override public void warnPlotError(Plot plot, Throwable t) {
                plugin.console().warning("log_upkeep_plot_error",
                        "Upcharge failed for plot {PLOT}: {ERROR}",
                        "PLOT", plot != null && plot.getId() != null ? plot.getId().toString() : "?",
                        "ERROR", t.getMessage() == null ? "" : t.getMessage());
            }
        };
    }

    /** Arrears variant of {@link #notifyUpkeepDue} — names the back-due total and period count (#243). */
    private static void notifyUpkeepArrears(AegisGuard plugin, Plot plot, double totalDue, long periods) {
        if (plot == null || plugin.notifications() == null) return;
        if (!plugin.getConfig().getBoolean("upkeep.notifications.enabled", true)) return;

        String formatted = plugin.eco() != null && plugin.eco().isVaultReady()
                ? plugin.eco().format(totalDue, com.aegisguard.economy.CurrencyType.VAULT)
                : String.format(Locale.US, "%.2f", totalDue);

        plugin.notifications().notifyPlayer(
                plot.getOwner(),
                "notify_upkeep_title",
                "&cUpkeep Due",
                "upkeep_arrears_due",
                "&cThis plot owes &6{AMOUNT}&c in back upkeep ({PERIODS} period(s)).",
                Vars.of("AMOUNT", formatted, "PERIODS", String.valueOf(periods),
                        "CLAIM", resolveNotifyClaimName(plot))
        );
    }

    /** Moved verbatim from {@code AegisGuard.notifyUpkeepDue}. */
    private static void notifyUpkeepDue(AegisGuard plugin, Plot plot, double upkeepAmount) {
        if (plot == null || plugin.notifications() == null) return;
        if (!plugin.getConfig().getBoolean("upkeep.notifications.enabled", true)) return;

        String formatted = plugin.eco() != null && plugin.eco().isVaultReady()
                ? plugin.eco().format(upkeepAmount, com.aegisguard.economy.CurrencyType.VAULT)
                : String.format(Locale.US, "%.2f", upkeepAmount);

        Map<String, String> placeholders = Vars.of(
                "AMOUNT", formatted,
                "CLAIM", resolveNotifyClaimName(plot)
        );

        plugin.notifications().notifyPlayer(
                plot.getOwner(),
                "notify_upkeep_title",
                "&cUpkeep Due",
                "notify_upkeep_due",
                "&cUpkeep is due for {CLAIM}. Required amount: &6{AMOUNT}&c.",
                placeholders
        );

        if (plot.isGroupPlot()) {
            plugin.notifications().notifyPlotMembers(
                    plot,
                    plot.getOwner(),
                    "notify_upkeep_title",
                    "&cUpkeep Due",
                    "notify_group_upkeep_due",
                    "&e{CLAIM} has unpaid upkeep. Required amount: &6{AMOUNT}&e.",
                    placeholders
            );
        }
    }

    /** Moved verbatim from {@code AegisGuard.resolveNotifyClaimName}. */
    private static String resolveNotifyClaimName(Plot plot) {
        if (plot == null) return "your claim";
        if (plot.getEntryTitle() != null && !plot.getEntryTitle().isBlank()) return plot.getEntryTitle();
        if (plot.getPlotName() != null && !plot.getPlotName().isBlank()) return plot.getPlotName();
        if (plot.getGroupName() != null && !plot.getGroupName().isBlank()) return plot.getGroupName();
        if (plot.getOwnerName() != null && !plot.getOwnerName().isBlank()) return plot.getOwnerName() + "'s claim";
        return "your claim";
    }

    public static RentalExpiryTask.Settings rentalSettings(AegisGuard plugin) {
        return () -> Math.max(1L, plugin.getConfig()
                .getLong("full_plot_renting.reminder_hours", 24L)) * 3_600_000L;
    }

    public static RentalExpiryTask.Ports rentalPorts(AegisGuard plugin) {
        return new RentalExpiryTask.Ports() {
            @Override public void retrySettlements() {
                if (plugin.territoryLife() != null) plugin.territoryLife().retrySettlements();
            }
            @Override public int processAutoRenewals(long now) {
                return plugin.territoryLife() == null ? 0 : plugin.territoryLife().processAutoRenewals(now);
            }
            @Override public TerritoryLifeService.RentalContract contract(UUID plotId) {
                return plugin.territoryLife() == null ? null : plugin.territoryLife().contract(plotId);
            }
            @Override public void queueNoticeKey(UUID playerId, String key, String fallback,
                                               Map<String, String> vars) {
                if (plugin.territoryLife() != null) plugin.territoryLife().queueNoticeKey(playerId, key, fallback, vars);
            }
            @Override public void markReminderSent(UUID plotId) {
                if (plugin.territoryLife() != null) plugin.territoryLife().markReminderSent(plotId);
            }
            @Override public TerritoryLifeService.RentalContract removeContract(UUID plotId) {
                return plugin.territoryLife() == null ? null : plugin.territoryLife().removeContract(plotId);
            }
            @Override public void refundDeposit(TerritoryLifeService.RentalContract contract, String reason) {
                if (plugin.territoryLife() != null) plugin.territoryLife().refundDeposit(contract, reason);
            }
            @Override public void logExpired(UUID plotId) {
                if (plugin.territoryLife() != null) {
                    plugin.territoryLife().logKey(plotId, null, "RENTAL_EXPIRED",
                            "activity_detail_rental_expired", "Rental term expired normally.", Vars.of());
                }
            }
            @Override public void messageRenter(UUID renterId) {
                Player renter = Bukkit.getPlayer(renterId);
                if (renter != null) {
                    plugin.scheduler().runEntity(renter,
                            () -> plugin.msg().send(renter, "market-rental-expired"), null);
                }
            }
            @Override public void messageOwner(UUID ownerId) {
                Player owner = Bukkit.getPlayer(ownerId);
                if (owner != null) {
                    plugin.scheduler().runEntity(owner,
                            () -> plugin.msg().send(owner, "market-owner-rental-expired"), null);
                }
            }
        };
    }
}
