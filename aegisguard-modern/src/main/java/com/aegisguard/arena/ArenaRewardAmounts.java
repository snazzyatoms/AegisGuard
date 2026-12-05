package com.aegisguard.arena;

/**
 * Per-player arena payout: equal share of the milestone pot plus a score bonus.
 * {@code milestonePot} is already scaled by the run's reward multiplier.
 */
final class ArenaRewardAmounts {

    private final double money;
    private final long claimBlocks;
    private final int xp;

    private ArenaRewardAmounts(double money, long claimBlocks, int xp) {
        this.money = money;
        this.claimBlocks = claimBlocks;
        this.xp = xp;
    }

    double money() { return money; }
    long claimBlocks() { return claimBlocks; }
    int xp() { return xp; }

    static ArenaRewardAmounts forPlayer(double milestonePot, int eligibleCount, double bonusShare,
                                         int partyScore, int personalScore, double configuredXp) {
        int count = Math.max(1, eligibleCount);
        double equalShare = milestonePot / count;
        int totalScore = Math.max(1, partyScore);
        double share = Math.max(0.0D, bonusShare);
        double scoreBonus = milestonePot * share * (personalScore / (double) totalScore);
        double amount = equalShare + scoreBonus;
        long blocks = (long) Math.max(0, amount / 10.0D);
        int xp = (int) Math.max(0, configuredXp);
        return new ArenaRewardAmounts(amount, blocks, xp);
    }
}
