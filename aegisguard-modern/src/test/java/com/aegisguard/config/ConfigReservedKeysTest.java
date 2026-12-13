package com.aegisguard.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #188 — keys marked {@code Reserved} in {@code config.yml} must stay unread.
 * Wiring one back up is a real change: remove the Reserved marker in the same
 * commit and this guard stays quiet.
 */
class ConfigReservedKeysTest {

    private static final Path SRC = Path.of("src/main/java");

    private static final List<String> RESERVED_KEYS = List.of(
            "economy.vault.fallback_to_blocks",
            "currencies.claiming",
            "currencies.resizing",
            "currencies.flight",
            "currencies.teleport",
            "succession.auto_lock_co_owners",
            "claims.preview_seconds",
            "lockdown.soft_restricted_permissions",
            "expansions.audit.include_in_admin_gui_history",
            "protections.entities_protection",
            "snapshots.admin_gui",
            "snapshots.logging",
            "arena.allow_late_join",
            "arena.party.default_min_players",
            "arena.party.leadership_reserve_during_grace",
            "arena.party.leadership_transfer_after_grace",
            "arena.totem.default_policy",
            "arena.scaling.lock_at_run_start",
            "arena.scaling.dynamic_mid_run",
            "arena.rewards.mvp_model",
            "arena.rewards.presence_min_ratio",
            "arena.persistence.archive_closed_runs_after_days",
            "arena.inventory.default_policy_pve",
            "arena.inventory.allow_drop_on_death",
            "arena.limits.max_projectiles_per_run",
            "arena.limits.max_boss_minions_per_run",
            "arena.limits.max_loaded_chunks_per_run",
            "arena.limits.cleanup_timeout_ticks",
            "arena.mythicmobs");

    @Test
    void reservedKeysAreNotReadFromConfig() throws IOException {
        try (Stream<Path> files = Files.walk(SRC)) {
            List<String> violations = files
                    .filter(p -> p.toString().endsWith(".java"))
                    .flatMap(p -> {
                        try {
                            String src = Files.readString(p);
                            return RESERVED_KEYS.stream()
                                    .filter(k -> src.contains('"' + k))
                                    .map(k -> p.getFileName() + " reads reserved key " + k);
                        } catch (IOException e) {
                            return Stream.of(p + " unreadable: " + e);
                        }
                    })
                    .toList();
            assertTrue(violations.isEmpty(),
                    "reserved config keys are being read — un-reserve them in config.yml in the same commit: " + violations);
        }
    }
}
