package com.aegisguard.util;

import com.aegisguard.AegisGuard;
import com.aegisguard.testkit.TestPlayers;
import com.aegisguard.testkit.TestPlugin;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #230 — player-authored text: § stripped, colour/format codes gated by
 * aegis.text.color / aegis.text.format, caps count visible characters, and
 * single-pass substitution never re-expands injected tokens.
 */
class Issue230PlayerTextTest {

    private final AegisGuard plugin = TestPlugin.create(java.nio.file.Path.of("target", "issue230"));
    private final PlayerText text = new PlayerText(plugin);

    @Test
    void sectionSignIsAlwaysStrippedFromInput() {
        Player p = TestPlayers.player("a", "aegis.text.color", "aegis.text.format");
        PlayerText.Result r = text.sanitize(p, "hi §4there", 0, PlayerText.Policy.FIELD);
        assertFalse(r.text().contains("§4"));
        assertTrue(r.text().contains("hi "));
        assertFalse(r.overLimit());
    }

    @Test
    void formatCodesAreRemovedWithoutPermission() {
        Player p = TestPlayers.player("a", "aegis.text.color");
        PlayerText.Result r = text.sanitize(p, "&kSECRET &lname", 0, PlayerText.Policy.FIELD);
        assertEquals("SECRET name", org.bukkit.ChatColor.stripColor(r.text()));
        assertFalse(r.text().contains("§k"));
        assertFalse(r.text().contains("§l"));
    }

    @Test
    void formatCodesSurviveWithPermission() {
        Player p = TestPlayers.player("a", "aegis.text.color", "aegis.text.format");
        PlayerText.Result r = text.sanitize(p, "&lBold", 0, PlayerText.Policy.FIELD);
        assertTrue(r.text().contains("§l"));
    }

    @Test
    void colourCodesAreRemovedWithoutPermission() {
        Player p = TestPlayers.player("a");
        PlayerText.Result r = text.sanitize(p, "&cRed &9Blue", 0, PlayerText.Policy.FIELD);
        assertEquals("Red Blue", org.bukkit.ChatColor.stripColor(r.text()));
        assertFalse(r.text().contains("§c"));
        assertFalse(r.text().contains("§9"));
    }

    @Test
    void capCountsVisibleCharactersNotCodeMarkers() {
        Player p = TestPlayers.player("a", "aegis.text.color", "aegis.text.format");
        // "&l&4name" = 4 visible chars; codes must not count toward the cap.
        PlayerText.Result under = text.sanitize(p, "&l&4name", 4, PlayerText.Policy.FIELD);
        assertFalse(under.overLimit());
        assertEquals("name", org.bukkit.ChatColor.stripColor(under.text()));

        PlayerText.Result over = text.sanitize(p, "abcde", 4, PlayerText.Policy.FIELD);
        assertTrue(over.overLimit());
        assertEquals("abcd", org.bukkit.ChatColor.stripColor(over.text()));
    }

    @Test
    void truncationKeepsFreeCodeSequences() {
        Player p = TestPlayers.player("a", "aegis.text.color");
        PlayerText.Result r = text.sanitize(p, "&cabcdef", 3, PlayerText.Policy.FIELD);
        assertTrue(r.overLimit());
        assertEquals("abc", org.bukkit.ChatColor.stripColor(r.text()));
        assertTrue(r.text().contains("§c"));
    }

    @Test
    void chatPolicyHonoursTheConfigGate() {
        Player p = TestPlayers.player("a");
        // Gate on (default): no perms → codes stripped.
        PlayerText.Result gated = text.sanitize(p, "&chello", 0, PlayerText.Policy.CHAT);
        assertFalse(gated.text().contains("§c"));
        // Gate off: chat bodies keep codes regardless of permission.
        plugin.getConfig().set("text.chat.allow_colors_by_permission", false);
        PlayerText.Result open = text.sanitize(p, "&chello", 0, PlayerText.Policy.CHAT);
        assertTrue(open.text().contains("§c"));
    }

    @Test
    void fillExpandsEachTokenOnceAndNeverRescansValues() {
        Map<String, String> vars = Map.of(
                "PLOT", "{PLAYER}",
                "PLAYER", "{MESSAGE}",
                "MESSAGE", "hello");
        String out = PlayerText.fill("&8[{PLOT}] {PLAYER}: {MESSAGE}", vars);
        // Values are inserted literally — a plot named "{PLAYER}" stays literal.
        assertEquals("&8[{PLAYER}] {MESSAGE}: hello", out);
    }

    @Test
    void fillLeavesUnknownTokensUntouched() {
        String out = PlayerText.fill("[{PLOT}] {OTHER}", Map.of("PLOT", "Home"));
        assertEquals("[Home] {OTHER}", out);
    }

    @Test
    void hexColorsTranslateToSectionFormWithPermission() {
        Player p = TestPlayers.player("a", "aegis.text.color");
        PlayerText.Result r = text.sanitize(p, "&x&F&F&0&0&0&0hi", 0, PlayerText.Policy.FIELD);
        // Bukkit's translator does not understand &x — the complete sequence
        // must become §x§R§R§G§G§B§B, not a literal "&x" plus legacy colors.
        assertTrue(r.text().startsWith("§x§F§F§0§0§0§0"), "was: " + r.text());
        assertFalse(r.text().contains("&x"));
        assertEquals("hi", org.bukkit.ChatColor.stripColor(r.text().replace("§x", "")));
    }

    @Test
    void hexColorsDropTogetherWithoutPermission() {
        Player p = TestPlayers.player("a");
        PlayerText.Result r = text.sanitize(p, "&x&F&F&0&0&0&0hi", 0, PlayerText.Policy.FIELD);
        // The whole sequence is one color unit — dropping it must not leave the
        // six &H components to be handled (and dropped) individually.
        assertEquals("hi", r.text());
    }

    @Test
    void incompleteHexSequenceDoesNotProduceAValidColor() {
        Player p = TestPlayers.player("a", "aegis.text.color");
        PlayerText.Result r = text.sanitize(p, "&x&F&F&0", 0, PlayerText.Policy.FIELD);
        // Not a full &x&H&H&H&H&H&H sequence — no 7-pair hex color may form.
        assertFalse(r.text().contains("&F"));
        assertFalse(r.text().contains("§x§F§F§0§0§0§0"));
    }

    @Test
    void visibleLengthIgnoresHexCodeSequences() {
        // Bukkit's stripColor does not match §x — our counter must not either.
        assertEquals(0, PlayerText.visibleLength("§x§F§F§0§0§0§0"));
        assertEquals(2, PlayerText.visibleLength("§x§F§F§0§0§0§0hi"));
    }

    @Test
    void coloredTitleSanitizerKeepsSectionCodesAndDropsMarkers() {
        // PlayerText output (&-translated to §) survives; raw &-markers are
        // dropped so nothing can be re-translated at display time (#230 Codex).
        String cleaned = com.aegisguard.chat.PlotChatService.sanitizeTitleColored("§cRed &aTeam");
        assertEquals("§cRed Team", cleaned);
        String legacy = com.aegisguard.chat.PlotChatService.sanitizeTitleColored("&c&lBold");
        assertEquals("Bold", legacy);
    }

    @Test
    void coloredTitleSanitizerCapsOnVisibleLength() {
        String cleaned = com.aegisguard.chat.PlotChatService.sanitizeTitleColored(
                "§c" + "a".repeat(40));
        assertEquals(32, PlayerText.visibleLength(cleaned));
        assertTrue(cleaned.contains("§c"));
    }
}
