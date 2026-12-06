package com.aegisguard.arena;

import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class ArenaRewardPayerTest {

    @Test
    void paysStoredAmountNotFifty() {
        Player player = mock(Player.class);
        ArenaRewardEntry entry = new ArenaRewardEntry(UUID.randomUUID(), UUID.randomUUID(), "clear");
        entry.setAmounts(123.45D, 7L, 9);

        AtomicReference<Double> deposited = new AtomicReference<>();
        AtomicLong granted = new AtomicLong(-1L);
        ArenaRewardPayer payer = new ArenaRewardPayer(
                (p, amount) -> {
                    deposited.set(amount);
                    return true;
                },
                (p, blocks) -> granted.set(blocks));

        payer.pay(player, entry);

        assertEquals(123.45D, deposited.get(), 0.0D);
        assertEquals(7L, granted.get());
        verify(player).giveExp(9);
    }

    @Test
    void rejectedDepositThrowsAndGrantsNothingElse() {
        Player player = mock(Player.class);
        ArenaRewardEntry entry = new ArenaRewardEntry(UUID.randomUUID(), UUID.randomUUID(), "wipe_wave_3");
        entry.setAmounts(80.0D, 4L, 3);

        AtomicLong granted = new AtomicLong(-1L);
        ArenaRewardPayer payer = new ArenaRewardPayer(
                (p, amount) -> false,
                (p, blocks) -> granted.set(blocks));

        IllegalStateException rejected = assertThrows(IllegalStateException.class,
                () -> payer.pay(player, entry));

        assertEquals("Economy deposit rejected", rejected.getMessage());
        assertEquals(-1L, granted.get());
        verify(player, never()).giveExp(org.mockito.ArgumentMatchers.anyInt());
        assertNull(entry.getDetail());
    }
}
