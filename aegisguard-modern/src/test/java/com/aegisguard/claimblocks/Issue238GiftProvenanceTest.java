package com.aegisguard.claimblocks;

import com.aegisguard.AegisGuard;
import com.aegisguard.claimblocks.ClaimBlockExchangeService.Result;
import com.aegisguard.claimblocks.ClaimBlockExchangeService.ResultType;
import com.aegisguard.config.AGConfig;
import com.aegisguard.testkit.FakeEconomy;
import com.aegisguard.testkit.TestPlugin;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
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

    /**
     * #274 — several gifts of the same non-starter balance start together.
     * Exactly one may succeed, and the rest must not spend the starter grant.
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    void issue274ConcurrentGiftsCannotOverdraftNonStarterOrSpendStarter() throws Exception {
        int threads = 8;
        long starter = plugin.cfg().getClaimBlocksStarterAmount();
        for (int round = 0; round < 20; round++) {
            UUID senderId = UUID.randomUUID();
            blocks.addEarned(senderId, 100L);
            Player player = sender(senderId);
            when(player.hasPermission("aegis.admin.bypass-limits")).thenReturn(false);

            UUID[] recipients = new UUID[threads];
            List<Future<ClaimBlockManager.GiftResult>> futures = new ArrayList<>();
            CyclicBarrier barrier = new CyclicBarrier(threads);
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            try {
                for (int i = 0; i < threads; i++) {
                    recipients[i] = UUID.randomUUID();
                    UUID recipient = recipients[i];
                    futures.add(pool.submit(() -> {
                        barrier.await(5, TimeUnit.SECONDS);
                        return blocks.gift(player, recipient, 100L);
                    }));
                }
                int wins = 0;
                for (Future<ClaimBlockManager.GiftResult> future : futures) {
                    ClaimBlockManager.GiftResult result = future.get(5, TimeUnit.SECONDS);
                    if (result.success()) {
                        wins++;
                    } else {
                        assertTrue("starter_not_giftable".equals(result.reason())
                                        || "insufficient_blocks".equals(result.reason()),
                                "round " + round + " failed with " + result.reason());
                    }
                }
                assertEquals(1, wins, "round " + round);
            } finally {
                pool.shutdownNow();
            }

            ClaimBlockData senderData = blocks.getOrCreate(senderId);
            assertEquals(0L, senderData.getSpentBlocks(), "round " + round);
            assertEquals(0L, senderData.getEarnedBlocks(), "round " + round);
            long gifted = 0L;
            for (UUID recipient : recipients) {
                gifted += blocks.getOrCreate(recipient).getGiftedBlocks();
            }
            assertEquals(100L, gifted, "round " + round);
            assertEquals(starter, blocks.getAvailableBlocks(senderId), "round " + round);
        }
    }

    /**
     * #274 — a spend lands after the unlocked pre-check and before ioLock.
     * The in-lock re-check must reject the gift without eating earned blocks
     * or charging an extra starter-backed spend.
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    void issue274GiftRechecksAfterConcurrentSpend() throws Exception {
        UUID senderId = UUID.randomUUID();
        UUID recipient = UUID.randomUUID();
        blocks.addEarned(senderId, 100L);

        ClaimBlockManager.GiftResult result = giftAfterExternalDrain(senderId, recipient, 100L,
                () -> assertTrue(blocks.spend(senderId, 550L), "spend should drain the wallet"));

        assertFalse(result.success());
        assertEquals("insufficient_blocks", result.reason());
        assertEquals(0L, blocks.getOrCreate(recipient).getGiftedBlocks());
        assertEquals(100L, blocks.getOrCreate(senderId).getEarnedBlocks());
        assertEquals(550L, blocks.getOrCreate(senderId).getSpentBlocks());
    }

    /**
     * #274 — a bucket drain (the shape of a sell) removes the giftable blocks
     * but leaves the starter grant. The gift must fail closed instead of
     * spending that grant.
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    void issue274GiftRechecksAfterBucketDrain() throws Exception {
        UUID senderId = UUID.randomUUID();
        UUID recipient = UUID.randomUUID();
        blocks.addEarned(senderId, 100L);
        long starter = plugin.cfg().getClaimBlocksStarterAmount();

        ClaimBlockManager.GiftResult result = giftAfterExternalDrain(senderId, recipient, 100L,
                () -> blocks.setAvailableBlocks(senderId, starter));

        assertFalse(result.success());
        assertEquals("starter_not_giftable", result.reason());
        assertEquals(0L, blocks.getOrCreate(recipient).getGiftedBlocks());
        assertEquals(0L, blocks.getOrCreate(recipient).getBonusBlocks());
        assertEquals(0L, blocks.getOrCreate(senderId).getEarnedBlocks());
        assertEquals(0L, blocks.getOrCreate(senderId).getSpentBlocks());
        assertEquals(starter, blocks.getAvailableBlocks(senderId));
    }

    /**
     * Runs {@code drain} on the calling thread after {@code gift} has passed
     * its unlocked balance checks and before it enters {@code ioLock}. The
     * daily-limit read sits in that window.
     */
    private ClaimBlockManager.GiftResult giftAfterExternalDrain(UUID senderId, UUID recipient, long amount,
                                                                 Runnable drain) throws Exception {
        Player player = sender(senderId);
        when(player.hasPermission("aegis.admin.bypass-limits")).thenReturn(false);

        CountDownLatch reachedGate = new CountDownLatch(1);
        CountDownLatch drainFinished = new CountDownLatch(1);
        AtomicBoolean armed = new AtomicBoolean();

        FileConfiguration rawSpy = spy(plugin.cfg().raw());
        AGConfig cfgSpy = spy(plugin.cfg());
        when(cfgSpy.raw()).thenReturn(rawSpy);
        when(plugin.cfg()).thenReturn(cfgSpy);
        doAnswer(inv -> {
            long value = (long) inv.callRealMethod();
            if ("claim_blocks.gift.daily_limit".equals(inv.getArgument(0))
                    && armed.compareAndSet(false, true)) {
                reachedGate.countDown();
                if (!drainFinished.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("balance drain did not finish before gift continued");
                }
            }
            return value;
        }).when(rawSpy).getLong(anyString(), anyLong());

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<ClaimBlockManager.GiftResult> pending = pool.submit(() -> blocks.gift(player, recipient, amount));
            assertTrue(reachedGate.await(5, TimeUnit.SECONDS), "gift never reached the pre-lock window");
            drain.run();
            drainFinished.countDown();
            return pending.get(5, TimeUnit.SECONDS);
        } finally {
            drainFinished.countDown();
            pool.shutdown();
            if (!pool.awaitTermination(5, TimeUnit.SECONDS)) {
                pool.shutdownNow();
            }
        }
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
