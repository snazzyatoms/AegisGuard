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

    private static Map<String, Object> englishKeys() throws Exception {
        Path lang = ROOT.resolve("resources/lang/modern_english");
        Map<String, Object> keys = new java.util.TreeMap<>();
        Yaml yaml = new Yaml();
        for (String file : new String[] { "system.yml", "guis.yml" }) {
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
}
