package com.aegisguard.config;

import com.aegisguard.AegisGuard;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Pins each {@link ConfigKeys} accessor to the value shipped in
 * {@code src/main/resources/config.yml}. A key read with the same result on the
 * shipped file and on an empty config cannot drift between call sites.
 */
class ConfigDefaultsTest {

    private AGConfig configOver(YamlConfiguration yaml) {
        AegisGuard plugin = mock(AegisGuard.class);
        when(plugin.getConfig()).thenReturn(yaml);
        return new AGConfig(plugin);
    }

    private YamlConfiguration shipped() throws Exception {
        return YamlConfiguration.loadConfiguration(
                Path.of("src/main/resources/config.yml").toFile());
    }

    @Test
    void startingBlocksMatchesShippedValue() throws Exception {
        assertEquals(500L, configOver(shipped()).getClaimBlocksStarterAmount());
        assertEquals(500L, configOver(new YamlConfiguration()).getClaimBlocksStarterAmount());
        assertEquals(500L, ConfigKeys.STARTING_BLOCKS_DEFAULT);
    }

    @Test
    void firstClaimMaxAreaMatchesShippedValue() throws Exception {
        assertEquals(100L, configOver(shipped()).getFirstClaimLimitMaxArea());
        assertEquals(100L, configOver(new YamlConfiguration()).getFirstClaimLimitMaxArea());
        assertEquals(100L, ConfigKeys.FIRST_CLAIM_MAX_AREA_DEFAULT);
    }

    @Test
    void mobBarrierEnabledMatchesShippedValue() throws Exception {
        assertEquals(true, configOver(shipped()).isMobBarrierEnabled());
        assertEquals(true, configOver(new YamlConfiguration()).isMobBarrierEnabled());
        assertEquals(true, ConfigKeys.MOB_BARRIER_ENABLED_DEFAULT);
    }

    @Test
    void expansionMaxRadiusGlobalMatchesShippedValue() throws Exception {
        assertEquals(200, configOver(shipped()).getExpansionMaxRadiusGlobal());
        assertEquals(200, configOver(new YamlConfiguration()).getExpansionMaxRadiusGlobal());
        assertEquals(200, ConfigKeys.EXPANSION_MAX_RADIUS_GLOBAL_DEFAULT);
    }

    @Test
    void mergeCostMatchesShippedValue() throws Exception {
        assertEquals(500.0D, configOver(shipped()).getMergeCost());
        assertEquals(500.0D, configOver(new YamlConfiguration()).getMergeCost());
        assertEquals(500.0D, ConfigKeys.CLAIMS_MERGING_COST_DEFAULT);
    }

    @Test
    void legacyStarterAliasStillMigrates() throws Exception {
        YamlConfiguration legacy = new YamlConfiguration();
        legacy.set(ConfigKeys.STARTER_AMOUNT_LEGACY, 777L);
        assertEquals(777L, configOver(legacy).getClaimBlocksStarterAmount());
    }
}
