package com.aegisguard;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the party-map id leak fix: one reusable persistent id per player,
 * one shared renderer, and the new failure string in every pack and Codex.
 */
class PartyMapReuseContractTest {

    private static final Path ROOT = Path.of("src/main/java/com/aegisguard");
    private static final Path LANG = Path.of("src/main/resources/lang");
    private static final Path CODEX = Path.of("src/main/resources/codex");
    private static final List<String> LANGUAGES = List.of(
            "modern_english", "old_english", "spanish_mx", "spanish_ar",
            "portuguese_br", "french_fr", "italian_it", "german_de", "polish_pl");

    @Test
    void commandsDoNotAllocateAMapPerUse() throws Exception {
        String commands = Files.readString(ROOT.resolve("groups/PartyCommands.java"));
        String service = Files.readString(ROOT.resolve("groups/PartyMapService.java"));
        assertFalse(commands.contains("Bukkit.createMap"),
                "the command must not allocate a persistent map id");
        assertFalse(commands.contains("new PartyMapRenderer"),
                "the command must not construct a renderer per hand-out");
        assertEquals(1, count(service, "Bukkit.createMap"),
                "a new id is allocated in exactly one place");
        int reuse = service.indexOf("PartyMapLedger.reuse(stored, existing != null)");
        int create = service.indexOf("Bukkit.createMap");
        assertTrue(reuse >= 0 && create > reuse,
                "createMap runs only after reuse declines the stored id");
        assertTrue(service.contains("runEntity("),
                "inventory and map registry stay on the player entity thread");
        assertFalse(service.contains("Bukkit.getScheduler"),
                "Folia scheduling goes through AegisScheduler");
        assertTrue(service.contains("setCenterX"), "reuse recenters the same view");
        assertTrue(service.contains("dropItemNaturally"), "a full inventory still drops the map");
        assertTrue(service.contains("strip(player, mapId, false)"),
                "hand-out removes every tagged party map before giving one");
        assertTrue(service.contains("strip(player, stored, true)"),
                "join keeps one current party map and drops stale copies");
        assertTrue(service.contains("\"party_map\""), "items are tagged so leftovers can be found");
        assertTrue(service.contains("\"party_map_id\""), "the reusable id is stored on the player");
    }

    @Test
    void oneRendererIsClosedAndCooldownsAreDropped() throws Exception {
        String service = Files.readString(ROOT.resolve("groups/PartyMapService.java"));
        String renderer = Files.readString(ROOT.resolve("groups/PartyMapRenderer.java"));
        String plugin = Files.readString(ROOT.resolve("AegisGuard.java"));
        assertEquals(1, count(service, "new PartyMapRenderer"));
        assertEquals(1, count(renderer, "HttpClient.newBuilder"));
        assertTrue(renderer.contains("super(true)"),
                "cursors depend on the viewer, so the renderer is contextual");
        assertTrue(renderer.contains("shutdownNow()"),
                "disable must release the HTTP client's executor");
        assertTrue(renderer.contains("awaitTermination"),
                "disable waits briefly instead of HttpClient.close()'s day-long wait");
        assertTrue(service.contains("renderer.close()"));
        assertTrue(service.contains("lastMapAt.remove"), "quit drops the hand-out cooldown");
        assertTrue(service.contains("lastMapAt.clear()"), "disable drops every hand-out cooldown");
        assertTrue(service.contains("removeRenderer"), "disable detaches the shared renderer");
        assertTrue(plugin.contains("partyMapService.shutdown()"));
        assertTrue(renderer.contains("runAsync("));
        assertFalse(renderer.contains("getPlayerProfile()"));
    }

    @Test
    void failureStringIsInEveryPackAndCodexWithRealTranslations() throws Exception {
        String english = stringValue(load(LANG.resolve("modern_english/system.yml")).get("party_map_failed"));
        assertFalse(english.isBlank());
        String commands = Files.readString(ROOT.resolve("groups/PartyCommands.java"));
        assertTrue(commands.contains("\"party_map_failed\""),
                "the failure chat goes through the language key");
        assertTrue(commands.contains(english),
                "the sendKey fallback must match the modern English pack");
        for (String language : LANGUAGES) {
            String lang = stringValue(load(LANG.resolve(language + "/system.yml")).get("party_map_failed"));
            String codex = stringValue(load(CODEX.resolve(language + ".yml")).get("party_map_failed"));
            assertFalse(lang.isBlank(), language + " lang party_map_failed is blank");
            assertEquals(lang, codex, language + " Codex must match the language pack");
            assertFalse(lang.contains("{"), language + " party_map_failed has no placeholders");
            if (!language.equals("modern_english")) {
                assertFalse(lang.equals(english), language + " party_map_failed is an English copy");
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> load(Path file) throws Exception {
        Object loaded = new Yaml().load(Files.readString(file));
        return (Map<String, Object>) loaded;
    }

    private static String stringValue(Object value) {
        assertTrue(value instanceof String, "party_map_failed must be a string, got " + value);
        return (String) value;
    }

    private static int count(String source, String needle) {
        int found = 0;
        int from = 0;
        while (from >= 0) {
            from = source.indexOf(needle, from);
            if (from < 0) break;
            found++;
            from += needle.length();
        }
        return found;
    }
}
