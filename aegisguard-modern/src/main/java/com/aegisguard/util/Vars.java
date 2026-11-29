package com.aegisguard.util;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Null-tolerant drop-in for {@code Map.of(...)} used to build
 * {@code Map<String, String>} placeholder maps for lang/GUI substitution.
 *
 * <p>{@code Map.of} throws {@link NullPointerException} when any value is null —
 * and most substituted values are nullable data fields ({@code plot.getPlotName()},
 * {@code OfflinePlayer.getName()}, group/alliance/beacon names). A single null
 * value crashed menu opens and message sends. {@link #of} substitutes {@code ""}
 * for null values (matching {@link Text#color}'s null convention) and ignores
 * null keys, so a missing name renders as an empty placeholder instead of an NPE.
 */
public final class Vars {

    private Vars() {}

    /** Build a placeholder map from alternating key/value pairs. */
    public static Map<String, String> of(Object... kv) {
        Map<String, String> out = new LinkedHashMap<>();
        if (kv == null) return out;
        for (int i = 0; i + 1 < kv.length; i += 2) {
            Object k = kv[i];
            if (k == null) continue;
            out.put(String.valueOf(k), kv[i + 1] == null ? "" : String.valueOf(kv[i + 1]));
        }
        return out;
    }
}
