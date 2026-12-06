package com.aegisguard.arena;

import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #130 — pins the payout behavior extracted into {@link ArenaRewardService}:
 * equal-share-plus-score-bonus math, the offline entry becoming FAILED, the
 * staff commit/cancel paths, and ledger persistence across save/load.
 */
class ArenaRewardServiceTest {

    @TempDir
    File dataFolder;

    private final Map<String, String> lastFailVars = new HashMap<>();
    private String lastFail;
    private final Map<UUID, Player> online = new HashMap<>();
    private final List<double[]> deposits = new ArrayList<>();
    private final Map<String, Number> cfg = new HashMap<>();
    private final List<ArenaPersistenceQueue> queues = new ArrayList<>();

    @AfterEach
    void closeQueues() throws Exception {
        for (ArenaPersistenceQueue q : queues) {
            // Drain enqueued saves before closing — the single-thread executor is
            // FIFO, so a task that runs after ours means all prior writes landed.
            java.util.concurrent.CountDownLatch drained = new java.util.concurrent.CountDownLatch(1);
            q.enqueue(drained::countDown);
            drained.await(5, java.util.concurrent.TimeUnit.SECONDS);
            q.close();
        }
        queues.clear();
    }

    private ArenaRewardService service() {
        lastFail = null;
        lastFailVars.clear();
        ArenaPersistenceQueue persistence =
                new ArenaPersistenceQueue(Logger.getLogger("test"), dataFolder, 1);
        queues.add(persistence);
        File rewardsFile = new File(dataFolder, "arena-rewards.yml");
        BiConsumer<Player, Runnable> runInline = (p, r) -> r.run();
        Function<UUID, Player> lookup = online::get;
        ArenaRewardService.ConfigView view = new ArenaRewardService.ConfigView() {
            @Override public boolean getBoolean(String key, boolean def) {
                Number n = cfg.get(key);
                return n == null ? def : n.intValue() != 0;
            }
            @Override public double getDouble(String key, double def) {
                Number n = cfg.get(key);
                return n == null ? def : n.doubleValue();
            }
        };
        return new ArenaRewardService(rewardsFile, persistence, runInline, lookup,
                (p, amount) -> { deposits.add(new double[]{amount}); return true; },
                (p, blocks) -> {},
                view,
                new ArenaRewardService.FailureSink() {
                    @Override public String fail(String key) { lastFail = key; return key; }
                    @Override public String fail(String key, String k1, String v1) {
                        lastFail = key;
                        lastFailVars.put(k1, v1);
                        return key;
                    }
                },
                Logger.getLogger("test"));
    }

    private ArenaRun runWith(ArenaParticipant... parts) {
        ArenaRun run = new ArenaRun(UUID.randomUUID(), "arena_x", ArenaMode.PVE_WAVES, parts[0].getPlayerId());
        for (ArenaParticipant p : parts) run.getParticipants().put(p.getPlayerId(), p);
        return run;
    }

    private ArenaParticipant eligible(UUID id, int score) {
        ArenaParticipant p = new ArenaParticipant(id);
        p.setRewardEligible(true);
        p.addScore(score);
        return p;
    }

    // ---- issue() ----

    @Test
    void equalShareAndScoreBonusMath() {
        cfg.put("arena.rewards.enabled", 1);
        cfg.put("arena.rewards.clear_pot", 200.0);
        cfg.put("arena.rewards.score_bonus_share", 0.25);
        cfg.put("arena.rewards.xp_clear", 40.0);

        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        ArenaRun run = runWith(eligible(a, 30), eligible(b, 10));
        run.addPartyScore(40);
        run.setLockedScale(ArenaScalingTable.Row.identity());

        ArenaRewardService svc = service();
        online.put(a, onlinePlayer(a));
        online.put(b, onlinePlayer(b));
        svc.issue(run, null, ArenaEndReason.CLEAR);

        // equalShare = 200/2 = 100; bonus share = 200*.25 = 50 split by score
        // a: 100 + 50*(30/40) = 137.5 ; b: 100 + 50*(10/40) = 112.5
        assertEquals(2, deposits.size());
        double total = deposits.get(0)[0] + deposits.get(1)[0];
        assertEquals(250.0, total, 0.001);
        assertTrue(deposits.stream().anyMatch(d -> Math.abs(d[0] - 137.5) < 0.001));
        assertTrue(deposits.stream().anyMatch(d -> Math.abs(d[0] - 112.5) < 0.001));
        assertTrue(svc.ledger().all().stream()
                .allMatch(e -> e.getStatus() == ArenaRewardStatus.COMMITTED));
    }

    @Test
    void offlinePlayerEntryBecomesFailed() {
        cfg.put("arena.rewards.enabled", 1);
        cfg.put("arena.rewards.wipe_pot", 50.0);
        UUID a = UUID.randomUUID();
        ArenaRun run = runWith(eligible(a, 10));
        run.setLockedScale(ArenaScalingTable.Row.identity());

        ArenaRewardService svc = service();
        svc.issue(run, null, ArenaEndReason.WIPE);

        ArenaRewardEntry entry = svc.ledger().all().iterator().next();
        assertEquals(ArenaRewardStatus.FAILED, entry.getStatus());
        assertEquals(0, deposits.size());
    }

    @Test
    void rewardsDisabledIssuesNothing() {
        cfg.put("arena.rewards.enabled", 0);
        UUID a = UUID.randomUUID();
        ArenaRun run = runWith(eligible(a, 10));
        run.setLockedScale(ArenaScalingTable.Row.identity());

        ArenaRewardService svc = service();
        svc.issue(run, null, ArenaEndReason.CLEAR);
        assertTrue(svc.ledger().all().isEmpty());
    }

    // ---- resolve() ----

    @Test
    void commitPathPaysAndMarksCommitted() {
        UUID a = UUID.randomUUID();
        ArenaRewardService svc = service();
        ArenaRewardEntry entry = svc.ledger().getOrCreate(UUID.randomUUID(), a, "clear");
        entry.setAmounts(100.0, 10L, 5);
        Player p = onlinePlayer(a);
        online.put(a, p);

        assertNull(svc.resolve(entry.getEntryId(), true));
        assertEquals(ArenaRewardStatus.COMMITTED, entry.getStatus());
        assertEquals(1, deposits.size());
        assertEquals(100.0, deposits.get(0)[0], 0.001);
    }

    @Test
    void commitOnWrongStatusFailsWithArenaRewardBadStatus() {
        UUID a = UUID.randomUUID();
        ArenaRewardService svc = service();
        ArenaRewardEntry entry = svc.ledger().getOrCreate(UUID.randomUUID(), a, "clear");
        entry.setAmounts(10.0, 1L, 0);
        entry.setStatus(ArenaRewardStatus.COMMITTED);
        online.put(a, onlinePlayer(a));

        String key = svc.resolve(entry.getEntryId(), true);
        assertEquals("arena_reward_bad_status", key);
        assertEquals("COMMITTED", lastFailVars.get("STATUS"));
        assertEquals(0, deposits.size());
    }

    @Test
    void commitWithoutAmountsFailsWithNoAmounts() {
        ArenaRewardService svc = service();
        ArenaRewardEntry entry = svc.ledger().getOrCreate(UUID.randomUUID(), UUID.randomUUID(), "clear");
        assertEquals("arena_reward_no_amounts", svc.resolve(entry.getEntryId(), true));
    }

    @Test
    void rollbackOrCancelPath() throws Exception {
        ArenaRewardService svc = service();
        ArenaRewardEntry entry = svc.ledger().getOrCreate(UUID.randomUUID(), UUID.randomUUID(), "clear");
        entry.setAmounts(10.0, 1L, 0);
        assertNull(svc.resolve(entry.getEntryId(), false));
        assertEquals(ArenaRewardStatus.CANCELLED, entry.getStatus());
        // resolve() marks dirty and enqueues a save that clears it — the flag
        // itself races the queue, so drain to a barrier and prove the save ran.
        java.util.concurrent.CountDownLatch drained = new java.util.concurrent.CountDownLatch(1);
        queues.get(queues.size() - 1).enqueue(drained::countDown);
        assertTrue(drained.await(5, java.util.concurrent.TimeUnit.SECONDS));
        assertTrue(new File(dataFolder, "arena-rewards.yml").exists());
    }

    @Test
    void unknownEntryFailsWithKey() {
        ArenaRewardService svc = service();
        assertEquals("arena_unknown_reward_entry", svc.resolve("nope", true));
    }

    // ---- persistence ----

    @Test
    void ledgerSurvivesSaveAndLoad() {
        ArenaRewardService svc = service();
        UUID player = UUID.randomUUID();
        ArenaRewardEntry entry = svc.ledger().getOrCreate(UUID.randomUUID(), player, "clear");
        entry.setAmounts(42.0, 4L, 9);

        svc.save();
        assertTrue(new File(dataFolder, "arena-rewards.yml").exists());

        ArenaRewardService reloaded = service();
        reloaded.load();
        ArenaRewardEntry back = reloaded.ledger().get(entry.getEntryId());
        assertTrue(back != null, "entry must round-trip through arena-rewards.yml");
        assertEquals(42.0, back.getMoney(), 0.001);
        assertEquals(4L, back.getClaimBlocks());
    }

    private Player onlinePlayer(UUID id) {
        Player p = mock(Player.class);
        when(p.isOnline()).thenReturn(true);
        when(p.getUniqueId()).thenReturn(id);
        return p;
    }
}
