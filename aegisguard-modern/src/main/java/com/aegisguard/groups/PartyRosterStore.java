package com.aegisguard.groups;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Durable roster for {@code parties.yml}.
 *
 * <p>Writes land in a temp file and replace the live file with an atomic move, after copying
 * the previous file to {@code parties.yml.bak}. Loads use {@link YamlConfiguration#load(File)},
 * which throws on truncated YAML, so a partial write cannot look like an empty roster.
 * A file that cannot be trusted is copied aside ({@code parties.yml.corrupt-*}) and left in
 * place; later saves are refused until a later process loads a readable file. Saves share
 * one lock so overlapping flushes cannot interleave.
 */
public final class PartyRosterStore {

    /** Console lines. Fallbacks match the modern_english pack; packs are what players and operators see. */
    public interface Notices {
        void severe(String key, String fallback, Throwable error, String... kv);

        void warning(String key, String fallback, String... kv);
    }

    public enum Status { MISSING, LOADED, FAILED }

    public enum SaveKind { SAVED, BLOCKED, FAILED }

    public record StoredParty(UUID id, String name, UUID leader, List<UUID> members) { }

    public record StoredPrefs(boolean track, boolean hide) { }

    public record Snapshot(List<StoredParty> parties, Map<UUID, StoredPrefs> prefs) { }

    public record LoadResult(Status status, List<StoredParty> parties, Map<UUID, StoredPrefs> prefs,
                              Path quarantinedCopy) { }

    public record SaveOutcome(SaveKind kind) { }

    private static final String UNREADABLE =
            "Could not read parties.yml ({ERROR}). A copy was kept aside at {ASIDE}. "
                    + "The original was left untouched and saves are blocked until the file is repaired "
                    + "and the server is restarted.";
    private static final String SAVE_BLOCKED =
            "Refusing to overwrite parties.yml because loading it failed. Repair the file "
                    + "(a copy was kept aside) and restart. In-memory party changes stay unsaved.";
    private static final String SAVE_FAILED =
            "Could not save parties.yml; changes remain in memory: {ERROR}";
    private static final String ROW_SKIPPED = "Skipping malformed parties.yml row: {ERROR}";
    private static final String BACKUP_FAILED =
            "Could not copy parties.yml to {FILE} before saving: {ERROR}";

    private final File file;
    private final Notices notices;
    private final Object ioLock = new Object();
    private volatile boolean healthy = true;
    private boolean blockedLogged;

    public PartyRosterStore(File file, Notices notices) {
        this.file = file;
        this.notices = notices == null ? silent() : notices;
    }

    public boolean isHealthy() {
        return healthy;
    }

    /**
     * Shutdown passes {@code forceOnDisable} so a roster still flushes when the party module
     * is turned off. A store that failed to load never writes, force or not.
     */
    public static boolean shouldWrite(boolean forceOnDisable, boolean moduleEnabled, boolean storeHealthy) {
        if (!storeHealthy) return false;
        return forceOnDisable || moduleEnabled;
    }

    public LoadResult load() {
        synchronized (ioLock) {
            if (file == null || !file.exists()) {
                healthy = true;
                return new LoadResult(Status.MISSING, List.of(), Map.of(), null);
            }
            if (!file.isFile()) {
                return fail(new IOException(file + " is not a readable file"));
            }
            try {
                if (Files.size(file.toPath()) == 0L) {
                    return fail(new IOException("parties.yml is empty"));
                }
                YamlConfiguration data = new YamlConfiguration();
                data.load(file);
                if (!data.isList("parties")) {
                    return fail(new IOException("parties.yml has no parties list"));
                }
                List<StoredParty> parties = new ArrayList<>();
                int rejected = 0;
                List<?> raw = data.getList("parties");
                if (raw != null) {
                    for (Object entry : raw) {
                        if (!(entry instanceof Map<?, ?> row)) {
                            rejected++;
                            notices.warning("log_parties_row_skipped", ROW_SKIPPED,
                                    "ERROR", "row is not a map");
                            continue;
                        }
                        try {
                            parties.add(readParty(row));
                        } catch (RuntimeException skipped) {
                            rejected++;
                            notices.warning("log_parties_row_skipped", ROW_SKIPPED,
                                    "ERROR", safeMessage(skipped));
                        }
                    }
                }
                if (parties.isEmpty() && rejected > 0) {
                    return fail(new IOException("parties.yml had " + rejected
                            + " party row(s) and none could be read"));
                }
                Map<UUID, StoredPrefs> prefs = new LinkedHashMap<>();
                for (Map<?, ?> row : data.getMapList("prefs")) {
                    try {
                        UUID id = UUID.fromString(String.valueOf(row.get("id")));
                        prefs.put(id, new StoredPrefs(
                                Boolean.parseBoolean(String.valueOf(row.get("track"))),
                                Boolean.parseBoolean(String.valueOf(row.get("hide")))));
                    } catch (RuntimeException skipped) {
                        notices.warning("log_parties_row_skipped", ROW_SKIPPED,
                                "ERROR", safeMessage(skipped));
                    }
                }
                healthy = true;
                blockedLogged = false;
                return new LoadResult(Status.LOADED, List.copyOf(parties), Map.copyOf(prefs), null);
            } catch (IOException | InvalidConfigurationException error) {
                return fail(error);
            }
        }
    }

    /** Logs once, then keeps returning without touching the file. */
    public void noteSaveBlocked() {
        synchronized (ioLock) {
            if (healthy || blockedLogged) return;
            blockedLogged = true;
            notices.severe("log_parties_save_blocked", SAVE_BLOCKED, null);
        }
    }

    public SaveOutcome save(Snapshot snapshot) {
        synchronized (ioLock) {
            if (!healthy) {
                if (!blockedLogged) {
                    blockedLogged = true;
                    notices.severe("log_parties_save_blocked", SAVE_BLOCKED, null);
                }
                return new SaveOutcome(SaveKind.BLOCKED);
            }
            YamlConfiguration out = new YamlConfiguration();
            List<Map<String, Object>> rows = new ArrayList<>();
            List<StoredParty> parties = snapshot == null || snapshot.parties() == null
                    ? List.of() : snapshot.parties();
            for (StoredParty party : parties) {
                if (party == null || party.id() == null || party.leader() == null) continue;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", party.id().toString());
                row.put("name", party.name());
                row.put("leader", party.leader().toString());
                List<String> members = new ArrayList<>();
                if (party.members() != null) {
                    for (UUID member : party.members()) {
                        if (member != null) members.add(member.toString());
                    }
                }
                row.put("members", members);
                rows.add(row);
            }
            out.set("parties", rows);
            List<Map<String, Object>> prefRows = new ArrayList<>();
            Map<UUID, StoredPrefs> prefs = snapshot == null || snapshot.prefs() == null
                    ? Map.of() : snapshot.prefs();
            for (Map.Entry<UUID, StoredPrefs> entry : prefs.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) continue;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", entry.getKey().toString());
                row.put("track", entry.getValue().track());
                row.put("hide", entry.getValue().hide());
                prefRows.add(row);
            }
            out.set("prefs", prefRows);
            Path destination = file.toPath();
            Path tmp = destination.resolveSibling(file.getName() + ".tmp");
            Path bak = destination.resolveSibling(file.getName() + ".bak");
            try {
                Path parent = destination.getParent();
                if (parent != null) Files.createDirectories(parent);
                out.save(tmp.toFile());
                if (Files.isRegularFile(destination)) {
                    try {
                        Files.copy(destination, bak, StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException backupError) {
                        notices.warning("log_parties_backup_failed", BACKUP_FAILED,
                                "FILE", bak.getFileName().toString(),
                                "ERROR", safeMessage(backupError));
                    }
                }
                moveAtomically(tmp, destination);
                return new SaveOutcome(SaveKind.SAVED);
            } catch (IOException error) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException cleanup) {
                    error.addSuppressed(cleanup);
                }
                notices.severe("log_parties_save_failed", SAVE_FAILED, error,
                        "ERROR", safeMessage(error));
                return new SaveOutcome(SaveKind.FAILED);
            }
        }
    }

    private StoredParty readParty(Map<?, ?> row) {
        UUID id = UUID.fromString(String.valueOf(row.get("id")));
        UUID leader = UUID.fromString(String.valueOf(row.get("leader")));
        String name = row.get("name") == null ? null : String.valueOf(row.get("name"));
        List<UUID> members = new ArrayList<>();
        Object rawMembers = row.get("members");
        if (rawMembers instanceof List<?> memberList) {
            for (Object member : memberList) {
                try {
                    members.add(UUID.fromString(String.valueOf(member)));
                } catch (IllegalArgumentException ignored) {
                    // One bad id must not drop the rest of the row.
                }
            }
        }
        return new StoredParty(id, name, leader, List.copyOf(members));
    }

    private LoadResult fail(Throwable error) {
        healthy = false;
        Path aside = null;
        String asideText;
        try {
            aside = file.toPath().resolveSibling(file.getName() + ".corrupt-" + System.nanoTime());
            Files.copy(file.toPath(), aside);
            asideText = aside.toString();
        } catch (Exception copyError) {
            if (error != null) error.addSuppressed(copyError);
            aside = null;
            asideText = "(not written: " + safeMessage(copyError) + ")";
        }
        notices.severe("log_parties_unreadable", UNREADABLE, error,
                "ERROR", safeMessage(error),
                "ASIDE", asideText);
        return new LoadResult(Status.FAILED, List.of(), Map.of(), aside);
    }

    /** Same fallback as {@code NativeBuildBackupService#moveAtomically}: atomic replace, else plain replace. */
    private static void moveAtomically(Path source, Path destination) throws IOException {
        try {
            moveOnce(source, destination);
        } catch (IOException first) {
            // Windows holds locks on files another thread or scanner is reading;
            // a short backoff clears most of them before we give up.
            for (int attempt = 0; attempt < 4; attempt++) {
                try {
                    Thread.sleep(10L * (attempt + 1));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw first;
                }
                try {
                    moveOnce(source, destination);
                    return;
                } catch (IOException retry) {
                    first.addSuppressed(retry);
                }
            }
            throw first;
        }
    }

    private static void moveOnce(Path source, Path destination) throws IOException {
        try {
            Files.move(source, destination,
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException atomicFailure) {
            Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String safeMessage(Throwable error) {
        if (error == null) return "unknown";
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    private static Notices silent() {
        return new Notices() {
            @Override
            public void severe(String key, String fallback, Throwable error, String... kv) { }

            @Override
            public void warning(String key, String fallback, String... kv) { }
        };
    }
}
