package com.aegisguard.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Lint guard (#129): once a key gains a {@link ConfigKeys} constant and an
 * {@link AGConfig} accessor, no other production file may contain a raw read of
 * that key path — a second literal is a second default waiting to disagree.
 */
class ConfigFallbackAuditTest {

    private static final Path SRC = Path.of("src/main/java");
    private static final List<String> ALLOWED = List.of(
            "AGConfig.java", "ConfigKeys.java");

    private static final List<String> MIGRATED_KEYS = List.of(
            ConfigKeys.FIRST_CLAIM_MAX_AREA,
            ConfigKeys.STARTING_BLOCKS,
            ConfigKeys.MOB_BARRIER_ENABLED,
            ConfigKeys.EXPANSION_MAX_RADIUS_GLOBAL,
            ConfigKeys.CLAIMS_MERGING_COST);

    @Test
    void noRawReadsOfMigratedKeysOutsideConfigPackage() throws IOException {
        try (Stream<Path> files = Files.walk(SRC)) {
            List<String> violations = files
                    .filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> ALLOWED.stream().noneMatch(a -> p.endsWith(a)))
                    .flatMap(p -> {
                        try {
                            String src = Files.readString(p);
                            return MIGRATED_KEYS.stream()
                                    .filter(src::contains)
                                    .map(k -> p.getFileName() + " reads " + k);
                        } catch (IOException e) {
                            return Stream.of(p + " unreadable: " + e);
                        }
                    })
                    .toList();
            assertTrue(violations.isEmpty(),
                    "raw reads of migrated config keys remain: " + violations);
        }
    }

    @Test
    void configKeysDefinesCanonicalDefaults() {
        assertTrue(ConfigKeys.FIRST_CLAIM_MAX_AREA_DEFAULT > 0);
        assertTrue(ConfigKeys.STARTING_BLOCKS_DEFAULT > 0);
        assertTrue(ConfigKeys.EXPANSION_MAX_RADIUS_GLOBAL_DEFAULT > 0);
        if (ConfigKeys.FIRST_CLAIM_MAX_AREA.contains("starter_amount")
                || ConfigKeys.STARTING_BLOCKS.contains("first_claim_limit")) {
            fail("ConfigKeys constants point at the wrong paths");
        }
    }
}
