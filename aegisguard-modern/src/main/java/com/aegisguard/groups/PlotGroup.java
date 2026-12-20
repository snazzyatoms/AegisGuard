package com.aegisguard.groups;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class PlotGroup {

    private final UUID id;
    private String name;
    private String chatTitle;
    private UUID leader;
    private final Map<UUID, Long> members = new ConcurrentHashMap<>();
    private final Map<UUID, Long> pendingInvites = new ConcurrentHashMap<>();
    private final long createdAt;
    private double treasuryBalance;
    /**
     * Who funded the active treasury pool. The sum matches the pool the money
     * actually sits in (this group's balance, or the linked plot's balance
     * after {@link #releaseBalanceToLinkedPlot()}) within a cent.
     */
    private final Map<UUID, Double> contributions = new ConcurrentHashMap<>();
    private UUID linkedPlotId;
    private boolean starterClaimUsed;
    private long starterClaimedAt;
    private long starterRemovalLockUntil;

    public PlotGroup(UUID id, String name, UUID leader, long createdAt) {
        this(id, name, leader, createdAt, 0.0D, null, false, 0L, 0L);
    }

    public PlotGroup(UUID id, String name, UUID leader, long createdAt,
                     double treasuryBalance, UUID linkedPlotId,
                     boolean starterClaimUsed, long starterClaimedAt, long starterRemovalLockUntil) {
        this.id = id;
        this.name = name;
        this.leader = leader;
        this.createdAt = createdAt;
        this.treasuryBalance = Math.max(0.0D, treasuryBalance);
        this.linkedPlotId = linkedPlotId;
        this.starterClaimUsed = starterClaimUsed;
        this.starterClaimedAt = starterClaimedAt;
        this.starterRemovalLockUntil = starterRemovalLockUntil;
    }

    public UUID getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getChatTitle() {
        return chatTitle;
    }

    public void setChatTitle(String chatTitle) {
        this.chatTitle = (chatTitle == null || chatTitle.isBlank()) ? null : chatTitle.trim();
    }

    public UUID getLeader() {
        return leader;
    }

    public void setLeader(UUID leader) {
        this.leader = leader;
    }

    public Map<UUID, Long> getMembers() {
        return Collections.unmodifiableMap(members);
    }

    public Set<UUID> getMemberIds() {
        return Collections.unmodifiableSet(members.keySet());
    }

    public boolean isMember(UUID uuid) {
        return uuid != null && members.containsKey(uuid);
    }

    public long getJoinedAt(UUID uuid) {
        if (uuid == null) return 0L;
        return members.getOrDefault(uuid, 0L);
    }

    public void addMember(UUID uuid, long joinedAt) {
        if (uuid == null) return;
        members.put(uuid, joinedAt);
    }

    public void removeMember(UUID uuid) {
        if (uuid == null) return;
        members.remove(uuid);
        pendingInvites.remove(uuid);
    }

    public int size() {
        return members.size();
    }

    public Map<UUID, Long> getPendingInvites() {
        return Collections.unmodifiableMap(pendingInvites);
    }

    public boolean hasInvite(UUID uuid) {
        return uuid != null && pendingInvites.containsKey(uuid);
    }

    public void addInvite(UUID uuid, long invitedAt) {
        if (uuid == null) return;
        pendingInvites.put(uuid, invitedAt);
    }

    public void removeInvite(UUID uuid) {
        if (uuid == null) return;
        pendingInvites.remove(uuid);
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public double getTreasuryBalance() {
        return Math.max(0.0D, treasuryBalance);
    }

    public void setTreasuryBalance(double treasuryBalance) {
        this.treasuryBalance = Math.max(0.0D, treasuryBalance);
    }

    public void addTreasuryFunds(double amount) {
        if (amount <= 0.0D || !Double.isFinite(amount)) return;
        this.treasuryBalance = Math.max(0.0D, this.treasuryBalance + amount);
    }

    public boolean withdrawTreasuryFunds(double amount) {
        if (amount <= 0.0D) return true;
        if (!Double.isFinite(amount)) return false;
        if (this.treasuryBalance + 0.000001D < amount) return false;
        this.treasuryBalance = Math.max(0.0D, this.treasuryBalance - amount);
        return true;
    }

    public Map<UUID, Double> getContributions() {
        return Collections.unmodifiableMap(contributions);
    }

    public Map<UUID, Double> copyContributions() {
        Map<UUID, Double> copy = new LinkedHashMap<>();
        for (Map.Entry<UUID, Double> entry : contributions.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0.0D
                    && Double.isFinite(entry.getValue())) {
                copy.put(entry.getKey(), entry.getValue());
            }
        }
        return copy;
    }

    public double getContribution(UUID playerId) {
        if (playerId == null) return 0.0D;
        Double share = contributions.get(playerId);
        if (share == null || !Double.isFinite(share) || share <= 0.0D) return 0.0D;
        return share;
    }

    public double contributionTotal() {
        double sum = 0.0D;
        for (Double share : contributions.values()) {
            if (share != null && share > 0.0D && Double.isFinite(share)) sum += share;
        }
        return sum;
    }

    /** True when the ledger sums to {@code pool} within a tenth of a cent. */
    public boolean contributionsMatch(double pool) {
        if (!Double.isFinite(pool)) return false;
        return Math.abs(contributionTotal() - Math.max(0.0D, pool)) <= 0.001D;
    }

    public void addContribution(UUID playerId, double amount) {
        if (playerId == null || !(amount > 0.0D) || !Double.isFinite(amount)) return;
        contributions.merge(playerId, amount, Double::sum);
    }

    public void replaceContributions(Map<UUID, Double> snapshot) {
        contributions.clear();
        if (snapshot == null) return;
        for (Map.Entry<UUID, Double> entry : snapshot.entrySet()) {
            addContribution(entry.getKey(), entry.getValue() == null ? 0.0D : entry.getValue());
        }
    }

    public void clearContributions() {
        contributions.clear();
    }

    /** Zero the group balance and the ledger together. The money has left. */
    public void clearTreasuryLedger() {
        treasuryBalance = 0.0D;
        contributions.clear();
    }

    /**
     * Member deposit into the balance this group holds directly. The depositor's
     * share grows by the same amount, and any pre-existing unattributed gap
     * stays with the leader so the ledger still sums to the balance.
     */
    public void deposit(UUID playerId, double amount) {
        if (!(amount > 0.0D) || !Double.isFinite(amount)) return;
        addContribution(playerId, amount);
        addTreasuryFunds(amount);
        reconcileTo(getTreasuryBalance());
    }

    /**
     * Spend {@code amount} from this group's own balance and shrink every
     * share pro-rata. Returns false when the balance cannot cover it.
     */
    public boolean spendTreasury(double amount) {
        if (!(amount > 0.0D) || !Double.isFinite(amount)) return true;
        double before = getTreasuryBalance();
        if (!withdrawTreasuryFunds(amount)) return false;
        reconcileTo(before);
        scaleContributionsTo(getTreasuryBalance());
        return true;
    }

    /**
     * Move this group's balance onto a linked plot. The ledger stays — it now
     * describes the plot pool, which holds the same money.
     */
    public double releaseBalanceToLinkedPlot() {
        double balance = getTreasuryBalance();
        treasuryBalance = 0.0D;
        return balance;
    }

    /** Deposit into the plot pool (the group balance itself does not move). */
    public void recordPoolDeposit(UUID playerId, double amount, double poolAfter) {
        addContribution(playerId, amount);
        reconcileTo(poolAfter);
    }

    /** Pro-rata shrink after the plot pool paid an expense. */
    public void recordPoolSpend(double spent, double poolAfter) {
        if (!(spent > 0.0D) || !Double.isFinite(spent)) {
            reconcileTo(poolAfter);
            return;
        }
        double before = Math.max(0.0D, poolAfter) + spent;
        reconcileTo(before);
        scaleContributionsTo(Math.max(0.0D, poolAfter));
    }

    /**
     * Inverse of {@link #recordPoolSpend(double, double)}: a refunded expense
     * restores each share in the same proportion.
     */
    public void recordPoolRefund(double poolAfter) {
        scaleContributionsTo(poolAfter);
    }

    /** Rent and other credits nobody deposited. The gap is the leader's share. */
    public void recordPoolCredit(double poolAfter) {
        reconcileTo(poolAfter);
    }

    /**
     * Legacy groups stored a balance and no ledger. Attribute the missing
     * amount to the leader when this group itself holds the money. A linked
     * plot keeps a ledger that already describes the plot pool.
     */
    public void attributeLegacyTreasuryGap() {
        double balance = getTreasuryBalance();
        if (balance <= 0.0D) return;
        double total = contributionTotal();
        if (total + 0.0001D < balance) {
            reconcileTo(balance);
        } else if (linkedPlotId == null && total > balance + 0.0001D) {
            scaleContributionsTo(balance);
        }
    }

    /**
     * Make the ledger sum to {@code pool}. A shortfall is unattributed money
     * (legacy balance, rent) and lands on the leader. A surplus is scaled
     * down pro-rata.
     */
    public void reconcileTo(double pool) {
        if (!Double.isFinite(pool) || pool <= 0.0D) {
            contributions.clear();
            return;
        }
        double gap = pool - contributionTotal();
        if (gap > 0.0001D) {
            if (leader != null) contributions.merge(leader, gap, Double::sum);
            return;
        }
        if (gap < -0.0001D) {
            scaleContributionsTo(pool);
            return;
        }
        if (leader != null && gap != 0.0D) {
            double next = getContribution(leader) + gap;
            if (next <= 0.0000001D) contributions.remove(leader);
            else contributions.put(leader, next);
        }
    }

    /**
     * Resize every share so the ledger sums to {@code target}. Shares are
     * floored to the cent; the leader absorbs the remainder so the sum matches
     * exactly and no money is created.
     */
    public void scaleContributionsTo(double target) {
        if (!Double.isFinite(target) || target <= 0.0D) {
            contributions.clear();
            return;
        }
        double total = contributionTotal();
        if (total <= 0.0000001D) {
            contributions.clear();
            if (leader != null) contributions.put(leader, target);
            return;
        }
        Map<UUID, Double> next = new LinkedHashMap<>();
        double assigned = 0.0D;
        for (Map.Entry<UUID, Double> entry : copyContributions().entrySet()) {
            if (entry.getKey().equals(leader)) continue;
            double share = floorCents(entry.getValue() / total * target);
            if (share > 0.0D) {
                next.put(entry.getKey(), share);
                assigned += share;
            }
        }
        if (assigned > target) {
            double overflow = assigned - target;
            UUID cut = largestShare(next);
            if (cut != null) {
                double reduced = next.get(cut) - overflow;
                if (reduced <= 0.0000001D) next.remove(cut);
                else next.put(cut, reduced);
            }
        } else {
            double remainder = target - assigned;
            if (remainder > 0.0000001D) {
                UUID bucket = leader != null ? leader : largestShare(next);
                if (bucket != null) next.merge(bucket, remainder, Double::sum);
            }
        }
        contributions.clear();
        contributions.putAll(next);
    }

    /**
     * Pro-rata shares of {@code balance}. Each non-leader share is floored to
     * the cent; the leader is paid the rest (their share, rounding dust, and
     * any balance the ledger does not name). The values sum to {@code balance}.
     */
    public Map<UUID, Double> payoutShares(double balance) {
        Map<UUID, Double> out = new LinkedHashMap<>();
        if (!Double.isFinite(balance) || balance <= 0.0D) return out;
        double total = contributionTotal();
        if (total <= 0.0000001D) {
            putShare(out, leader, balance);
            return out;
        }
        double pool = Math.min(balance, total);
        double assigned = 0.0D;
        for (Map.Entry<UUID, Double> entry : copyContributions().entrySet()) {
            if (entry.getKey().equals(leader)) continue;
            double share = floorCents(entry.getValue() / total * pool);
            if (share > 0.0D) {
                out.put(entry.getKey(), share);
                assigned += share;
            }
        }
        double remainder = balance - assigned;
        if (remainder > 0.0000001D) {
            UUID bucket = leader != null ? leader : largestShare(out);
            putShare(out, bucket, remainder);
        }
        return out;
    }

    private static void putShare(Map<UUID, Double> out, UUID id, double amount) {
        if (id == null || !(amount > 0.0D) || !Double.isFinite(amount)) return;
        out.merge(id, amount, Double::sum);
    }

    private static UUID largestShare(Map<UUID, Double> shares) {
        UUID best = null;
        double bestValue = 0.0D;
        for (Map.Entry<UUID, Double> entry : shares.entrySet()) {
            if (entry.getValue() != null && entry.getValue() > bestValue) {
                best = entry.getKey();
                bestValue = entry.getValue();
            }
        }
        return best;
    }

    /** Floor to a cent. The tiny bias keeps binary dust from dropping a cent. */
    static double floorCents(double value) {
        if (!Double.isFinite(value) || value <= 0.0D) return 0.0D;
        return Math.floor((value * 100.0D) + 1.0e-6D) / 100.0D;
    }

    public UUID getLinkedPlotId() {
        return linkedPlotId;
    }

    public void setLinkedPlotId(UUID linkedPlotId) {
        this.linkedPlotId = linkedPlotId;
    }

    public boolean hasLinkedPlot() {
        return linkedPlotId != null;
    }

    public boolean isStarterClaimUsed() {
        return starterClaimUsed;
    }

    public void setStarterClaimUsed(boolean starterClaimUsed) {
        this.starterClaimUsed = starterClaimUsed;
    }

    public long getStarterClaimedAt() {
        return starterClaimedAt;
    }

    public void setStarterClaimedAt(long starterClaimedAt) {
        this.starterClaimedAt = starterClaimedAt;
    }

    public long getStarterRemovalLockUntil() {
        return starterRemovalLockUntil;
    }

    public void setStarterRemovalLockUntil(long starterRemovalLockUntil) {
        this.starterRemovalLockUntil = starterRemovalLockUntil;
    }

    public boolean isStarterRemovalLocked(long now) {
        return starterRemovalLockUntil > now;
    }
}
