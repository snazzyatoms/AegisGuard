package com.aegisguard.claimblocks;

import com.aegisguard.AegisGuard;
import com.aegisguard.testkit.FakeEconomy;
import com.aegisguard.testkit.TestPlugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * #238 recurrence guarantee — every credit path on {@link ClaimBlockManager}
 * is classified: does a block it grants end up in the sellable pool
 * ({@link ClaimBlockData#getSellableNonStarter()}) or not? Any new credit
 * method fails this test until someone classifies it.
 */
class ClaimBlockProvenanceTest {

    /**
     * name(args) → whether credited blocks are sellable.
     * <ul>
     *   <li>gifted: player-to-player transfers — never sellable (#238).</li>
     *   <li>everything else: earned/admin/bought/admin-set — sellable.</li>
     * </ul>
     */
    private static final Map<String, Boolean> SELLABLE_TABLE = Map.of(
            "addEarned", true,
            "addBonus", true,
            "addBought", true,
            "addBoughtFromExchange", true,
            "addGifted", false,
            "adjustAvailableBlocks", true,   // staff grants land in the bonus bucket
            "setAvailableBlocks", true);

    @TempDir
    Path dataFolder;

    private AegisGuard plugin;
    private ClaimBlockManager blocks;

    @BeforeEach
    void setUp() {
        plugin = TestPlugin.create(dataFolder, new FakeEconomy());
        blocks = new ClaimBlockManager(plugin);
        when(plugin.getClaimBlockManager()).thenReturn(blocks);
    }

    @Test
    void everyBalanceCreditMethodIsClassified() {
        Set<String> creditMethods = new LinkedHashSet<>();
        for (Method m : ClaimBlockManager.class.getDeclaredMethods()) {
            if (!Modifier.isPublic(m.getModifiers())) continue;
            String name = m.getName();
            if (!(name.startsWith("add") || name.startsWith("adjust") || name.startsWith("set"))) continue;
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 2 && params[0] == UUID.class && params[1] == long.class) {
                creditMethods.add(name);
            }
        }
        for (String method : creditMethods) {
            assertTrue(SELLABLE_TABLE.containsKey(method),
                    () -> "ClaimBlockManager." + method + "(UUID, long) credits a balance but is not "
                            + "classified in the provenance table — decide whether its blocks are sellable.");
        }
        for (String expected : SELLABLE_TABLE.keySet()) {
            assertTrue(creditMethods.contains(expected),
                    () -> "provenance table lists " + expected + " but no such (UUID, long) method exists");
        }
    }

    @Test
    void classifiedMethodsCreditTheDeclaredBucket() throws Exception {
        for (Map.Entry<String, Boolean> entry : SELLABLE_TABLE.entrySet()) {
            UUID id = UUID.randomUUID();
            ClaimBlockData data = blocks.getOrCreate(id);
            long before = data.getSellableNonStarter();

            switch (entry.getKey()) {
                case "setAvailableBlocks" -> blocks.setAvailableBlocks(id, 600L);
                case "adjustAvailableBlocks" -> blocks.adjustAvailableBlocks(id, 100L);
                case "addEarned" -> blocks.addEarned(id, 100L);
                case "addBonus" -> blocks.addBonus(id, 100L);
                case "addBought" -> blocks.addBought(id, 100L);
                case "addBoughtFromExchange" -> blocks.addBoughtFromExchange(id, 100L);
                case "addGifted" -> blocks.addGifted(id, 100L);
                default -> throw new IllegalStateException(entry.getKey());
            }

            long delta = data.getSellableNonStarter() - before;
            assertEquals(entry.getValue() ? 100L : 0L, delta,
                    () -> entry.getKey() + " credited 100 blocks; sellable delta should be "
                            + (entry.getValue() ? 100 : 0));
        }
    }
}
