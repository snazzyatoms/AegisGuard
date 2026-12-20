package com.aegisguard;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #232 — reload serialization and thread placement. {@code reloadAegisGuard}
 * is guarded by an AtomicBoolean so overlapping entry points (command, admin
 * command, GUI buttons) can't interleave; file I/O runs off the caller's
 * region thread; the config is published as one immutable-per-instance
 * volatile swap; and task handles restart on the global region.
 */
class Issue232ReloadGuardTest {

    private static final Path PLUGIN = Path.of("src/main/java/com/aegisguard/AegisGuard.java");
    private static final Path ADMIN_CMD = Path.of("src/main/java/com/aegisguard/admin/AdminCommand.java");
    private static final Path AEGIS_CMD = Path.of("src/main/java/com/aegisguard/commands/AegisCommand.java");
    private static final Path GUI_LISTENER = Path.of("src/main/java/com/aegisguard/gui/GUIListener.java");
    private static final Path ADMIN_GUI = Path.of("src/main/java/com/aegisguard/gui/AdminGUI.java");

    private static String reloadMethod() throws Exception {
        String src = Files.readString(PLUGIN);
        int start = src.indexOf("public void reloadAegisGuard(boolean refreshGuis,");
        assertTrue(start >= 0, "reloadAegisGuard(boolean, CommandSender, Runnable) must exist");
        // Through the end of the method: next top-level private method.
        int end = src.indexOf("\n    private void startAutoSaver()", start);
        assertTrue(end > start);
        return src.substring(start, end);
    }

    @Test
    void reloadIsSerializedByAnAtomicGate() throws Exception {
        String src = Files.readString(PLUGIN);
        assertTrue(src.contains("AtomicBoolean"), "the reload gate must be an AtomicBoolean");
        String method = reloadMethod();
        assertTrue(method.contains("reloading.compareAndSet(false, true)"),
                "concurrent reloads must be refused, not interleaved");
        assertTrue(method.contains("reload_busy"),
                "a refused second reload must tell the sender it is busy");
        assertTrue(method.contains("reloading.set(false)"),
                "the gate must release when the apply finishes");
    }

    @Test
    void fileIoRunsOffTheCallerThreadAndTasksRestartOnTheGlobalRegion() throws Exception {
        String method = reloadMethod();
        int async = method.indexOf("scheduler().runAsync");
        int global = method.indexOf("scheduler().runGlobal");
        assertTrue(async >= 0 && global > async,
                "reload must do its file I/O async, then apply on the global region");
        String asyncBlock = method.substring(async, global);
        assertTrue(asyncBlock.contains("configMigration") && asyncBlock.contains("reloadConfig()")
                        && asyncBlock.contains("codex.reload()"),
                "migration, config and language re-reads belong on the worker thread");
        String globalBlock = method.substring(global);
        assertTrue(globalBlock.contains("restartRecurringTasks()"),
                "task handles are owned by the global region — restart them there");
        assertFalse(asyncBlock.contains("restartRecurringTasks()"),
                "the worker thread must not touch task handles");
    }

    @Test
    void configIsPublishedAsASingleVolatileSwap() throws Exception {
        String src = Files.readString(PLUGIN);
        assertTrue(src.contains("private volatile AGConfig configMgr"),
                "configMgr must be volatile so the swap is visible to every region");
        String method = reloadMethod();
        assertTrue(method.contains("configMgr = new AGConfig(this)"),
                "reload must publish a whole rebuilt AGConfig, not mutate fields mid-flight");
        assertFalse(method.contains("configMgr.reload()"),
                "in-place reload lets readers see a mix of old and new values");
    }

    @Test
    void successCallbacksOnlyRunWhenTheReloadSucceeded() throws Exception {
        String method = reloadMethod();
        // onApplied (admin notify, transition report, GUI reopen) must sit inside
        // the success branch — a failed reload must never announce success.
        int applied = method.indexOf("onApplied, \"reloadAegisGuard.onApplied\"");
        int successBranch = method.indexOf("if (reloadFailure == null)");
        int failBranch = method.indexOf("} else {", successBranch);
        assertTrue(applied > successBranch && (failBranch < 0 || applied < failBranch),
                "onApplied must run inside the reloadFailure == null branch only");
        assertTrue(method.contains("log_reload_failed"),
                "a failed reload must log the failure");
    }

    @Test
    void pricingReadsAPublishedSnapshot() throws Exception {
        String calc = Files.readString(
                Path.of("src/main/java/com/aegisguard/economy/ClaimPricingCalculator.java"));
        assertTrue(calc.contains("private volatile PricingSettings settings"),
                "pricing must publish one volatile snapshot, not mutate live fields");
        assertTrue(calc.contains("this.settings = new PricingSettings("),
                "reload must build the whole settings object before publishing it");
        assertFalse(calc.contains("this.baseCost =") || calc.contains("this.baseArea ="),
                "field-at-a-time mutation lets a claim price from mixed old/new settings");
    }

    @Test
    void everyEntryPointRoutesThroughTheGuardedOverload() throws Exception {
        for (Path caller : new Path[]{ADMIN_CMD, AEGIS_CMD, GUI_LISTENER, ADMIN_GUI}) {
            String src = Files.readString(caller);
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("reloadAegisGuard\\s*\\(").matcher(src);
            int calls = 0;
            while (m.find()) {
                calls++;
                // Every call must pass a feedback sender (2+ args).
                int comma = src.indexOf(',', m.end());
                int close = src.indexOf(')', m.end());
                assertTrue(comma > 0 && comma < close,
                        caller.getFileName() + " must pass a CommandSender for busy/done feedback");
            }
            assertTrue(calls >= 1, caller.getFileName() + " must call reloadAegisGuard");
        }
    }

    @Test
    void playerFeedbackSoundsDispatchOnTheEntityRegion() throws Exception {
        String compact = reloadMethod().replaceAll("\\s+", " ");
        int success = compact.indexOf("if (reloadFailure == null)");
        int fail = compact.indexOf("} else {", success);
        assertTrue(success > 0 && fail > success);
        String successBlock = compact.substring(success, fail);
        String failBlock = compact.substring(fail);
        assertTrue(successBlock.contains(
                        "scheduler().runEntity(fp, () -> Safe.run(() -> effects().playConfirm(fp), \"reloadAegisGuard.playConfirm\"), null)"),
                "confirm must be scheduled on the player entity scheduler, not played on the global callback");
        assertEquals(1, count(successBlock, "effects().playConfirm(fp)"));
        assertFalse(successBlock.contains("effects().playError"));
        assertFalse(successBlock.contains("runMain("));
        assertTrue(failBlock.contains(
                        "scheduler().runEntity(fp, () -> Safe.run(() -> effects().playError(fp), \"reloadAegisGuard.playError\"), null)"),
                "error must be scheduled on the player entity scheduler, not played on the global callback");
        assertEquals(1, count(failBlock, "effects().playError(fp)"));
        assertFalse(failBlock.contains("effects().playConfirm"));
        assertFalse(failBlock.contains("runMain("));
    }

    @Test
    void rejectedSchedulingReleasesTheReloadGate() throws Exception {
        String method = reloadMethod();
        String compact = method.replaceAll("\\s+", " ");
        assertTrue(compact.contains("Safe.note(\"reloadAegisGuard.runAsync\""),
                "a throwing async dispatch must be caught where the gate can release");
        assertTrue(compact.contains("Safe.note(\"reloadAegisGuard.runGlobal\""),
                "a throwing global dispatch must be caught where the gate can release");
        assertTrue(compact.contains("!queued.accepted()"),
                "a rejected async DispatchResult must release the gate");
        assertTrue(compact.contains("applied.accepted()"),
                "a rejected global DispatchResult must not count as handed off");
        assertTrue(count(method, "reloading.set(false)") >= 3,
                "the gate releases when apply finishes and when either dispatch fails");
    }

    private static int count(String haystack, String needle) {
        int found = 0;
        int from = 0;
        while (from <= haystack.length() - needle.length()) {
            int at = haystack.indexOf(needle, from);
            if (at < 0) break;
            found++;
            from = at + needle.length();
        }
        return found;
    }
}
