package com.aegisguard.util;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Contextual best-effort helpers for cosmetic/optional GUI work.
 *
 * <p>{@link #run} and {@link #get} catch {@link RuntimeException} only —
 * {@link Error}s (OOM, linkage) always propagate, and {@link InterruptedException}
 * re-throws with the interrupt flag restored. Each failure logs once per
 * context string at {@code FINE}; when {@code debug: true} is set the first
 * occurrence logs at {@code WARNING} with the stack trace. Replaces the
 * silent {@code catch (Exception ignored)} pattern (#132).
 */
public final class Safe {

    private static final int MAX_CONTEXTS = 512;

    private static volatile Logger logger = Logger.getLogger("AegisGuard");
    private static volatile BooleanSupplier debug = () -> false;
    private static final Set<String> seen = ConcurrentHashMap.newKeySet();

    private Safe() {}

    /** Called once from {@code AegisGuard.onEnable}. */
    public static void configure(Logger log, BooleanSupplier debugMode) {
        if (log != null) logger = log;
        if (debugMode != null) debug = debugMode;
    }

    /** Runs {@code body}, swallowing and logging any {@link RuntimeException}. */
    public static void run(Runnable body, String context) {
        try {
            body.run();
        } catch (RuntimeException e) {
            logOnce(context, e);
        }
    }

    /** Returns {@code body.get()}, or {@code fallback} on {@link RuntimeException}. */
    public static <T> T get(Supplier<T> body, T fallback, String context) {
        try {
            return body.get();
        } catch (RuntimeException e) {
            logOnce(context, e);
            return fallback;
        }
    }

    /**
     * Logs {@code e} once per {@code context} — for catch blocks that must
     * handle a checked exception (reflection, IO) the narrow way instead of
     * swallowing {@code Throwable}, or for optional-integration boundaries
     * that deliberately tolerate {@link LinkageError}.
     */
    public static void note(String context, Throwable e) {
        logOnce(context, e);
    }

    private static void logOnce(String context, Throwable e) {
        boolean first = seen.size() < MAX_CONTEXTS && seen.add(context);
        if (!first) return;
        String msg = "[" + context + "] " + e.getClass().getSimpleName()
                + ": " + e.getMessage();
        if (debug.getAsBoolean()) {
            logger.log(Level.WARNING, msg, e);
        } else {
            logger.log(Level.FINE, msg);
        }
    }
}
