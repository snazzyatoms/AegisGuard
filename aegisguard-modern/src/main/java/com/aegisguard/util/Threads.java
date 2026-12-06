package com.aegisguard.util;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Debug-mode thread ownership checks. No-ops unless {@link #setStrict(boolean)}
 * is set (tests throw) or {@link #setEnabled(boolean)} is set from
 * {@code debug.thread_checks} (production logs one warning and a stack trace).
 *
 * <p>Tick detection uses {@link Bukkit#isPrimaryThread()}. Paper API 1.20.4
 * does not expose Folia region-owner checks on every runtime, so region
 * ownership goes through {@link TeleportUtil#regionOwns(Location)} and
 * {@link TeleportUtil#regionOwns(Entity)}.
 */
public final class Threads {

    static final Logger LOG = Logger.getLogger(Threads.class.getName());

    private static final AtomicBoolean strict = new AtomicBoolean(false);
    private static final AtomicBoolean enabled = new AtomicBoolean(false);
    private static final Set<String> logged = ConcurrentHashMap.newKeySet();

    private Threads() {}

    /** Tests. A violation throws {@link IllegalStateException}. */
    public static void setStrict(boolean value) {
        strict.set(value);
    }

    /** {@code debug.thread_checks}. A violation logs once; it does not throw. */
    public static void setEnabled(boolean value) {
        enabled.set(value);
    }

    public static boolean isStrict() {
        return strict.get();
    }

    static void resetForTests() {
        strict.set(false);
        enabled.set(false);
        logged.clear();
    }

    /**
     * Fail when {@code what} runs on the server tick thread.
     * A missing server (unit tests) is treated as not a tick thread.
     */
    public static void assertNotTickThread(String what) {
        if (!armed()) return;
        if (isTickThread()) violate(what == null ? "blocking work on a tick thread" : what);
    }

    /** Fail when this thread does not own {@code location}'s region. */
    public static void assertOwns(Location location) {
        if (!armed() || location == null) return;
        if (!TeleportUtil.regionOwns(location)) {
            violate("thread does not own location");
        }
    }

    /** Fail when this thread does not own {@code entity}. */
    public static void assertOwns(Entity entity) {
        if (!armed() || entity == null) return;
        if (!TeleportUtil.regionOwns(entity)) {
            violate("thread does not own entity");
        }
    }

    private static boolean armed() {
        return strict.get() || enabled.get();
    }

    private static boolean isTickThread() {
        try {
            return Bukkit.isPrimaryThread();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void violate(String what) {
        String message = "Thread rule violated: " + what;
        if (strict.get()) {
            throw new IllegalStateException(message);
        }
        if (!logged.add(message)) return;
        LOG.log(Level.WARNING, message, new IllegalStateException(message));
    }
}
