package com.aegisguard;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Self-backup create must not take Vault funds for a snapshot that never landed,
 * must refuse a second create while one is running, and must not treat a typo
 * as a paid create. Tab-complete has to offer the subcommands and the ids the
 * list already prints for the plot the player is standing on.
 */
class SelfBackupChargeContractTest {

    private static final Path ROOT = Path.of("src/main");
    private static final List<String> LANGUAGES = List.of(
            "modern_english", "old_english", "spanish_mx", "spanish_ar",
            "portuguese_br", "french_fr", "italian_it", "german_de", "polish_pl");
    private static final List<String> KEYS = List.of("backup_in_progress", "backup_usage");

    private static String read(String relative) throws Exception {
        return Files.readString(ROOT.resolve(relative));
    }

    private static String method(String source, String signature, String nextSignature) {
        int start = source.indexOf(signature);
        int end = source.indexOf(nextSignature, start + signature.length());
        assertTrue(start >= 0 && end > start, signature);
        return source.substring(start, end);
    }

    @Test
    void chargeHappensOnlyAfterADurableSnapshot() throws Exception {
        String commands = read("java/com/aegisguard/commands/BackupCommands.java");
        String create = method(commands,
                "private void create(Player p, Plot plot, String rawLabel)",
                "private void settleCreate");
        String finish = method(commands,
                "private void finishCreate",
                "private boolean holdCreate");

        assertTrue(create.contains("vault().has("),
                "refuse to start a snapshot the player cannot pay for");
        assertFalse(create.contains("vault().charge"),
                "create must not withdraw before the snapshot future is running");
        assertTrue(create.indexOf("holdCreate(") < create.indexOf("createSnapshotDurableAsync"),
                "the in-flight guard is taken before the snapshot starts");
        assertFalse(commands.substring(0, commands.indexOf("createSnapshotDurableAsync"))
                        .contains("vault().charge"),
                "nothing earlier in the file may charge for a self-backup");

        assertTrue(finish.indexOf("\"backup_failed\"") < finish.indexOf("vault().charge"),
                "a failed snapshot returns before any withdraw");
        assertTrue(finish.indexOf("vault().charge") < finish.indexOf("deleteSnapshot"),
                "an unpaid snapshot is deleted instead of kept for free");
        assertTrue(finish.indexOf("deleteSnapshot") < finish.indexOf("lastBackupAt.mark"),
                "cooldown starts only after the charge succeeds");
        assertTrue(finish.contains("releaseCreate"),
                "the in-flight guard is cleared on the success and failure paths");
    }

    @Test
    void overlappingCreatesAreRejectedAndSettlementIsFoliaSafe() throws Exception {
        String commands = read("java/com/aegisguard/commands/BackupCommands.java");
        String hold = method(commands, "private boolean holdCreate", "private void releaseCreate");
        String settle = method(commands, "private void settleCreate", "private void finishCreate");

        assertTrue(hold.indexOf("playersCreating.add") < hold.indexOf("plotsCreating.add"),
                "a second create from the same player or the same plot is rejected");
        assertTrue(hold.contains("\"backup_in_progress\""));
        assertTrue(commands.contains("playersCreating.remove"));
        assertTrue(commands.contains("plotsCreating.remove"));

        assertTrue(settle.contains("plugin.scheduler()"),
                "settlement goes through AegisScheduler");
        assertTrue(settle.contains("runEntity("),
                "settlement runs on the player region through AegisScheduler");
        assertTrue(settle.contains("runGlobal("),
                "a player who already left is settled on the global region, not the retired entity");
        assertTrue(settle.contains("compareAndSet(false, true)"),
                "a rejected dispatch and the retired callback must not charge twice");
    }

    @Test
    void unknownSubcommandShowsUsageInsteadOfCreating() throws Exception {
        String commands = read("java/com/aegisguard/commands/BackupCommands.java");
        assertTrue(commands.contains("default -> sendKey(p, \"backup_usage\""));
        assertFalse(Pattern.compile("default\\s*->\\s*create").matcher(commands).find(),
                "a mistyped subcommand must not start a paid snapshot");
        assertTrue(commands.contains("case \"\" ->"),
                "bare /ag backup still opens the GUI, or creates when no GUI is installed");
    }

    @Test
    void tabCompleteCoversSubcommandsAndThePlayersRestorePoints() throws Exception {
        String commands = read("java/com/aegisguard/commands/BackupCommands.java");
        String aegis = read("java/com/aegisguard/commands/AegisCommand.java");
        assertTrue(aegis.contains("backups.complete(sender, args)"),
                "/ag backup must have its own second-argument completion");
        assertTrue(commands.contains("List.of(\"create\", \"list\", \"restore\")"));
        assertTrue(commands.contains("isOwner(player.getUniqueId())"),
                "restore-point suggestions stay on a plot this player can manage");
        assertTrue(commands.contains("getSnapshotsForPlot(plot.getPlotId())"));
        assertTrue(commands.contains("substring(0, 8)"),
                "suggestions use the same 8-character ids the list prints");
        String complete = method(commands, "List<String> complete(", "private void create(Player p, Plot plot)");
        assertTrue(complete.contains("isRestoreVerb"),
                "ids are suggested for restore, not for a free-text create label");
    }

    @Test
    @SuppressWarnings("unchecked")
    void newStringsExistInEveryLanguagePack() throws Exception {
        Yaml yaml = new Yaml();
        Map<String, Object> english;
        try (var in = Files.newInputStream(ROOT.resolve("resources/lang/modern_english/system.yml"))) {
            english = yaml.load(in);
        }
        for (String language : LANGUAGES) {
            Map<String, Object> pack;
            Map<String, Object> codex;
            try (var in = Files.newInputStream(ROOT.resolve("resources/lang/" + language + "/system.yml"))) {
                pack = yaml.load(in);
            }
            try (var in = Files.newInputStream(ROOT.resolve("resources/codex/" + language + ".yml"))) {
                codex = yaml.load(in);
            }
            for (String key : KEYS) {
                assertTrue(pack.containsKey(key), language + " lang missing " + key);
                assertFalse(String.valueOf(pack.get(key)).isBlank(), language + " blank " + key);
                assertEquals(String.valueOf(pack.get(key)), String.valueOf(codex.get(key)),
                        "codex/" + language + " " + key + " must match the language pack");
                assertEquals(placeholders(english.get(key)), placeholders(pack.get(key)),
                        language + " " + key + " placeholder mismatch");
            }
            if (!"modern_english".equals(language)) {
                assertFalse(String.valueOf(english.get("backup_in_progress"))
                                .equals(String.valueOf(pack.get("backup_in_progress"))),
                        language + " backup_in_progress is still the English string");
            }
        }
    }

    private static java.util.Set<String> placeholders(Object value) {
        java.util.Set<String> found = new java.util.HashSet<>();
        var matcher = java.util.regex.Pattern.compile("\\{[A-Z0-9_]+}").matcher(String.valueOf(value));
        while (matcher.find()) found.add(matcher.group());
        return found;
    }
}
