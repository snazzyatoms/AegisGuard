package com.aegisguard;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lint guard (#165): no production file may catch {@code Throwable} — that
 * swallows {@link Error}s (OOM, linkage, stack overflow) along with real
 * exceptions. Best-effort work routes through {@code util.Safe} (which catches
 * {@code RuntimeException} only) or narrows to {@code Exception} and notes via
 * {@code Safe.note}.
 */
class CatchSwallowContractTest {

    private static final Path SRC = Path.of("src/main/java");

    @Test
    void noProductionFileCatchesThrowable() throws IOException {
        try (Stream<Path> files = Files.walk(SRC)) {
            List<String> violations = files
                    .filter(p -> p.toString().endsWith(".java"))
                    .flatMap(p -> {
                        try {
                            String src = Files.readString(p);
                            if (!src.contains("catch (Throwable")) return Stream.empty();
                            return Stream.of(p.getFileName().toString());
                        } catch (IOException e) {
                            return Stream.of(p + " unreadable: " + e);
                        }
                    })
                    .toList();
            assertTrue(violations.isEmpty(),
                    "catch (Throwable) sites remain — narrow to Exception or route through Safe: " + violations);
        }
    }
}
