package com.aegisguard;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Contract pins for #233 — the plugin must stay compilable against the Spigot API.
 * Paper- and Folia-only calls are only legal inside the reflection boundary files
 * ({@code Compat}, {@code FoliaBridge}) or the two Paper-only listeners that are
 * excluded from the {@code -Pspigot-api} build and registered reflectively.
 */
class Issue233SpigotCompatTest {

    private static final Path MAIN = Path.of("src/main/java");

    /** Files allowed to name Paper-only APIs (excluded from the spigot-api compile). */
    private static final List<String> PAPER_ONLY = List.of(
            "PaperMobBoundaryListener.java",
            "PaperTNTPrimeListener.java");

    /** The reflection boundary where every Paper-only surface is bound. */
    private static final List<String> BOUNDARY = List.of(
            "Compat.java",
            "FoliaBridge.java");

    /** Direct calls forbidden outside BOUNDARY + PAPER_ONLY. */
    private static final List<String> FORBIDDEN_CALLS = List.of(
            "Bukkit.getGlobalRegionScheduler(",
            "Bukkit.getRegionScheduler(",
            "Bukkit.getAsyncScheduler(",
            "Bukkit.isOwnedByCurrentRegion(",
            "Bukkit.getOfflinePlayerIfCached(",
            ".teleportAsync(",
            ".getBasePotionType(",
            ".getCommandMap(",
            ".getKnownCommands(",
            ".getScheduler().run(",
            ".getScheduler().runDelayed(",
            ".getScheduler().runAtFixedRate(",
            ".locale(");


    /** Paper-only imports forbidden outside PAPER_ONLY. */
    private static final List<String> FORBIDDEN_IMPORTS = List.of(
            "import io.papermc.paper.",
            "import com.destroystokyo.paper.");

    @Test
    void paperOnlyCallsLiveBehindTheReflectionBoundary() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN)) {
            List<Path> sources = files
                    .filter(p -> p.toString().endsWith(".java"))
                    .sorted()
                    .toList();
            assertTrue(sources.size() > 50, "expected the full main source tree");

            StringBuilder violations = new StringBuilder();
            for (Path file : sources) {
                String name = file.getFileName().toString();
                if (PAPER_ONLY.contains(name) || BOUNDARY.contains(name)) continue;
                String source = read(file);
                for (String call : FORBIDDEN_CALLS) {
                    if (!source.contains(call)) continue;
                    // Every match of a dotted call must go through Compat.*
                    String scrubbed = source.replaceAll(
                            "Compat\\s*" + Pattern.quote(call), "");
                    if (scrubbed.contains(call)) {
                        violations.append(file).append(" calls ").append(call).append('\n');
                    }
                }
                if (!PAPER_ONLY.contains(name)) {
                    for (String imp : FORBIDDEN_IMPORTS) {
                        if (source.contains(imp)) {
                            violations.append(file).append(" imports ").append(imp).append('\n');
                        }
                    }
                }
            }
            if (violations.length() > 0) {
                fail("Paper-only API used outside Compat/FoliaBridge:\n" + violations);
            }
        }
    }

    @Test
    void foliaSchedulersAreReachedReflectively() throws IOException {
        String bridge = read(MAIN.resolve("com/aegisguard/scheduler/FoliaBridge.java"));
        assertTrue(bridge.contains("io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler"),
                "FoliaBridge must bind the global region scheduler by name");
        assertTrue(bridge.contains("getGlobalRegionScheduler"),
                "FoliaBridge must resolve Bukkit.getGlobalRegionScheduler reflectively");

        String scheduler = read(MAIN.resolve("com/aegisguard/scheduler/AegisScheduler.java"));
        for (String forbidden : List.of("import io.papermc.paper",
                "Bukkit.getGlobalRegionScheduler(", "Bukkit.getRegionScheduler(",
                "Bukkit.getAsyncScheduler(", "entity.getScheduler()",
                "Bukkit.isOwnedByCurrentRegion(")) {
            if (scheduler.contains(forbidden)) {
                fail("AegisScheduler must not name " + forbidden + " directly");
            }
        }
        assertTrue(scheduler.contains("FoliaBridge"), "AegisScheduler must dispatch through FoliaBridge");
    }

    @Test
    void spigotApiProfileExistsAndExcludesPaperOnlySources() throws IOException {
        String pom = Files.readString(Path.of("pom.xml"));
        assertTrue(pom.contains("<id>spigot-api</id>"), "pom must declare the spigot-api profile");
        assertTrue(pom.contains("org.spigotmc"), "spigot-api profile must swap the API artifact");
        for (String excluded : PAPER_ONLY) {
            assertTrue(pom.contains(excluded),
                    "spigot-api profile must exclude " + excluded);
        }
        assertTrue(pom.contains("${server.api.artifactId}"),
                "server API dependency must be property-driven");
    }

    @Test
    void paperOnlyListenersStayRegisteredReflectively() throws IOException {
        String main = read(MAIN.resolve("com/aegisguard/AegisGuard.java"));
        for (String listener : PAPER_ONLY) {
            String dotted = "com.aegisguard.protection." + listener.replace(".java", "");
            assertTrue(main.contains(dotted),
                    listener + " must be registered reflectively in AegisGuard");
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
