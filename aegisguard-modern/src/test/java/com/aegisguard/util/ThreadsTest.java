package com.aegisguard.util;

import org.bukkit.Bukkit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mockStatic;

class ThreadsTest {

    @AfterEach
    void tearDown() {
        Threads.resetForTests();
    }

    @Test
    void strictModeThrowsOnTheTickThread() {
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            Threads.setStrict(true);
            IllegalStateException error = assertThrows(IllegalStateException.class,
                    () -> Threads.assertNotTickThread("disk write"));
            assertEquals("Thread rule violated: disk write", error.getMessage());
        }
    }

    @Test
    void nonStrictLogsTheSameViolationOnce() {
        ListHandler handler = new ListHandler();
        Threads.LOG.setLevel(Level.ALL);
        Threads.LOG.addHandler(handler);
        boolean previous = Threads.LOG.getUseParentHandlers();
        Threads.LOG.setUseParentHandlers(false);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            Threads.setEnabled(true);
            Threads.assertNotTickThread("disk write");
            Threads.assertNotTickThread("disk write");
        } finally {
            Threads.LOG.removeHandler(handler);
            Threads.LOG.setUseParentHandlers(previous);
        }

        assertEquals(1, handler.records.size());
        assertEquals(Level.WARNING, handler.records.get(0).getLevel());
        assertEquals("Thread rule violated: disk write", handler.records.get(0).getMessage());
    }

    @Test
    void assertNotTickThreadPassesOnAWorkerThread() throws Exception {
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                Threads.setStrict(true);
                Threads.assertNotTickThread("background save");
            } catch (Throwable thrown) {
                error.set(thrown);
            }
        }, "threads-test-worker");
        worker.start();
        worker.join();
        assertNull(error.get());
    }

    private static final class ListHandler extends Handler {
        private final java.util.List<LogRecord> records = new java.util.ArrayList<>();

        @Override
        public void publish(LogRecord record) {
            records.add(record);
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
    }
}
