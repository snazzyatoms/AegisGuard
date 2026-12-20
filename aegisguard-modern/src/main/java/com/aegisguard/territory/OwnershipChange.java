package com.aegisguard.territory;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.guestpass.GuestPass;
import com.aegisguard.flags.TriState;
import com.aegisguard.market.PlotAuctionService;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The single "change owner safely" path (#240/#242). Every ownership handoff
 * used to re-implement — or forget — the pre-steps: settle escrow/auctions,
 * close listings, clear renters and the standing offer. Succession assume and
 * rollback skipped all of it, leaving live auctions, sale listings and renters
 * on an inherited plot, and wiping the old owner's bans on the way through
 * {@code changePlotOwner}.
 *
 * <p>The handoff holds {@code PlotAuctionService#tryLockPlot} from settlement
 * through {@code savePlot} and releases that one hold in a {@code finally}.
 * Escrow's own lock is re-entrant, so the {@code unlockPlot} inside
 * {@code PlotEscrow} drops only the hold it took.
 *
 * <p>Callers that settle under their own lock (market sale, auction
 * settlement, server-zone conversion) keep their existing sequence; an
 * architecture test pins {@code changePlotOwner(} to an explicit allow-list.
 */
public final class OwnershipChange {

    public enum Reason { GIFT, SUCCESSION, STAFF_REASSIGN, SYSTEM }

    public enum Result { DONE, BUSY }

    /** What {@link Plot#clearPlayerAccess()} should preserve across the handoff. */
    public record Options(boolean keepBans, boolean keepMembers) {
        public static Options none() { return new Options(false, false); }
    }

    private final AegisGuard plugin;

    public OwnershipChange(AegisGuard plugin) {
        this.plugin = plugin;
    }

    /**
     * Holds the per-plot auction lock across the whole handoff: escrow
     * settlement (the lock is re-entrant, so {@code PlotEscrow} and
     * {@code clearAuction} only add and drop their own holds), listing and
     * offer cleanup, the owner swap, access restore, and the save.
     * Returns {@link Result#BUSY} without mutating when that lock is not
     * obtained. One {@code unlockPlot} in {@code finally} matches the single
     * {@code tryLockPlot} taken here.
     */
    public Result change(Plot plot, UUID newOwner, String newOwnerName,
                         UUID actor, Reason reason, Options opts) {
        if (plot == null || newOwner == null) return Result.BUSY;
        Options o = opts == null ? Options.none() : opts;
        Reason r = reason == null ? Reason.SYSTEM : reason;

        PlotAuctionService auctions = plugin.auctions();
        UUID plotId = plot.getPlotId();
        boolean locked = false;
        if (auctions != null) {
            if (!auctions.tryLockPlot(plotId)) return Result.BUSY;
            locked = true;
        }
        try {
            PlotEscrow escrow = plugin.plotEscrow();
            if (escrow != null
                    && escrow.settleBeforeOwnershipChange(plot, actor, settleReason(r))
                            == PlotEscrow.Result.BUSY) {
                return Result.BUSY;
            }
            plot.setForSale(false, 0);
            plot.setForRent(false, 0);
            plot.clearRenter();
            if (plugin.territoryLife() != null) plugin.territoryLife().clearOffer(plotId);

            AccessSnapshot snap = AccessSnapshot.capture(plot, o);
            plugin.store().changePlotOwner(plot, newOwner, newOwnerName);
            snap.restore(plot);
            plugin.store().savePlot(plot);
            return Result.DONE;
        } finally {
            if (locked) auctions.unlockPlot(plotId);
        }
    }

    private static String settleReason(Reason reason) {
        return switch (reason) {
            case GIFT -> "Auction ended by plot transfer";
            case SUCCESSION -> "Auction ended by succession";
            case STAFF_REASSIGN -> "Auction ended by staff reassignment";
            case SYSTEM -> "Auction ended by ownership change";
        };
    }

    /** Access state {@link Plot#clearPlayerAccess()} wipes, captured per {@link Options}. */
    private record AccessSnapshot(List<UUID> bans, Map<UUID, UUID> banIssuers,
                                  Map<UUID, String> roles, Set<UUID> locked,
                                  Map<String, Map<String, TriState>> roleFlags,
                                  Map<UUID, Map<String, TriState>> memberFlags,
                                  Map<UUID, GuestPass> guestPasses) {
        static AccessSnapshot capture(Plot plot, Options opts) {
            if (opts == null) opts = Options.none();
            List<UUID> bans = opts.keepBans() ? new ArrayList<>(plot.getBannedPlayers()) : List.of();
            Map<UUID, UUID> issuers = opts.keepBans() ? new HashMap<>(plot.getBanIssuers()) : Map.of();
            Map<UUID, String> roles = opts.keepMembers() ? new HashMap<>(plot.getPlayerRoles()) : Map.of();
            Set<UUID> locked = opts.keepMembers() ? new HashSet<>(plot.getLockedMembers()) : Set.of();
            Map<String, Map<String, TriState>> roleFlags = opts.keepMembers()
                    ? deepCopyFlags(plot.getRoleFlagStates()) : Map.of();
            Map<UUID, Map<String, TriState>> memberFlags = opts.keepMembers()
                    ? deepCopyMemberFlags(plot.getMemberFlagStates()) : Map.of();
            Map<UUID, GuestPass> passes = opts.keepMembers() ? new HashMap<>(plot.getGuestPasses()) : Map.of();
            return new AccessSnapshot(bans, issuers, roles, locked, roleFlags, memberFlags, passes);
        }

        void restore(Plot plot) {
            // changePlotOwner already swapped the owner and wiped access.
            // The incoming owner may have been banned (heir, or the previous
            // owner on a staff rollback); putting them back would ban the
            // person who now owns the plot.
            bans.forEach(u -> {
                if (plot.isOwner(u) || plot.getBannedPlayers().contains(u)) return;
                plot.getBannedPlayers().add(u);
            });
            banIssuers.forEach((u, issuer) -> {
                if (!plot.isOwner(u)) plot.getBanIssuers().put(u, issuer);
            });
            roles.forEach((u, role) -> plot.setRole(u, role, true));
            locked.forEach(plot::lockMember);
            roleFlags.forEach((role, m) -> m.forEach((f, s) -> plot.setRoleFlagState(role, f, s)));
            memberFlags.forEach((u, m) -> m.forEach((f, s) -> plot.setMemberFlagState(u, f, s)));
            plot.getGuestPasses().putAll(guestPasses);
        }

        private static Map<String, Map<String, TriState>> deepCopyFlags(Map<String, Map<String, TriState>> src) {
            Map<String, Map<String, TriState>> copy = new HashMap<>();
            src.forEach((k, v) -> copy.put(k, new HashMap<>(v)));
            return copy;
        }

        private static Map<UUID, Map<String, TriState>> deepCopyMemberFlags(Map<UUID, Map<String, TriState>> src) {
            Map<UUID, Map<String, TriState>> copy = new HashMap<>();
            src.forEach((k, v) -> copy.put(k, new HashMap<>(v)));
            return copy;
        }
    }
}
