package com.aegisguard;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every plugin.yml softdepend that was previously unbacked is either implemented
 * or removed. mcMMO and Jobs stay out; CoreProtect and PlotSquared have real code.
 */
class SoftDependHooksContractTest {

    @Test
    void pluginManifestMatchesRealIntegrations() throws Exception {
        String pluginYml = Files.readString(Path.of("src/main/resources/plugin.yml"));
        assertTrue(pluginYml.contains("\n  - CoreProtect\n"));
        assertTrue(pluginYml.contains("\n  - PlotSquared\n"));
        assertTrue(pluginYml.contains("\n  - Lands\n"));
        assertFalse(pluginYml.contains("mcMMO"), "mcMMO has no integration and must not be a softdepend");
        assertFalse(pluginYml.contains("\n  - Jobs\n"), "Jobs has no integration and must not be a softdepend");

        String config = Files.readString(Path.of("src/main/resources/config.yml"));
        assertTrue(config.contains("coreprotect:"));
        assertTrue(config.contains("enabled: false"));
        assertTrue(config.contains("user: \"#aegisguard\""));

        String aegis = Files.readString(Path.of("src/main/java/com/aegisguard/AegisGuard.java"));
        assertTrue(aegis.contains("Class.forName(\"com.aegisguard.hooks.CoreProtectHook\")"));
        assertTrue(aegis.contains("hooks.coreprotect.enabled"));
        assertFalse(aegis.contains("import net.coreprotect"));

        String migration = Files.readString(Path.of("src/main/java/com/aegisguard/migration/MigrationManager.java"));
        assertTrue(migration.contains("PLOTSQUARED"));
        assertTrue(migration.contains("loadPlotSquaredClaims"));

        String wiki = Files.readString(Path.of("../wiki/Integrations-and-Compatibility.md"));
        assertTrue(wiki.contains("CoreProtect"));
        assertTrue(wiki.contains("PlotSquared"));
        assertTrue(wiki.contains("mcMMO"));
        assertTrue(wiki.contains("import-only"));

        for (String language : List.of(
                "modern_english", "old_english", "spanish_mx", "spanish_ar",
                "portuguese_br", "french_fr", "italian_it", "german_de", "polish_pl")) {
            String guis = Files.readString(Path.of("src/main/resources/lang/" + language + "/guis.yml"));
            String system = Files.readString(Path.of("src/main/resources/lang/" + language + "/system.yml"));
            assertTrue(guis.contains("migration_source_plotsquared_name:"), language);
            assertTrue(system.contains("log_coreprotect_hooked:"), language);
            assertTrue(system.contains("{USER}"), language);
            assertTrue(system.contains("log_coreprotect_hook_failed:"), language);
            assertTrue(system.contains("{ERROR}"), language);
        }
    }
}
