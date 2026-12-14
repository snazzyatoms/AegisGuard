package com.aegisguard.claimblocks;

import com.aegisguard.AegisGuard;
import com.aegisguard.claimblocks.ClaimBlockExchangeService.Result;
import com.aegisguard.claimblocks.ClaimBlockExchangeService.ResultType;
import com.aegisguard.testkit.FakeEconomy;
import com.aegisguard.testkit.TestPlugin;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #238 — gifts keep their provenance. A gifted ClaimBlock is usable for land
 * but never sellable through the exchange, so a fresh alt account cannot
 * launder its starter grant into money for a main account.
 */
class Issue238GiftProvenanceTest {

    @TempDir
    Path dataFolder;

    private AegisGuard plugin;
    private ClaimBlockManager blocks;
    private ClaimBlockExchangeService exchange;

    @BeforeEach
    void setUp() {
        FakeEconomy economy = new FakeEconomy();
        plugin = TestPlugin.create(dataFolder, economy);
        blocks = new ClaimBlockManager(plugin);
        when(plugin.getClaimBlockManager()).thenReturn(blocks);
        exchange = new ClaimBlockExchangeService(plugin);
    }

    private Player sender(UUID id) {
        Player player = TestPlugin.onlinePlayer(id, "sender-" + id.toString().substring(0, 6));
        when(player.hasPermission(anyString())).thenReturn(true);
        // spend()/canAfford resolve the player through the server.
        if (plugin.getServer() == null) {
            org.bukkit.Server server = mock(org.bukkit.Server.class);
            when(plugin.getServer()).thenReturn(server);
        }
        when(plugin.getServer().getPlayer(id)).thenReturn(player);
        return player;
    }

    private Player seller(UUID id) {
        Player player = TestPlugin.onlinePlayer(id, "seller-" + id.toString().substring(0, 6));
        when(player.hasPermission(anyString())).thenReturn(true);
        World world = mock(World.class);
        when(world.getName()).thenReturn("world");
        when(player.getWorld()).thenReturn(world);
        return player;
    }

    @Test
    void giftedBlocksAreClaimableButNotSellable() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        blocks.addEarned(a, 200L);

        ClaimBlockManager.GiftResult result = blocks.gift(sender(a), b, 100L);
        assertTrue(result.success(), () -> "gift failed: " + result.reason());

        ClaimBlockData recipient = blocks.getOrCreate(b);
        assertEquals(100L, recipient.getGiftedBlocks());
        assertEquals(0L, recipient.getBonusBlocks());
        // Gifted blocks count toward the land ledger…
        assertEquals(100L, recipient.getTotalNonStarter());
        assertEquals(600L, blocks.getTotalBlocks(b));
        // …but never toward the sellable pool.
        assertEquals(0L, recipient.getSellableNonStarter());
    }

    @Test
    void sellTradeNamesGiftedBlocksWhenTheyCoverTheShortfall() {
        UUID b = UUID.randomUUID();
        blocks.addGifted(b, 500L);

        Result result = exchange.sellTrade(seller(b), 500L);
        assertEquals(ResultType.GIFTED_NOT_SELLABLE, result.type());

        // Earned blocks still sell normally.
        blocks.addEarned(b, 50L);
        Result earnedSell = exchange.sellTrade(seller(b), 50L);
        assertEquals(ResultType.OK, earnedSell.type());
    }

    @Test
    void starterOnlyAccountCannotGift() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();

        ClaimBlockManager.GiftResult result = blocks.gift(sender(a), b, 500L);
        assertFalse(result.success());
        assertEquals("starter_not_giftable", result.reason());
        // Sender balance untouched; recipient got nothing.
        assertEquals(500L, blocks.getTotalBlocks(a));
        assertEquals(500L, blocks.getTotalBlocks(b));
    }

    @Test
    void allowStarterBlocksOptInRestoresGiftingFromStarter() {
        plugin.getConfig().set("claim_blocks.gift.allow_starter_blocks", true);
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();

        ClaimBlockManager.GiftResult result = blocks.gift(sender(a), b, 400L);
        assertTrue(result.success(), () -> "gift failed: " + result.reason());
        assertEquals(100L, blocks.getAvailableBlocks(a));
        assertEquals(400L, blocks.getOrCreate(b).getGiftedBlocks());
    }

    @Test
    void sellableByRecipientOptInRestoresOldBonusCredit() {
        plugin.getConfig().set("claim_blocks.gift.sellable_by_recipient", true);
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        blocks.addEarned(a, 200L);

        ClaimBlockManager.GiftResult result = blocks.gift(sender(a), b, 100L);
        assertTrue(result.success(), () -> "gift failed: " + result.reason());

        ClaimBlockData recipient = blocks.getOrCreate(b);
        assertEquals(0L, recipient.getGiftedBlocks());
        assertEquals(100L, recipient.getBonusBlocks());
        assertEquals(100L, recipient.getSellableNonStarter());
    }

    @Test
    void giftedBlocksSurviveYamlRoundTrip() {
        UUID b = UUID.randomUUID();
        blocks.addGifted(b, 250L);
        blocks.save();

        ClaimBlockManager reloaded = new ClaimBlockManager(plugin);
        assertEquals(250L, reloaded.getOrCreate(b).getGiftedBlocks());
        assertEquals(250L, reloaded.getTotalBlocks(b) - 500L);
        assertEquals(0L, reloaded.getOrCreate(b).getSellableNonStarter());
    }
}
