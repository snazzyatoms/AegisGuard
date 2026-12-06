package com.aegisguard.arena;

import org.bukkit.entity.Player;

import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Pays the amounts stored on an {@link ArenaRewardEntry}.
 * Money is deposited first. A rejected deposit throws before claim blocks or XP
 * are granted, so a retry cannot pay those twice while the money is still owed.
 */
public final class ArenaRewardPayer {

    public interface MoneyPort {
        boolean deposit(Player player, double amount);
    }

    public interface BlocksPort {
        void grant(Player player, long blocks);
    }

    private final MoneyPort money;
    private final BlocksPort blocks;
    private final Logger logger;

    public ArenaRewardPayer(MoneyPort money, BlocksPort blocks) {
        this(money, blocks, null);
    }

    public ArenaRewardPayer(MoneyPort money, BlocksPort blocks, Logger logger) {
        this.money = money;
        this.blocks = blocks;
        this.logger = logger;
    }

    public void pay(Player player, ArenaRewardEntry entry) {
        if (entry == null) {
            throw new IllegalStateException("Economy deposit rejected");
        }
        double amount = entry.getMoney();
        long claimBlocks = entry.getClaimBlocks();
        int xp = entry.getXp();
        if (player == null) {
            if (amount > 0.0D) {
                throw new IllegalStateException("Player offline for money payout");
            }
            return;
        }
        if (amount > 0.0D) {
            boolean paid;
            try {
                paid = money != null && money.deposit(player, amount);
            } catch (Throwable t) {
                throw new IllegalStateException("Economy deposit failed: " + t.getMessage(), t);
            }
            if (!paid) {
                throw new IllegalStateException("Economy deposit rejected");
            }
        }
        try {
            if (claimBlocks > 0L && blocks != null) {
                blocks.grant(player, claimBlocks);
            }
        } catch (Throwable t) {
            if (logger != null) logger.log(Level.FINE, "[Arena] Claim-block grant skipped", t);
        }
        try {
            if (xp > 0) player.giveExp(xp);
        } catch (Throwable t) {
            if (logger != null) logger.log(Level.FINE, "[Arena] XP grant skipped", t);
        }
        entry.setDetail(String.format(Locale.ROOT, "money=%.2f blocks=%d xp=%d", amount, claimBlocks, xp));
    }
}
