package com.aegisguard.groups;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PartyRosterStoreTest {

    @Test
    void roundTripPreservesPartiesAndPrefs(@TempDir Path temp) throws Exception {
        Path file = temp.resolve("parties.yml");
        RecordingNotices notices = new RecordingNotices();
        PartyRosterStore store = new PartyRosterStore(file.toFile(), notices);
        UUID partyId = UUID.fromString("11111111-1111-1111-1111-111111111111");
        UUID leader = UUID.fromString("22222222-2222-2222-2222-222222222222");
        UUID member = UUID.fromString("33333333-3333-3333-3333-333333333333");
        UUID pref = UUID.fromString("44444444-4444-4444-4444-444444444444");
        PartyRosterStore.Snapshot snapshot = new PartyRosterStore.Snapshot(
                List.of(new PartyRosterStore.StoredParty(partyId, "Kai's Party", leader, List.of(leader, member))),
                Map.of(pref, new PartyRosterStore.StoredPrefs(false, true)));

        assertEquals(PartyRosterStore.SaveKind.SAVED, store.save(snapshot).kind());
        assertFalse(Files.exists(temp.resolve("parties.yml.tmp")));

        PartyRosterStore reloaded = new PartyRosterStore(file.toFile(), notices);
        PartyRosterStore.LoadResult loaded = reloaded.load();
        assertEquals(PartyRosterStore.Status.LOADED, loaded.status());
        assertTrue(reloaded.isHealthy());
        assertEquals(1, loaded.parties().size());
        PartyRosterStore.StoredParty party = loaded.parties().get(0);
        assertEquals(partyId, party.id());
        assertEquals("Kai's Party", party.name());
        assertEquals(leader, party.leader());
        assertEquals(List.of(leader, member), party.members());
        assertEquals(new PartyRosterStore.StoredPrefs(false, true), loaded.prefs().get(pref));
        assertTrue(notices.severe.isEmpty());
    }

    @Test
    void emptyRosterStaysWritable(@TempDir Path temp) {
        Path file = temp.resolve("parties.yml");
        PartyRosterStore store = new PartyRosterStore(file.toFile(), new RecordingNotices());
        assertEquals(PartyRosterStore.SaveKind.SAVED,
                store.save(new PartyRosterStore.Snapshot(List.of(), Map.of())).kind());
        PartyRosterStore.LoadResult loaded = store.load();
        assertEquals(PartyRosterStore.Status.LOADED, loaded.status());
        assertTrue(loaded.parties().isEmpty());
        assertTrue(store.isHealthy());
    }

    @Test
    void secondSaveKeepsThePreviousFileAsABackup(@TempDir Path temp) throws Exception {
        Path file = temp.resolve("parties.yml");
        PartyRosterStore store = new PartyRosterStore(file.toFile(), new RecordingNotices());
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID leader = UUID.randomUUID();
        store.save(snapshot(first, "First", leader));
        byte[] previous = Files.readAllBytes(file);
        store.save(snapshot(second, "Second", leader));

        assertFalse(Files.exists(temp.resolve("parties.yml.tmp")));
        assertEquals(new String(previous, StandardCharsets.UTF_8),
                Files.readString(temp.resolve("parties.yml.bak")));
        PartyRosterStore.LoadResult live = new PartyRosterStore(file.toFile(), new RecordingNotices()).load();
        assertEquals(second, live.parties().get(0).id());
        assertEquals("Second", live.parties().get(0).name());
        PartyRosterStore.LoadResult backup = new PartyRosterStore(
                temp.resolve("parties.yml.bak").toFile(), new RecordingNotices()).load();
        assertEquals(first, backup.parties().get(0).id());
    }

    @Test
    void corruptFileIsQuarantinedAndNotOverwritten(@TempDir Path temp) throws Exception {
        Path file = temp.resolve("parties.yml");
        String broken = "parties:\n  - id: \"abc\n    name: truncated\n";
        Files.writeString(file, broken);
        byte[] original = Files.readAllBytes(file);
        RecordingNotices notices = new RecordingNotices();
        PartyRosterStore store = new PartyRosterStore(file.toFile(), notices);

        PartyRosterStore.LoadResult loaded = store.load();
        assertEquals(PartyRosterStore.Status.FAILED, loaded.status());
        assertFalse(store.isHealthy());
        assertNotNull(loaded.quarantinedCopy());
        assertTrue(loaded.quarantinedCopy().getFileName().toString().startsWith("parties.yml.corrupt-"));
        assertEquals(broken, Files.readString(loaded.quarantinedCopy()));
        assertEquals(broken, Files.readString(file));
        assertTrue(notices.severe.contains("log_parties_unreadable"));
        assertNotNull(notices.lastSevereError);

        assertEquals(PartyRosterStore.SaveKind.BLOCKED,
                store.save(snapshot(UUID.randomUUID(), "Replacement", UUID.randomUUID())).kind());
        assertEquals(PartyRosterStore.SaveKind.BLOCKED,
                store.save(snapshot(UUID.randomUUID(), "Again", UUID.randomUUID())).kind());
        assertArrayEqualsBytes(original, Files.readAllBytes(file));
        assertFalse(Files.exists(temp.resolve("parties.yml.tmp")));
        assertEquals(1, notices.severe.stream().filter("log_parties_save_blocked"::equals).count());
    }

    @Test
    void missingPartiesKeyAndEmptyFileAreUnhealthy(@TempDir Path temp) throws Exception {
        Path missingKey = temp.resolve("parties.yml");
        Files.writeString(missingKey, "prefs: []\n");
        byte[] before = Files.readAllBytes(missingKey);
        PartyRosterStore store = new PartyRosterStore(missingKey.toFile(), new RecordingNotices());
        assertEquals(PartyRosterStore.Status.FAILED, store.load().status());
        assertEquals(PartyRosterStore.SaveKind.BLOCKED,
                store.save(snapshot(UUID.randomUUID(), "Nope", UUID.randomUUID())).kind());
        assertArrayEqualsBytes(before, Files.readAllBytes(missingKey));

        Path empty = temp.resolve("empty").resolve("parties.yml");
        Files.createDirectories(empty.getParent());
        Files.writeString(empty, "");
        PartyRosterStore emptyStore = new PartyRosterStore(empty.toFile(), new RecordingNotices());
        assertEquals(PartyRosterStore.Status.FAILED, emptyStore.load().status());
        assertFalse(emptyStore.isHealthy());
    }

    @Test
    void unreadableRowsDoNotWipeAMixedFileButAFullyBadListDoes(@TempDir Path temp) throws Exception {
        UUID id = UUID.randomUUID();
        UUID leader = UUID.randomUUID();
        Path mixed = temp.resolve("mixed.yml");
        Files.writeString(mixed, """
                parties:
                  - id: %s
                    leader: %s
                    name: Kept
                    members:
                      - %s
                  - name: broken
                prefs: []
                """.formatted(id, leader, leader));
        RecordingNotices notices = new RecordingNotices();
        PartyRosterStore store = new PartyRosterStore(mixed.toFile(), notices);
        PartyRosterStore.LoadResult loaded = store.load();
        assertEquals(PartyRosterStore.Status.LOADED, loaded.status());
        assertEquals(id, loaded.parties().get(0).id());
        assertTrue(notices.warnings.contains("log_parties_row_skipped"));

        Path bad = temp.resolve("bad.yml");
        Files.writeString(bad, """
                parties:
                  - name: nope
                  - leader: also-nope
                """);
        byte[] badBytes = Files.readAllBytes(bad);
        PartyRosterStore badStore = new PartyRosterStore(bad.toFile(), new RecordingNotices());
        assertEquals(PartyRosterStore.Status.FAILED, badStore.load().status());
        assertEquals(PartyRosterStore.SaveKind.BLOCKED,
                badStore.save(snapshot(UUID.randomUUID(), "Wipe", UUID.randomUUID())).kind());
        assertArrayEqualsBytes(badBytes, Files.readAllBytes(bad));
    }

    @Test
    void concurrentSavesStayCompleteDocuments(@TempDir Path temp) throws Exception {
        Path file = temp.resolve("parties.yml");
        PartyRosterStore store = new PartyRosterStore(file.toFile(), new RecordingNotices());
        UUID leader = UUID.randomUUID();
        AtomicBoolean stop = new AtomicBoolean();
        AtomicInteger torn = new AtomicInteger();
        Thread reader = new Thread(() -> {
            while (!stop.get()) {
                if (!Files.isRegularFile(file)) continue;
                try {
                    YamlConfiguration yaml = new YamlConfiguration();
                    yaml.load(file.toFile());
                    if (!yaml.isList("parties") || yaml.getMapList("parties").size() != 1) {
                        torn.incrementAndGet();
                    }
                } catch (Exception error) {
                    // Windows locks the destination during a replace, so a racing
                    // read can throw transiently. Retry with backoff; only a
                    // persistently unreadable or malformed file is a torn write.
                    boolean bad = true;
                    for (long backoff : new long[] {10L, 30L, 80L}) {
                        try {
                            Thread.sleep(backoff);
                            YamlConfiguration yaml = new YamlConfiguration();
                            yaml.load(file.toFile());
                            bad = !yaml.isList("parties") || yaml.getMapList("parties").size() != 1;
                            break;
                        } catch (Exception again) {
                            bad = true;
                        }
                    }
                    if (bad) torn.incrementAndGet();
                }
            }
        });
        reader.start();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<PartyRosterStore.SaveKind>> tasks = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                UUID id = UUID.randomUUID();
                String name = "Party-" + i;
                tasks.add(() -> {
                    PartyRosterStore.SaveKind kind = PartyRosterStore.SaveKind.FAILED;
                    for (int n = 0; n < 25; n++) {
                        kind = store.save(snapshot(id, name, leader)).kind();
                    }
                    return kind;
                });
            }
            for (Future<PartyRosterStore.SaveKind> future : pool.invokeAll(tasks)) {
                assertEquals(PartyRosterStore.SaveKind.SAVED, future.get());
            }
        } finally {
            stop.set(true);
            pool.shutdownNow();
            reader.join(2000);
        }
        assertEquals(0, torn.get());
        assertFalse(Files.exists(temp.resolve("parties.yml.tmp")));
        PartyRosterStore.LoadResult loaded = store.load();
        assertEquals(PartyRosterStore.Status.LOADED, loaded.status());
        assertEquals(1, loaded.parties().size());
        assertTrue(loaded.parties().get(0).name().startsWith("Party-"));
    }

    @Test
    void shutdownStillFlushesWhenTheModuleIsOffButNeverOverABadLoad() {
        assertFalse(PartyRosterStore.shouldWrite(false, false, true));
        assertTrue(PartyRosterStore.shouldWrite(true, false, true));
        assertTrue(PartyRosterStore.shouldWrite(true, true, true));
        assertFalse(PartyRosterStore.shouldWrite(true, false, false));
        assertFalse(PartyRosterStore.shouldWrite(false, true, false));
    }

    @Test
    void missingFileIsAHealthyEmptyStore(@TempDir Path temp) {
        PartyRosterStore store = new PartyRosterStore(temp.resolve("parties.yml").toFile(), new RecordingNotices());
        PartyRosterStore.LoadResult loaded = store.load();
        assertEquals(PartyRosterStore.Status.MISSING, loaded.status());
        assertTrue(store.isHealthy());
        assertNull(loaded.quarantinedCopy());
    }

    private static PartyRosterStore.Snapshot snapshot(UUID id, String name, UUID leader) {
        return new PartyRosterStore.Snapshot(
                List.of(new PartyRosterStore.StoredParty(id, name, leader, List.of(leader))),
                Map.of());
    }

    private static void assertArrayEqualsBytes(byte[] expected, byte[] actual) {
        assertEquals(new String(expected, StandardCharsets.UTF_8), new String(actual, StandardCharsets.UTF_8));
    }

    private static final class RecordingNotices implements PartyRosterStore.Notices {
        private final List<String> severe = new ArrayList<>();
        private final List<String> warnings = new ArrayList<>();
        private Throwable lastSevereError;

        @Override
        public void severe(String key, String fallback, Throwable error, String... kv) {
            severe.add(key);
            lastSevereError = error;
        }

        @Override
        public void warning(String key, String fallback, String... kv) {
            warnings.add(key);
        }
    }
}
