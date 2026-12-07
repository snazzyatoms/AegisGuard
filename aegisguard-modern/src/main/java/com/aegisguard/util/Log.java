package com.aegisguard.util;

import com.aegisguard.AegisGuard;

import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Per-subsystem console logger (#134). Renders through {@link ConsoleMessages}
 * so lines localize like other console output, prefixes every line with
 * {@code [Subsystem] }, and always attaches the throwable instead of flattening
 * it into the message. English fallbacks carry the pre-existing literal text so
 * log output reads the same even when a lang key is missing.
 */
public final class Log {

    private final AegisGuard plugin;
    private final String prefix;

    private Log(AegisGuard plugin, String subsystem) {
        this.plugin = plugin;
        this.prefix = "[" + subsystem + "] ";
    }

    public static Log of(AegisGuard plugin, String subsystem) {
        return new Log(plugin, subsystem);
    }

    /**
     * The underlying JUL logger, for components that take a {@link Logger}
     * in their constructor (e.g. {@code ArenaPersistenceQueue}).
     */
    public Logger jul() {
        return plugin.getLogger();
    }

    public void info(String key, String fallback, String... kv) {
        log(Level.INFO, key, fallback, null, kv);
    }

    public void fine(String key, String fallback, String... kv) {
        log(Level.FINE, key, fallback, null, kv);
    }

    public void fine(String key, String fallback, Throwable error, String... kv) {
        log(Level.FINE, key, fallback, error, kv);
    }

    public void warn(String key, String fallback, String... kv) {
        log(Level.WARNING, key, fallback, null, kv);
    }

    public void warn(String key, String fallback, Throwable error, String... kv) {
        log(Level.WARNING, key, fallback, error, kv);
    }

    public void severe(String key, String fallback, String... kv) {
        log(Level.SEVERE, key, fallback, null, kv);
    }

    public void severe(String key, String fallback, Throwable error, String... kv) {
        log(Level.SEVERE, key, fallback, error, kv);
    }

    private void log(Level level, String key, String fallback, Throwable error, String... kv) {
        String rendered = null;
        try {
            if (plugin.console() != null) {
                rendered = plugin.console().plain(key, fallback, kv);
            }
        } catch (Exception e) {
            rendered = null;
            Safe.note("Log.render", e);
        }
        if (rendered == null || rendered.isBlank()) {
            rendered = renderFallback(fallback, kv);
        }
        // Auto-fill {ERROR} from the attached throwable when the call site
        // didn't supply it (legacy sites printed e.getMessage() inline).
        if (error != null && rendered.contains("{ERROR}") && !hasKv(kv, "ERROR")) {
            rendered = rendered.replace("{ERROR}",
                    error.getMessage() == null ? String.valueOf(error) : error.getMessage());
        }
        Logger logger = plugin.getLogger();
        if (logger == null) return;
        if (error == null) {
            logger.log(level, prefix + rendered);
        } else {
            logger.log(level, prefix + rendered, error);
        }
    }

    private static boolean hasKv(String[] kv, String name) {
        if (kv == null) return false;
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if (name.equals(kv[i])) return true;
        }
        return false;
    }

    private static String renderFallback(String fallback, String... kv) {
        String out = fallback == null ? "" : fallback;
        if (kv != null) {
            for (int i = 0; i + 1 < kv.length; i += 2) {
                out = out.replace("{" + kv[i] + "}", kv[i + 1] == null ? "" : kv[i + 1]);
            }
        }
        return out;
    }
}
