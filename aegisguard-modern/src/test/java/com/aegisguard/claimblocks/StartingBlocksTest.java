package com.aegisguard.claimblocks;

import com.aegisguard.AegisGuard;
import com.aegisguard.config.AGConfig;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #129 — the starting-balance fallback must be identical everywhere.
 * Historically {@code ClaimBlockManager} fell back to 1000 while
 * {@code ClaimBlockExchangeService} fell back to 0; both now read
 * {@link AGConfig#getClaimBlocksStarterAmount()} (500 when the key is absent).
 */
class StartingBlocksTest {

    @TempDir
    File dataFolder;

    private ClaimBlockManager managerOver(YamlConfiguration yaml) {
        AegisGuard plugin = mock(AegisGuard.class);
        when(plugin.getConfig()).thenReturn(yaml);
        when(plugin.getDataFolder()).thenReturn(dataFolder);
        AGConfig cfg = new AGConfig(plugin);
        when(plugin.cfg()).thenReturn(cfg);
        return new ClaimBlockManager(plugin);
    }

    @Test
    void missingKeyYieldsShippedStartingBalance() {
        ClaimBlockManager mgr = managerOver(new YamlConfiguration());
        assertEquals(500L, mgr.getTotalBlocks(UUID.randomUUID()));
    }

    @Test
    void managerMatchesAccessorOnMissingKey() {
        ClaimBlockManager mgr = managerOver(new YamlConfiguration());
        UUID id = UUID.randomUUID();
        assertEquals(mgr.getOrCreate(id).getEarnedBlocks()
                + 500L, mgr.getTotalBlocks(id));
    }
}
