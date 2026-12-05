package com.aegisguard.arena;

import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class ArenaRewardLedgerTest {

    @Test
    void committedPayoutCannotBeginAgain() {
        ArenaRewardLedger ledger = new ArenaRewardLedger();
        UUID run = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        ArenaRewardEntry entry = ledger.getOrCreate(run, player, "clear");
        assertTrue(ledger.beginProcessing(entry));
        ledger.markCommitted(entry);
        assertFalse(ledger.beginProcessing(entry));
        assertTrue(ledger.alreadyCommitted(run, player, "clear"));
    }

    @Test
    void processingInterruptedBecomesNeedsReview() {
        ArenaRewardLedger ledger = new ArenaRewardLedger();
        ArenaRewardEntry entry = ledger.getOrCreate(UUID.randomUUID(), UUID.randomUUID(), "milestone");
        assertTrue(ledger.beginProcessing(entry));
        // Second begin while PROCESSING → NEEDS_REVIEW, no payout
        assertFalse(ledger.beginProcessing(entry));
        assertEquals(ArenaRewardStatus.NEEDS_REVIEW, entry.getStatus());
    }

    @Test
    void rejectedPayoutIsMarkedFailedNotCommitted() {
        ArenaRewardLedger ledger = new ArenaRewardLedger();
        UUID run = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        ArenaRewardEntry entry = ledger.getOrCreate(run, playerId, "clear");
        entry.setAmounts(80.0D, 4L, 3);
        assertTrue(ledger.beginProcessing(entry));

        Player player = mock(Player.class);
        AtomicBoolean grantedBlocks = new AtomicBoolean(false);
        ArenaRewardPayer payer = new ArenaRewardPayer(
                (p, amount) -> false,
                (p, blocks) -> grantedBlocks.set(true));

        IllegalStateException rejected = assertThrows(IllegalStateException.class,
                () -> payer.pay(player, entry));
        ledger.markFailed(entry, rejected.getMessage());

        assertEquals("Economy deposit rejected", rejected.getMessage());
        assertFalse(grantedBlocks.get());
        verify(player, never()).giveExp(org.mockito.ArgumentMatchers.anyInt());
        assertEquals(ArenaRewardStatus.FAILED, entry.getStatus());
        assertNotEquals(ArenaRewardStatus.COMMITTED, entry.getStatus());
        assertFalse(ledger.alreadyCommitted(run, playerId, "clear"));
        assertTrue(ledger.needsReview().contains(entry));
        assertEquals(80.0D, entry.getMoney(), 0.0D);
        assertEquals(4L, entry.getClaimBlocks());
        assertEquals(3, entry.getXp());
    }

    @Test
    void sanitizeAfterLoadMarksProcessingAsNeedsReview() {
        ArenaRewardLedger ledger = new ArenaRewardLedger();
        ArenaRewardEntry entry = ledger.getOrCreate(UUID.randomUUID(), UUID.randomUUID(), "clear");
        entry.setStatus(ArenaRewardStatus.PROCESSING);
        ledger.sanitizeAfterLoad();
        assertEquals(ArenaRewardStatus.NEEDS_REVIEW, entry.getStatus());
    }
}
