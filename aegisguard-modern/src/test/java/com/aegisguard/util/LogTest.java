package com.aegisguard.util;

import com.aegisguard.AegisGuard;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #134 — {@link Log} renders through {@link ConsoleMessages} (localized with
 * English fallbacks), prefixes the subsystem, keeps JUL levels, and always
 * attaches the throwable.
 */
class LogTest {

    private Logger logger;
    private Log log;
    private List<LogRecord> records;
    private Handler handler;

    @BeforeEach
    void setUp() {
        logger = Logger.getAnonymousLogger();
        logger.setLevel(Level.ALL);
        logger.setUseParentHandlers(false);
        records = new ArrayList<>();
        handler = new Handler() {
            @Override public void publish(LogRecord record) { records.add(record); }
            @Override public void flush() {}
            @Override public void close() {}
        };
        handler.setLevel(Level.ALL);
        logger.addHandler(handler);

        AegisGuard plugin = mock(AegisGuard.class);
        when(plugin.getLogger()).thenReturn(logger);
        when(plugin.console()).thenReturn(new ConsoleMessages(plugin));
        when(plugin.codex()).thenReturn(null);
        log = Log.of(plugin, "Storage");
    }

    @AfterEach
    void tearDown() {
        logger.removeHandler(handler);
    }

    @Test
    void rendersFallbackWhenKeyMissing() {
        log.warn("log_test_missing_key", "Failed to save plot {PLOT}: {ERROR}",
                "PLOT", "42", "ERROR", "disk full");
        assertEquals("[Storage] Failed to save plot 42: disk full", records.get(0).getMessage());
    }

    @Test
    void prefixesSubsystem() {
        log.info("log_test_x", "hello");
        assertTrue(records.get(0).getMessage().startsWith("[Storage] "),
                "every line must carry the subsystem prefix");
    }

    @Test
    void attachesThrowable() {
        Exception boom = new Exception("kaboom");
        log.warn("log_test_x", "Failed: {ERROR}", boom);
        assertSame(boom, records.get(0).getThrown(),
                "the throwable must be attached, not flattened into the message");
        assertTrue(records.get(0).getMessage().contains("kaboom"),
                "{ERROR} auto-fills from the throwable's message");
    }

    @Test
    void explicitErrorKvWinsOverAutofill() {
        log.warn("log_test_x", "Failed: {ERROR}", new Exception("kaboom"),
                "ERROR", "custom detail");
        assertEquals("[Storage] Failed: custom detail", records.get(0).getMessage());
    }

    @Test
    void levelsPreserved() {
        log.info("k", "i");
        log.fine("k", "f");
        log.warn("k", "w");
        log.severe("k", "s");
        assertEquals(Level.INFO, records.get(0).getLevel());
        assertEquals(Level.FINE, records.get(1).getLevel());
        assertEquals(Level.WARNING, records.get(2).getLevel());
        assertEquals(Level.SEVERE, records.get(3).getLevel());
    }
}
