package com.aegisguard.language;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #189 Part B recurrence guard — user-facing text must come from a language
 * pack, never a Java literal. Flags {@code sendMessage}/{@code sendMsg}/
 * {@code broadcastMessage} calls whose first argument is a string literal
 * containing letters. Literals that render only colour codes or punctuation
 * separators (e.g. {@code " "}, {@code "&8&m-----"}) carry no words and are
 * permitted.
 */
class HardcodedMessageTest {

    private static final Path ROOT = Path.of("src/main/java/com/aegisguard");

    // sendXxx("firstArg" ... — the opening literal of the first argument.
    private static final Pattern CALL =
            Pattern.compile("(?:sendMessage|sendMsg|broadcastMessage)\\s*\\(\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    // Legacy ampersand / section colour and formatting codes.
    private static final Pattern COLOR_CODE = Pattern.compile("[&\u00a7][0-9a-fk-orA-FK-ORx]");

    private static final Pattern LETTER = Pattern.compile("\\p{L}");

    @Test
    void noSendCallPassesAHardcodedLiteral() throws IOException {
        List<String> violations = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(ROOT)) {
            for (Path file : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file);
                Matcher matcher = CALL.matcher(source);
                while (matcher.find()) {
                    String literal = matcher.group(1);
                    if (containsRenderableText(literal)) {
                        violations.add(ROOT.relativize(file) + " -> \"" + literal + "\"");
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(),
                "hardcoded user-facing strings must be language keys (#189):\n"
                        + String.join("\n", violations));
    }

    /** True when the literal still contains a letter after colour codes are stripped. */
    private static boolean containsRenderableText(String literal) {
        String stripped = COLOR_CODE.matcher(literal).replaceAll("");
        return LETTER.matcher(stripped).find();
    }
}
