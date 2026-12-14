package com.aegisguard.util;

import com.aegisguard.AegisGuard;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sanitizer for player-authored text (plot names, descriptions, greetings,
 * nicknames, group/stall titles, chat messages).
 *
 * <p>Colour codes ({@code &0}-{@code &f}, hex {@code &x}) apply only with
 * {@code aegis.text.color}; format/reset codes ({@code &k}-{@code &o},
 * {@code &r}) only with {@code aegis.text.format}. Disallowed codes are
 * removed before translation; literal {@code §} characters are always
 * stripped so a player cannot smuggle pre-translated codes past the check.
 * Length caps count the <em>visible</em> characters — code markers are free.
 *
 * <p>{@link #fill} performs a single-pass token substitution so an injected
 * value (e.g. a plot literally named {@code {MESSAGE}}) can never be
 * re-expanded by a later replace.
 */
public final class PlayerText {

    private static final Pattern TOKEN = Pattern.compile("\\{([A-Z0-9_]+)}");
    private static final String COLOR_CODES = "0123456789abcdefABCDEFxX";
    private static final String FORMAT_CODES = "klmnoKLMNOrR";

    /** Which fields the permission gate applies to. */
    public enum Policy {
        /** Stored fields (names, descriptions, greetings): always gated. */
        FIELD,
        /** Chat bodies: gated only while {@code text.chat.allow_colors_by_permission}. */
        CHAT
    }

    /** Result of {@link #sanitize}; {@code overLimit} tells callers to send {@code text_too_long}. */
    public record Result(String text, boolean overLimit) {}

    private final AegisGuard plugin;

    public PlayerText(AegisGuard plugin) {
        this.plugin = plugin;
    }

    /**
     * Strip {@code §}, drop disallowed {@code &} codes, translate the rest,
     * and cap on visible length. {@code maxLen <= 0} disables the cap.
     */
    public Result sanitize(Player player, String raw, int maxLen, Policy policy) {
        String input = raw == null ? "" : raw.replace("§", "");
        boolean gated = policy != Policy.CHAT || colorsByPermission();
        boolean allowColor = !gated || has(player, "aegis.text.color");
        boolean allowFormat = !gated || has(player, "aegis.text.format");
        String translated = Text.color(filterCodes(input, allowColor, allowFormat));
        if (maxLen > 0 && visibleLength(translated) > maxLen) {
            return new Result(truncateVisible(translated, maxLen), true);
        }
        return new Result(translated, false);
    }

    /**
     * Single-pass {@code {TOKEN}} substitution: each token in the template is
     * replaced once, and substituted values are never re-scanned, so a value
     * containing a token literal cannot be expanded.
     */
    public static String fill(String template, Map<String, String> vars) {
        if (template == null || template.isEmpty() || vars == null || vars.isEmpty()) {
            return template == null ? "" : template;
        }
        Matcher m = TOKEN.matcher(template);
        StringBuilder out = new StringBuilder(template.length() + 16);
        while (m.find()) {
            String value = vars.get(m.group(1));
            if (value != null) {
                m.appendReplacement(out, Matcher.quoteReplacement(value));
            }
        }
        m.appendTail(out);
        return out.toString();
    }

    private boolean colorsByPermission() {
        return plugin == null || plugin.getConfig() == null
                || plugin.getConfig().getBoolean("text.chat.allow_colors_by_permission", true);
    }

    private static boolean has(Player player, String node) {
        return player != null && player.hasPermission(node);
    }

    /** Remove {@code &}-code markers the player may not use; keep anything else literal. */
    static String filterCodes(String input, boolean allowColor, boolean allowFormat) {
        StringBuilder out = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '&' && i + 1 < input.length()) {
                char code = input.charAt(i + 1);
                // A complete &x&H&H&H&H&H&H hex sequence is one color unit — Bukkit's
                // translator does not understand &x, so emit the §x§H… form directly.
                // When color is disallowed the whole sequence drops together.
                if ((code == 'x' || code == 'X') && isHexSequence(input, i)) {
                    if (allowColor) {
                        out.append('§').append('x');
                        for (int h = 0; h < 6; h++) {
                            out.append('§').append(input.charAt(i + 3 + h * 2));
                        }
                    }
                    i += 13;
                    continue;
                }
                if (COLOR_CODES.indexOf(code) >= 0) {
                    if (allowColor) out.append('&').append(code);
                    i++;
                    continue;
                }
                if (FORMAT_CODES.indexOf(code) >= 0) {
                    if (allowFormat) out.append('&').append(code);
                    i++;
                    continue;
                }
            }
            out.append(c);
        }
        return out.toString();
    }

    private static final String HEX_DIGITS = "0123456789abcdefABCDEF";

    /** True when {@code &x} at {@code i} starts a full {@code &x&H&H&H&H&H&H} sequence. */
    private static boolean isHexSequence(String input, int i) {
        if (i + 13 >= input.length()) return false;
        for (int h = 0; h < 6; h++) {
            if (input.charAt(i + 2 + h * 2) != '&'
                    || HEX_DIGITS.indexOf(input.charAt(i + 3 + h * 2)) < 0) {
                return false;
            }
        }
        return true;
    }

    /** Visible length of a {@code §}-translated string (code sequences excluded). */
    public static int visibleLength(String translated) {
        if (translated == null) return 0;
        int visible = 0;
        for (int i = 0; i < translated.length(); i++) {
            char c = translated.charAt(i);
            if (c == '§' && i + 1 < translated.length()) {
                i++; // every §-pair is invisible — Bukkit's stripColor misses §x hex
                continue;
            }
            visible++;
        }
        return visible;
    }

    /** Truncate a {@code §}-translated string to {@code maxLen} visible chars; codes are kept free. */
    public static String truncateVisible(String translated, int maxLen) {
        StringBuilder out = new StringBuilder(translated.length());
        int visible = 0;
        for (int i = 0; i < translated.length() && visible < maxLen; i++) {
            char c = translated.charAt(i);
            if (c == '§' && i + 1 < translated.length()) {
                out.append(c).append(translated.charAt(++i));
                continue;
            }
            out.append(c);
            visible++;
        }
        return out.toString();
    }
}
