package com.aegisguard.territory;

import com.aegisguard.AegisGuard;
import com.aegisguard.testkit.TestPlugin;
import com.aegisguard.territory.TerritoryLifeService.ActivityEntry;
import org.bukkit.Bukkit;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

/**
 * #218 — a filtered /ag activity view must find matching entries even when
 * more than `limit` entries of other types are newer: the type filter runs
 * before the cap, not after.
 */
class TerritoryLifeServiceTest {

    @Test
    void typeFilterAppliesBeforeTheCap(@TempDir Path dir) {
        AegisGuard plugin = TestPlugin.create(dir);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getPluginManager).thenReturn(mock(PluginManager.class));
            TerritoryLifeService life = new TerritoryLifeService(plugin);

            UUID plotId = UUID.randomUUID();
            for (int i = 0; i < 60; i++) {
                life.log(plotId, null, "WARD_CHANGED", "w" + i);
            }
            life.log(plotId, null, "MEMBER_ROLE", "member-role");

            List<ActivityEntry> filtered = life.activity(plotId, Set.of("MEMBER_ROLE"), 20);
            assertEquals(1, filtered.size());
            assertEquals("MEMBER_ROLE", filtered.get(0).type());

            // Unfiltered still caps at the requested limit.
            assertEquals(20, life.activity(plotId, 20).size());
        }
    }

    @Test
    void nullTypeFilterMatchesEverything(@TempDir Path dir) {
        AegisGuard plugin = TestPlugin.create(dir);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getPluginManager).thenReturn(mock(PluginManager.class));
            TerritoryLifeService life = new TerritoryLifeService(plugin);

            UUID plotId = UUID.randomUUID();
            life.log(plotId, null, "WARD_CHANGED", "a");
            life.log(plotId, null, "MEMBER_ROLE", "b");

            assertEquals(2, life.activity(plotId, null, 10).size());
        }
    }
}
