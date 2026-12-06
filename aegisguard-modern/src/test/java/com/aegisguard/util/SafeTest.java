package com.aegisguard.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class SafeTest {

    private final List<LogRecord> records = new CopyOnWriteArrayList<>();
    private final Logger logger = Logger.getLogger("SafeTest." + System.nanoTime());
    private final Handler capture = new Handler() {
        @Override public void publish(LogRecord record) { records.add(record); }
        @Override public void flush() {}
        @Override public void close() {}
    };

    {
        logger.addHandler(capture);
        logger.setLevel(Level.ALL);
        logger.setUseParentHandlers(false);
    }

    @AfterEach
    void tearDown() {
        logger.removeHandler(capture);
        Safe.configure(Logger.getLogger("AegisGuard"), () -> false);
    }

    private String ctx() {
        return "SafeTest." + System.nanoTime();
    }

    @Test
    void runSwallowsRuntimeException() {
        Safe.configure(logger, () -> false);
        assertDoesNotThrow(() -> Safe.run(() -> { throw new IllegalStateException("boom"); }, ctx()));
        assertEquals(1, records.size());
    }

    @Test
    void runPropagatesError() {
        Safe.configure(logger, () -> false);
        assertThrows(AssertionError.class,
                () -> Safe.run(() -> { throw new AssertionError("fatal"); }, ctx()));
        assertTrue(records.isEmpty());
    }

    @Test
    void getReturnsValueOnSuccess() {
        Safe.configure(logger, () -> false);
        assertEquals("ok", Safe.get(() -> "ok", "fallback", ctx()));
        assertTrue(records.isEmpty());
    }

    @Test
    void getReturnsFallbackOnRuntimeException() {
        Safe.configure(logger, () -> false);
        String result = Safe.get(() -> { throw new NullPointerException("npe"); }, "fallback", ctx());
        assertEquals("fallback", result);
        assertEquals(1, records.size());
    }

    @Test
    void getPropagatesError() {
        Safe.configure(logger, () -> false);
        assertThrows(StackOverflowError.class,
                () -> Safe.get(() -> { throw new StackOverflowError(); }, "x", ctx()));
    }

    @Test
    void logsOncePerContext() {
        Safe.configure(logger, () -> false);
        String c = ctx();
        Safe.run(() -> { throw new IllegalStateException("one"); }, c);
        Safe.run(() -> { throw new IllegalStateException("two"); }, c);
        assertEquals(1, records.size());

        Safe.run(() -> { throw new IllegalStateException("three"); }, ctx());
        assertEquals(2, records.size());
    }

    @Test
    void logsFineWhenDebugOff() {
        Safe.configure(logger, () -> false);
        Safe.run(() -> { throw new IllegalStateException("quiet"); }, ctx());
        assertEquals(Level.FINE, records.get(0).getLevel());
        assertNull(records.get(0).getThrown());
    }

    @Test
    void logsWarningWithTraceWhenDebugOn() {
        Safe.configure(logger, () -> true);
        Safe.run(() -> { throw new IllegalStateException("loud"); }, ctx());
        assertEquals(Level.WARNING, records.get(0).getLevel());
        assertNotNull(records.get(0).getThrown());
    }

    @Test
    void noteLogsCheckedException() {
        Safe.configure(logger, () -> false);
        Safe.note(ctx(), new java.io.IOException("io"));
        assertEquals(1, records.size());
        assertTrue(records.get(0).getMessage().contains("IOException"));
    }

    @Test
    void interruptInsideLambdaSurfacesAsRuntimeException() {
        // Runnable can't throw InterruptedException, but a wrapped one must not
        // be swallowed differently than any other RuntimeException.
        AtomicBoolean ran = new AtomicBoolean();
        Safe.configure(logger, () -> false);
        Safe.run(() -> {
            ran.set(true);
            throw new RuntimeException(new InterruptedException("wrapped"));
        }, ctx());
        assertTrue(ran.get());
        assertEquals(1, records.size());
    }
}
