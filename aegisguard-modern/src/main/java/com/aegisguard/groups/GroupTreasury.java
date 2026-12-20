package com.aegisguard.groups;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.economy.CurrencyType;
import com.aegisguard.economy.Payouts;
import com.aegisguard.territory.PlotDeletionService;
import com.aegisguard.util.Log;
import com.aegisguard.util.Safe;
import com.aegisguard.util.Vars;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Owns the lifecycle of pooled group-treasury money. Members fund it with real
 * Vault money, so no path may remove it without paying it to a person or
 * moving it to the group: disbands, group-plot deletions, and merge
 * absorptions all settle through here.
 *
 * Policy lives at {@code group_plots.treasury.on_dissolve}
 * ({@code REFUND_LEADER} default, {@code REFUND_CONTRIBUTORS},
 * {@code RETURN_TO_GROUP}, {@code DESTROY} for the legacy drop).
 */
public final class GroupTreasury {

    public enum DissolvePolicy {
        REFUND_LEADER,
        REFUND_CONTRIBUTORS,
        RETURN_TO_GROUP,
        DESTROY;

        static DissolvePolicy parse(String raw) {
            if (raw == null) return REFUND_LEADER;
            try {
                return valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                return REFUND_LEADER;
            }
        }
    }

    private final AegisGuard plugin;
    private final Log log;

    public GroupTreasury(AegisGuard plugin) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "Groups");
    }

    public DissolvePolicy dissolvePolicy() {
        String raw = plugin.getConfig() == null ? null
                : plugin.getConfig().getString("group_plots.treasury.on_dissolve", "REFUND_LEADER");
        return DissolvePolicy.parse(raw);
    }

    /**
     * Settles the balance of a group that is being disbanded. Zeroes the
     * balance before paying so a retry can never pay twice. The disband path
     * already refuses when the group owns a plot, so only pooled group money
     * reaches here. Returns the amount that was settled.
     */
    public double settleOnDisband(PlotGroup group) {
        if (group == null) return 0.0D;
        double balance = group.getTreasuryBalance();
        if (balance <= 0.0D) {
            if (!group.hasLinkedPlot()) group.clearContributions();
            return 0.0D;
        }

        DissolvePolicy policy = dissolvePolicy();
        Map<UUID, Double> shares = policy == DissolvePolicy.REFUND_CONTRIBUTORS
                ? group.payoutShares(balance) : Map.of();
        group.clearTreasuryLedger();
        if (plugin.groups() != null) plugin.groups().saveAsync();

        switch (policy) {
            case DESTROY -> log.warn("log_groups_treasury_destroyed_disband",
                    "Destroyed group treasury of {AMOUNT} for {GROUP} on disband (group_plots.treasury.on_dissolve=DESTROY).",
                    "AMOUNT", format(balance), "GROUP", group.getName());
            case REFUND_CONTRIBUTORS -> refundShares(group, shares, balance,
                    "Group treasury refund on disband");
            case REFUND_LEADER, RETURN_TO_GROUP -> {
                // RETURN_TO_GROUP has nowhere to return to once the group is
                // gone — the leader receives it, same as REFUND_LEADER.
                Payouts.payOrQueue(plugin, group.getLeader(), balance, "Group treasury refund on disband");
                notifyOnline(group.getLeader(), "group_treasury_refunded",
                        Vars.of("AMOUNT", format(balance), "GROUP", group.getName()));
            }
        }
        return balance;
    }

    /**
     * Settles the balance carried on a group plot that is being deleted, for
     * every {@link PlotDeletionService.DeletionReason}. A merge moves the money
     * onto the group's surviving linked plot when there is one; otherwise the
     * configured policy decides. Returns the amount that was settled.
     */
    public double settleOnPlotDeletion(Plot plot, PlotDeletionService.DeletionReason reason) {
        if (plot == null || !plot.isGroupPlot()) return 0.0D;
        double balance = plot.getTreasuryBalance();
        if (balance <= 0.0D) return 0.0D;

        plot.setTreasuryBalance(0.0D);
        PlotGroup group = plugin.groups() == null ? null : plugin.groups().getGroup(plot.getGroupId());
        boolean mirrorCleared = clearMirroredBalance(group);

        if (reason == PlotDeletionService.DeletionReason.MERGE && group != null) {
            Plot survivor = survivorPlot(group, plot);
            if (survivor != null) {
                survivor.addTreasuryFunds(balance);
                group.recordPoolCredit(survivor.getTreasuryBalance());
                if (plugin.store() != null) plugin.store().savePlot(survivor);
                if (mirrorCleared) plugin.groups().saveAsync();
                notifyOnline(group.getLeader(), "group_treasury_moved",
                        Vars.of("AMOUNT", format(balance)));
                return balance;
            }
        }

        switch (dissolvePolicy()) {
            case RETURN_TO_GROUP -> {
                if (group != null) {
                    group.addTreasuryFunds(balance);
                    group.reconcileTo(group.getTreasuryBalance());
                    mirrorCleared = false;
                    plugin.groups().saveAsync();
                    notifyOnline(group.getLeader(), "group_treasury_moved",
                            Vars.of("AMOUNT", format(balance)));
                } else {
                    refund(plot.getOwner(), balance, "Group treasury refund (plot removed)", null);
                }
            }
            case DESTROY -> {
                if (group != null) group.clearContributions();
                log.warn("log_groups_treasury_destroyed_plot",
                        "Destroyed group treasury of {AMOUNT} on group plot {PLOT} ({REASON}) per group_plots.treasury.on_dissolve=DESTROY.",
                        "AMOUNT", format(balance), "PLOT", String.valueOf(plot.getPlotId()),
                        "REASON", String.valueOf(reason));
            }
            case REFUND_CONTRIBUTORS -> {
                if (group == null) {
                    refund(plot.getOwner(), balance, "Group treasury refund (plot removed)", null);
                } else {
                    refundShares(group, group.payoutShares(balance), balance,
                            "Group treasury refund (plot removed)");
                    group.clearContributions();
                }
            }
            case REFUND_LEADER -> {
                UUID payee = group != null && group.getLeader() != null ? group.getLeader() : plot.getOwner();
                refund(payee, balance, "Group treasury refund (plot removed)",
                        group == null ? null : group.getName());
                if (group != null) group.clearContributions();
            }
        }
        if (mirrorCleared && plugin.groups() != null) plugin.groups().saveAsync();
        return balance;
    }

    /**
     * While a plot is linked, the group's treasury pool lives on the plot —
     * the balance still sitting on the group is a mirrored copy of money the
     * pool already holds (zone rent was credited to both). Paying it out here
     * AND letting it ride on the group would monetize one payment twice, so
     * the mirror is cleared whenever a group plot settles.
     */
    private boolean clearMirroredBalance(PlotGroup group) {
        if (group == null || group.getTreasuryBalance() <= 0.0D) return false;
        double mirrored = group.getTreasuryBalance();
        group.setTreasuryBalance(0.0D);
        log.warn("log_groups_treasury_mirror_cleared",
                "Cleared mirrored group treasury of {AMOUNT} on {GROUP} — the linked plot already held that money.",
                "AMOUNT", format(mirrored), "GROUP", group.getName());
        return true;
    }

    private Plot survivorPlot(PlotGroup group, Plot deleted) {
        UUID linkedId = group.getLinkedPlotId();
        if (linkedId == null || linkedId.equals(deleted.getPlotId()) || plugin.store() == null) return null;
        Plot survivor = plugin.store().getPlotById(linkedId);
        if (survivor == null || !survivor.isGroupPlot() || !group.getId().equals(survivor.getGroupId())) {
            return null;
        }
        return survivor;
    }

    /**
     * Pays each contributor their share. A shortfall (rounding dust the map
     * did not absorb, or a balance with no named contributors) is added to
     * the leader's payment so the total leaving the treasury equals
     * {@code balance}.
     */
    private void refundShares(PlotGroup group, Map<UUID, Double> shares, double balance, String reason) {
        Map<UUID, Double> paying = new LinkedHashMap<>();
        if (shares != null) {
            for (Map.Entry<UUID, Double> entry : shares.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0.0D) {
                    paying.put(entry.getKey(), entry.getValue());
                }
            }
        }
        double paid = 0.0D;
        for (double value : paying.values()) paid += value;
        double shortfall = balance - paid;
        if (shortfall > 0.0001D && group != null && group.getLeader() != null) {
            paying.merge(group.getLeader(), shortfall, Double::sum);
        }
        String groupName = group == null ? null : group.getName();
        for (Map.Entry<UUID, Double> entry : paying.entrySet()) {
            double amount = entry.getValue();
            if (!(amount > 0.0D) || !Double.isFinite(amount)) continue;
            Payouts.payOrQueue(plugin, entry.getKey(), amount, reason);
            notifyOnline(entry.getKey(), "group_treasury_refunded_share",
                    Vars.of("AMOUNT", format(amount),
                            "GROUP", groupName == null || groupName.isBlank()
                                    ? groupNameUnknown(entry.getKey()) : groupName));
        }
    }

    private void refund(UUID payee, double amount, String reason, String groupName) {
        if (payee == null || amount <= 0.0D) return;
        Payouts.payOrQueue(plugin, payee, amount, reason);
        notifyOnline(payee, "group_treasury_refunded",
                Vars.of("AMOUNT", format(amount),
                        "GROUP", groupName == null ? groupNameUnknown(payee) : groupName));
    }

    /**
     * Viewer-language name for a dissolved group — the disbanded group has no
     * name to reuse, so the pack supplies "the group" (#201).
     */
    private String groupNameUnknown(UUID playerId) {
        Player online = Safe.get(() -> playerId == null ? null : Bukkit.getPlayer(playerId),
                null, "GroupTreasury.groupName.player");
        String resolved = Safe.get(() -> plugin.codex() == null ? null
                : (online != null ? plugin.codex().tr(online, "group_name_unknown")
                        : plugin.codex().tr("group_name_unknown")),
                null, "GroupTreasury.groupName");
        return resolved == null || resolved.isBlank() ? "the group" : resolved;
    }

    private void notifyOnline(UUID playerId, String key, java.util.Map<String, String> vars) {
        if (playerId == null || plugin.msg() == null) return;
        Player online = Safe.get(() -> Bukkit.getPlayer(playerId), null, "GroupTreasury.notify");
        if (online == null) return;
        plugin.msg().send(online, key, vars);
    }

    private String format(double amount) {
        return plugin.eco() == null ? com.aegisguard.economy.EconomyManager.formatPlain(amount)
                : plugin.eco().formatMoney(amount);
    }
}
