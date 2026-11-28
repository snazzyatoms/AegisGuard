package com.aegisguard;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Staff-mode restore requests are a real queue: the shared self-restore service
 * reads restore_mode, approvals stay on the safe scope, and the fee is charged
 * only after a successful restore.
 */
class StaffRestoreQueueContractTest {

    private static final Path ROOT = Path.of("src/main");
    private static final Pattern SEND_KEY = Pattern.compile("sendKey\\([^,]+,\\s*\"([a-z0-9_]+)\"");
    private static final Pattern TR_KEY = Pattern.compile("\\.(?:tr|trList|title)\\(\\s*[^,]+,\\s*\"([a-z0-9_]+)\"");

    @Test
    void staffModeIsGatedInsideSelfRestoreService() throws Exception {
        String service = read("java/com/aegisguard/snapshots/SelfRestoreService.java");
        String commands = read("java/com/aegisguard/commands/BackupCommands.java");
        String gui = read("java/com/aegisguard/snapshots/BackupGUI.java");
        assertTrue(service.contains("self_backup.restore_mode"));
        assertTrue(service.contains("if (staffMode())"),
                "a direct run() must refuse while restore_mode is staff");
        assertTrue(service.contains("runApproved"));
        assertTrue(service.contains("RestoreScope.selfService("));
        assertTrue(commands.contains("selfRestore().attempt("));
        assertTrue(gui.contains("selfRestore().attempt("));
        assertFalse(commands.contains("RestoreScope.FULL_DATA"));
        assertFalse(gui.contains("RestoreScope.FULL_DATA"));
        assertFalse(service.contains("Bukkit.getScheduler"));
    }

    @Test
    void approvedRestoresChargeOnSuccessAndRefundWithDeposit() throws Exception {
        String service = read("java/com/aegisguard/snapshots/RestoreRequestService.java");
        int success = service.indexOf("result.dataRestored()");
        int charge = service.indexOf(".charge(");
        int refund = service.indexOf(".deposit(");
        assertTrue(success > 0 && charge > success,
                "the request fee is withdrawn only after dataRestored()");
        assertTrue(refund > 0, "a recorded fee is returned with VaultHook.deposit");
        assertTrue(service.contains("self_backup.staff_requests.cost"));
        assertTrue(service.contains("self_backup.request_expiry_hours"));
        assertTrue(service.contains("AuditCategory.RESTORE_REQUEST"));
        assertFalse(service.contains("Bukkit.getScheduler"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void configPermissionsAndRecoveryMenuShipTheQueue() throws Exception {
        Map<String, Object> config;
        try (var in = Files.newInputStream(ROOT.resolve("resources/config.yml"))) {
            config = new Yaml().load(in);
        }
        Map<String, Object> selfBackup = (Map<String, Object>) config.get("self_backup");
        assertEquals(72, ((Number) selfBackup.get("request_expiry_hours")).intValue());
        Map<String, Object> staff = (Map<String, Object>) selfBackup.get("staff_requests");
        assertEquals(0, ((Number) staff.get("cost")).intValue());
        assertEquals(Boolean.TRUE, staff.get("notify_staff"));
        assertEquals(5, ((Number) staff.get("sweep_minutes")).intValue());

        Map<String, Object> plugin;
        try (var in = Files.newInputStream(ROOT.resolve("resources/plugin.yml"))) {
            plugin = new Yaml().load(in);
        }
        Map<String, Object> permissions = (Map<String, Object>) plugin.get("permissions");
        assertTrue(permissions.containsKey("aegis.admin.restorequeue"));

        String admin = read("java/com/aegisguard/gui/AdminGUI.java");
        int recovery = admin.indexOf("case RECOVERY -> {");
        int content = admin.indexOf("default ->", recovery);
        String recoveryBlock = admin.substring(recovery, content);
        assertTrue(recoveryBlock.contains("addRestoreQueueItem"));
        assertTrue(admin.contains("\"open_restore_queue\""));
        assertTrue(admin.contains("SLOT_TOOL_RESTORE_QUEUE = 27"));

        String command = read("java/com/aegisguard/admin/AdminCommand.java");
        assertTrue(command.contains("\"restores\""));
        assertTrue(command.contains("handleRestores"));

        String pluginMain = read("java/com/aegisguard/AegisGuard.java");
        assertTrue(pluginMain.contains("startRestoreRequestSweep"));
        assertTrue(pluginMain.contains("runGlobalRepeating"));
        assertTrue(pluginMain.contains("restore-requests.yml") || read(
                "java/com/aegisguard/snapshots/RestoreRequestService.java").contains("restore-requests.yml"));
    }

    @Test
    void newRestoreQueueKeysExistInEnglish() throws Exception {
        StringBuilder source = new StringBuilder();
        for (String relative : new String[] {
                "java/com/aegisguard/snapshots/SelfRestoreService.java",
                "java/com/aegisguard/snapshots/RestoreRequestService.java",
                "java/com/aegisguard/snapshots/RestoreRequestAdminGUI.java",
                "java/com/aegisguard/snapshots/BackupGUI.java",
                "java/com/aegisguard/commands/BackupCommands.java",
                "java/com/aegisguard/admin/AdminCommand.java",
                "java/com/aegisguard/gui/AdminGUI.java"
        }) {
            source.append(read(relative)).append('\n');
        }
        Map<String, Object> keys = englishKeys();
        TreeSet<String> missing = new TreeSet<>();
        collect(source.toString(), SEND_KEY, keys, missing);
        collect(source.toString(), TR_KEY, keys, missing);
        assertTrue(missing.isEmpty(), "missing English keys: " + missing);
    }

    private static void collect(String source, Pattern pattern, Map<String, Object> keys, TreeSet<String> missing) {
        Matcher matcher = pattern.matcher(source);
        while (matcher.find()) {
            String key = matcher.group(1);
            if (!key.startsWith("backup_") && !key.startsWith("restore_")
                    && !key.startsWith("admin_restore") && !key.equals("admin_help_restores")
                    && !key.equals("button_admin_restore_queue")) {
                continue;
            }
            boolean found = keys.containsKey("system.yml:" + key) || keys.containsKey("guis.yml:" + key);
            if (!found) missing.add(key);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> englishKeys() throws Exception {
        Path lang = ROOT.resolve("resources/lang/modern_english");
        Map<String, Object> keys = new java.util.TreeMap<>();
        Yaml yaml = new Yaml();
        for (String file : new String[] {"system.yml", "guis.yml"}) {
            Map<String, Object> loaded = yaml.load(Files.readString(lang.resolve(file)));
            loaded.forEach((k, v) -> keys.put(file + ":" + k, v));
        }
        return keys;
    }

    private static String read(String relative) throws Exception {
        return Files.readString(ROOT.resolve(relative));
    }
}
