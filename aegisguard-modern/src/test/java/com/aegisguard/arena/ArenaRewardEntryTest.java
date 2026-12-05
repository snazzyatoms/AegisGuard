package com.aegisguard.arena;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class ArenaRewardEntryTest {

    @Test
    void amountsRoundTripThroughYaml() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        ArenaRewardEntry entry = new ArenaRewardEntry(runId, playerId, "clear");
        entry.setAmounts(123.45D, 7L, 9);
        entry.setStatus(ArenaRewardStatus.NEEDS_REVIEW);
        entry.setDetail("held for review");
        long updatedAt = entry.getUpdatedAt();

        YamlConfiguration yaml = new YamlConfiguration();
        entry.writeTo(yaml.createSection("entries.one"));
        YamlConfiguration loaded = new YamlConfiguration();
        loaded.loadFromString(yaml.saveToString());

        ArenaRewardEntry roundTrip = ArenaRewardEntry.readFrom(loaded.getConfigurationSection("entries.one"));
        assertNotNull(roundTrip);
        assertEquals(entry.getEntryId(), roundTrip.getEntryId());
        assertEquals(runId, roundTrip.getRunId());
        assertEquals(playerId, roundTrip.getPlayerId());
        assertEquals("clear", roundTrip.getRewardKey());
        assertEquals(ArenaRewardStatus.NEEDS_REVIEW, roundTrip.getStatus());
        assertEquals("held for review", roundTrip.getDetail());
        assertEquals(updatedAt, roundTrip.getUpdatedAt());
        assertEquals(123.45D, roundTrip.getMoney(), 0.0D);
        assertEquals(7L, roundTrip.getClaimBlocks());
        assertEquals(9, roundTrip.getXp());
    }

    @Test
    void legacyEntryWithoutAmountsLoadsAsZero() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        String raw = """
                entry:
                  runId: %s
                  playerId: %s
                  rewardKey: clear
                  status: FAILED
                  detail: Player offline for money payout
                """.formatted(runId, playerId);
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(raw);

        ArenaRewardEntry entry = ArenaRewardEntry.readFrom(yaml.getConfigurationSection("entry"));
        assertNotNull(entry);
        assertEquals(0.0D, entry.getMoney(), 0.0D);
        assertEquals(0L, entry.getClaimBlocks());
        assertEquals(0, entry.getXp());
        assertFalse(entry.hasRecordedAmounts());
        assertEquals(ArenaRewardStatus.FAILED, entry.getStatus());
    }
}
