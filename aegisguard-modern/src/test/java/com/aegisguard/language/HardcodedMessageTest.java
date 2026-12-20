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

    private static final Pattern QUOTED = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");

    private static final Pattern SEND_RESULT_MESSAGE = Pattern.compile(
            "(?:sendMessage|sendMsg)\\s*\\([^;]*\\.message\\s*\\(");

    private static final Pattern RESULT_FACTORY = Pattern.compile(
            "(?:new\\s+\\w*Result\\s*\\(|\\bResult\\.(?:ok|err|of|withLong|withDbl|limit|money|remaining|seconds)\\s*\\()");

    private static final Pattern RAW_MONEY = Pattern.compile("\\$%[,]?\\.2f");

    /**
     * #245 — exchange chat must stay in language packs. Colour-coded literals
     * in the service or {@code ExchangeMessages}, {@code sendMsg(p, *.message())},
     * and a {@code $%.2f} money fallback are the ways this bug comes back.
     */
    @Test
    void exchangePathsDoNotHardcodePlayerText() throws IOException {
        List<String> violations = new ArrayList<>();
        List<Path> exchangeFiles = List.of(
                ROOT.resolve("claimblocks/ClaimBlockExchangeService.java"),
                ROOT.resolve("claimblocks/ExchangeMessages.java"),
                ROOT.resolve("commands/EconomyCommands.java"),
                ROOT.resolve("gui/ClaimBlockExchangeGUI.java"));

        for (Path file : List.of(
                ROOT.resolve("claimblocks/ClaimBlockExchangeService.java"),
                ROOT.resolve("claimblocks/ExchangeMessages.java"))) {
            String source = Files.readString(file);
            Matcher literals = QUOTED.matcher(source);
            while (literals.find()) {
                String literal = literals.group(1);
                if (literal.contains("&") && COLOR_CODE.matcher(literal).find() && containsRenderableText(literal)) {
                    violations.add(ROOT.relativize(file) + " colour literal \"" + literal + "\"");
                }
            }
            if (RAW_MONEY.matcher(source).find()) {
                violations.add(ROOT.relativize(file) + " still formats money with $%.2f");
            }
        }

        String commands = Files.readString(ROOT.resolve("commands/EconomyCommands.java"));
        if (commands.contains("res.message()") || commands.contains("getRatesLines(")) {
            violations.add("commands/EconomyCommands.java still forwards exchange result text");
        }
        String gui = Files.readString(ROOT.resolve("gui/ClaimBlockExchangeGUI.java"));
        if (gui.contains("res.message()") || RAW_MONEY.matcher(gui).find()) {
            violations.add("gui/ClaimBlockExchangeGUI.java still embeds exchange result text or $%.2f");
        }

        try (Stream<Path> paths = Files.walk(ROOT)) {
            for (Path file : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file);
                if (SEND_RESULT_MESSAGE.matcher(source).find()) {
                    violations.add(ROOT.relativize(file) + " sendMsg/sendMessage forwards .message()");
                }
            }
        }

        String service = Files.readString(ROOT.resolve("claimblocks/ClaimBlockExchangeService.java"));
        Matcher factories = RESULT_FACTORY.matcher(service);
        while (factories.find()) {
            int end = Math.min(service.length(), factories.end() + 240);
            String window = service.substring(factories.start(), end);
            int stop = window.indexOf(';');
            if (stop >= 0) window = window.substring(0, stop);
            Matcher literals = QUOTED.matcher(window);
            while (literals.find()) {
                String literal = literals.group(1);
                if (COLOR_CODE.matcher(literal).find() && containsRenderableText(literal)) {
                    violations.add("claimblocks/ClaimBlockExchangeService.java Result factory \"" + literal + "\"");
                }
            }
        }

        for (Path file : exchangeFiles) {
            if (!Files.exists(file)) violations.add("missing " + file);
        }

        assertTrue(violations.isEmpty(),
                "exchange player text must come from language keys (#245):\n"
                        + String.join("\n", violations));
    }
}
