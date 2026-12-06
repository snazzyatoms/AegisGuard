package com.aegisguard;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every localization key the 1.4.5 code references must exist in the English
 * pack — {@code sendKey} fallbacks silently papered over missing keys, which is
 * how the party and backup strings shipped untranslated.
 */
class LanguageKeyCoverageTest {

    private static final Path ROOT = Path.of("src/main");
    private static final Pattern SEND_KEY = Pattern.compile("sendKey\\([^,]+,\\s*\"([a-z0-9_]+)\"");
    private static final Pattern TR_KEY = Pattern.compile("(?:tr|trList)\\([^,]+,\\s*\"([a-z0-9_]+)\"");

    // Global sweep (issue #162): first string literal inside every localization
    // call shape — bare helpers plus receiver-scoped msg()/console()/codex() calls.
    private static final Pattern LANG_CALL = Pattern.compile(
            "(?:sendKey|send|trList|tl|tr|title|translate|trOr|sendRaw"
            + "|msg\\(\\)\\.(?:send|get|getList)"
            + "|console\\(\\)\\.(?:warning|info|severe|plain)"
            + "|codex\\(\\)\\.(?:tr|trList|title)"
            + ")\\s*\\([^;]{0,200}?\"([a-z][a-z0-9_]{4,})\"(?!\\s*\\+)");
    // broadcast(..., "key", "fallback") carries the key as second-to-last literal.
    private static final Pattern BROADCAST_KEY = Pattern.compile(
            "broadcast\\s*\\([^;]*?\"([a-z][a-z0-9_]{4,})\"\\s*,\\s*\"[^\"]*\"\\s*\\)");
    private static final Pattern KEYISH = Pattern.compile("[a-z][a-z0-9_]+");

    private static Map<String, Object> englishKeys() throws Exception {
        Path lang = ROOT.resolve("resources/lang/modern_english");
        Map<String, Object> keys = new java.util.TreeMap<>();
        Yaml yaml = new Yaml();
        for (String file : new String[] { "system.yml", "guis.yml", "upgrades.yml", "expansions.yml" }) {
            Map<String, Object> loaded = yaml.load(Files.readString(lang.resolve(file)));
            loaded.forEach((k, v) -> keys.put(file + ":" + k, v));
        }
        return keys;
    }

    private static TreeSet<String> referencedKeys(String source, Pattern pattern) {
        TreeSet<String> keys = new TreeSet<>();
        Matcher matcher = pattern.matcher(source);
        while (matcher.find()) keys.add(matcher.group(1));
        return keys;
    }

    @Test
    void everyBackupCommandKeyExistsInEnglish() throws Exception {
        String source = Files.readString(ROOT.resolve(
                "java/com/aegisguard/commands/BackupCommands.java"));
        Map<String, Object> keys = englishKeys();
        TreeSet<String> missing = new TreeSet<>();
        for (String key : referencedKeys(source, SEND_KEY)) {
            if (!keys.containsKey("system.yml:" + key)) missing.add("system:" + key);
        }
        assertTrue(missing.isEmpty(), "missing English keys: " + missing);
    }

    @Test
    void everyPartyCommandKeyExistsInEnglish() throws Exception {
        String source = Files.readString(ROOT.resolve(
                "java/com/aegisguard/groups/PartyCommands.java"));
        Map<String, Object> keys = englishKeys();
        TreeSet<String> missing = new TreeSet<>();
        for (String key : referencedKeys(source, SEND_KEY)) {
            if (!keys.containsKey("system.yml:" + key)) missing.add("system:" + key);
        }
        assertTrue(missing.isEmpty(), "missing English keys: " + missing);
    }

    @Test
    void everyBackupGuiKeyExistsInEnglish() throws Exception {
        String source = Files.readString(ROOT.resolve(
                "java/com/aegisguard/snapshots/BackupGUI.java"));
        Map<String, Object> keys = englishKeys();
        TreeSet<String> missing = new TreeSet<>();
        for (String key : referencedKeys(source, TR_KEY)) {
            boolean found = keys.containsKey("guis.yml:" + key)
                    || keys.containsKey("system.yml:" + key);
            if (!found) missing.add(key);
        }
        assertTrue(missing.isEmpty(), "missing English keys: " + missing);
    }

    @Test
    void everyPartyServiceKeyExistsInEnglish() throws Exception {
        for (String file : new String[] {
                "groups/PartyService.java", "groups/PartySidebarService.java" }) {
            String source = Files.readString(ROOT.resolve("java/com/aegisguard/" + file));
            Map<String, Object> keys = englishKeys();
            TreeSet<String> missing = new TreeSet<>();
            for (String key : referencedKeys(source, TR_KEY)) {
                boolean found = keys.containsKey("guis.yml:" + key)
                        || keys.containsKey("system.yml:" + key);
                if (!found) missing.add(file + ":" + key);
            }
            assertTrue(missing.isEmpty(), file + " missing English keys: " + missing);
        }
    }

    /**
     * Issue #162: every lang key referenced anywhere under src/main/java must
     * exist in the English bundles — the per-file tests above only caught keys
     * in a handful of classes, letting whole GUI/command families ship
     * English-only fallbacks (or {@code &c[Missing: key]} for msg().get).
     */
    @Test
    void everyReferencedLangKeyExistsInEnglish() throws Exception {
        Map<String, Object> keys = englishKeys();
        Map<String, String> missing = new java.util.TreeMap<>();
        Path javaRoot = ROOT.resolve("java");
        try (var paths = Files.walk(javaRoot)) {
            for (Path file : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file);
                String rel = javaRoot.relativize(file).toString();
                for (Pattern pattern : new Pattern[] { LANG_CALL, BROADCAST_KEY }) {
                    for (String key : referencedKeys(source, pattern)) {
                        if (key.endsWith("_") || !KEYISH.matcher(key).matches()) continue;
                        boolean found = keys.containsKey("guis.yml:" + key)
                                || keys.containsKey("system.yml:" + key)
                                || keys.containsKey("upgrades.yml:" + key)
                                || keys.containsKey("expansions.yml:" + key);
                        if (!found) missing.put(key, rel);
                    }
                }
            }
        }
        assertTrue(missing.isEmpty(), "referenced lang keys missing from English bundles: " + missing);
    }
}
