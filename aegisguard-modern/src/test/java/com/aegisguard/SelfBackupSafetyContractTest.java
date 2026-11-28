package com.aegisguard;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the self-restore safety contract: owner-initiated restores can never roll
 * back money, land bounds, sale/rent/auction state, renter data, or saved chest
 * contents — the exact vectors that made player restores a dupe exploit.
 */
class SelfBackupSafetyContractTest {

    private static final Path ROOT = Path.of("src/main");

    private static String read(String relative) throws Exception {
        return Files.readString(ROOT.resolve(relative));
    }

    @Test
    void bothSelfRestoreEntriesRouteThroughTheSharedService() throws Exception {
        String commands = read("java/com/aegisguard/commands/BackupCommands.java");
        String gui = read("java/com/aegisguard/snapshots/BackupGUI.java");
        String service = read("java/com/aegisguard/snapshots/SelfRestoreService.java");
        assertTrue(commands.contains("selfRestore().attempt("));
        assertTrue(gui.contains("selfRestore().attempt("));
        assertTrue(service.contains("RestoreScope.selfService("),
                "the shared service is the only place self-restore scopes are chosen");
        assertTrue(service.contains("self_backup.restore_mode"),
                "staff-mode gating is read on the shared service, not only at the menus");
        assertTrue(service.contains("runApproved"),
                "approved staff requests must reuse the safe self-restore execution");
        // Neither entry point may ask for full data restores on its own.
        assertFalse(commands.contains("RestoreScope.FULL_DATA"));
        assertFalse(gui.contains("RestoreScope.FULL_DATA"));
    }

    @Test
    void normalizeIsTheChokepointThatStripsDangerousScopes() throws Exception {
        String scope = read("java/com/aegisguard/snapshots/RestoreScope.java");
        assertTrue(scope.contains("SELF_SERVICE_FORBIDDEN"));
        assertTrue(scope.contains("scopes.removeAll(SELF_SERVICE_FORBIDDEN)"));
        String state = read("java/com/aegisguard/snapshots/PlotSnapshotState.java");
        String manager = read("java/com/aegisguard/snapshots/SnapshotManager.java");
        assertTrue(state.contains("RestoreScope.normalize("));
        assertTrue(manager.contains("RestoreScope.normalize("),
                "every restore path must normalize scopes before applying them");
        // Presentation restores keep only cosmetic fields and guard the saved spawn.
        assertTrue(state.contains("else if (scopes.contains(RestoreScope.PRESENTATION)) restorePresentation"),
                "presentation is the else-if of settings — never additive with it");
        assertTrue(state.contains("spawnInsideBounds(plot, spawn)"));
    }

    @Test
    void selfServiceBuildRestoresKeepLiveContainers() throws Exception {
        String manager = read("java/com/aegisguard/snapshots/SnapshotManager.java");
        assertTrue(manager.contains("BuildBackupService.ContainerPolicy.KEEP_LIVE"),
                "self-service restores must keep live chest contents");
        assertTrue(manager.contains("isSelfService(operation.scopes())"),
                "the container policy is chosen from the normalized scope set");
        String we = read("java/com/aegisguard/snapshots/PlotBuildBackup.java");
        assertTrue(we.contains("maskSource(new SkipContainersMask(clipboard))"),
                "the WorldEdit path masks saved containers out of the paste");
        assertTrue(we.contains("ContainerBlocks.returnLive(displaced)"),
                "displaced live containers get their contents back");
    }

    @Test
    @SuppressWarnings("unchecked")
    void restoreCooldownShipsAtTenMinutes() throws Exception {
        Map<String, Object> config;
        try (var in = Files.newInputStream(ROOT.resolve("resources/config.yml"))) {
            config = new Yaml().load(in);
        }
        Map<String, Object> selfBackup = (Map<String, Object>) config.get("self_backup");
        assertEquals(10, ((Number) selfBackup.get("restore_cooldown_minutes")).intValue());
        assertEquals(30, ((Number) selfBackup.get("cooldown_minutes")).intValue(),
                "the backup-creation cooldown stays 30 minutes");
        String service = read("java/com/aegisguard/snapshots/SelfRestoreService.java");
        assertTrue(service.contains("self_backup.restore_cooldown_minutes"));
        assertTrue(service.contains("result.dataRestored()"),
                "the cooldown stamps on a successful restore, not on the attempt");
    }

    @Test
    void selfBackupDisclaimerIsKeyedNotUnkeyedText() throws Exception {
        String gui = read("java/com/aegisguard/snapshots/BackupGUI.java");
        // The disclaimer and per-item risk text must flow through keyed lookups —
        // sendKey/tr fallbacks stay inline by design, so keys are what we pin.
        for (String key : new String[] {
                "backup_warning_name", "backup_risk_lore", "backup_item_lore_armed" }) {
            assertTrue(gui.contains("\"" + key + "\""), key + " must be looked up, not hardcoded");
        }
        String english = read("resources/lang/modern_english/guis.yml")
                + read("resources/lang/modern_english/system.yml");
        for (String key : new String[] {
                "backup_warning_name", "backup_risk_lore", "backup_item_lore_armed",
                "backup_restore_cooldown", "backup_restore_confirm" }) {
            assertTrue(english.contains(key + ":"), key + " must exist in the English pack");
        }
    }
}
