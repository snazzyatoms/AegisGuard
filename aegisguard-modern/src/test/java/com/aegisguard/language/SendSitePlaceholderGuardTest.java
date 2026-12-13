package com.aegisguard.language;

import net.bytebuddy.jar.asm.ClassReader;
import net.bytebuddy.jar.asm.ClassVisitor;
import net.bytebuddy.jar.asm.MethodVisitor;
import net.bytebuddy.jar.asm.Opcodes;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #201 — recurrence guard for raw {@code {TOKEN}} leaks: walks the compiled
 * classes and, for every call into a shared message path that supplies no
 * placeholders (no-vars overload, or a varargs call that builds an empty
 * String[]), inspects the string constants pushed just before the call. If
 * one is a pack key whose text carries a token — or is itself text carrying a
 * token — the call prints the token literally.
 *
 * Vars-supplying overloads ({@code Map} or non-empty {@code String...} args)
 * are trusted; their keys are pinned by {@link PlaceholderContractTest}.
 * Local per-GUI {@code tr}/{@code send} helpers are deliberately not matched:
 * they post-process with {@code .replace()} chains of their own.
 */
class SendSitePlaceholderGuardTest {

    private static final Path CLASSES = Path.of("target/classes");
    private static final Path LANG_ROOT = Path.of("src/main/resources/lang/modern_english");
    private static final Pattern TOKEN = Pattern.compile("\\{[A-Z0-9_]+}");

    private static final String GUI_MANAGER = "com/aegisguard/gui/GUIManager";
    private static final String MESSAGES = "com/aegisguard/util/MessagesUtil";
    private static final String COMMAND_BASE = "com/aegisguard/commands/CommandBase";
    private static final String LOG = "com/aegisguard/util/Log";

    /** How many LDCs back to look for the key/fallback constants. */
    private static final int LDC_WINDOW = 10;

    private static final Set<String> LOG_LEVELS = Set.of("fine", "info", "warn", "severe");

    /**
     * Sites allowed to sit on a no-vars call with a token-carrying constant —
     * the token-bearing text is produced or resolved dynamically elsewhere.
     */
    private static final Set<String> ALLOWLIST = Set.of();

    @Test
    void noVarsSendSitesNeverPassTokenCarryingKeysOrFallbacks() throws Exception {
        Map<String, String> pack = loadPack();
        List<String> violations = new ArrayList<>();

        List<Path> classFiles;
        try (Stream<Path> stream = Files.walk(CLASSES)) {
            classFiles = stream.filter(p -> p.toString().endsWith(".class")).toList();
        }

        // Pass 1: map each AegisGuard class to its superclass so CommandBase
        // subclasses resolve for sendKey calls regardless of receiver type.
        Map<String, String> supers = new HashMap<>();
        for (Path classFile : classFiles) {
            try (InputStream in = Files.newInputStream(classFile)) {
                ClassReader reader = new ClassReader(in);
                String internalName = reader.getClassName();
                if (internalName.startsWith("com/aegisguard/")) {
                    supers.put(internalName, reader.getSuperName());
                }
            }
        }

        for (Path classFile : classFiles) {
            String internalName = CLASSES.relativize(classFile).toString()
                    .replace('\\', '/').replaceAll("\\.class$", "");
            if (!internalName.startsWith("com/aegisguard/")) continue;
            scanClass(classFile, internalName, supers, pack, violations);
        }

        assertTrue(violations.isEmpty(),
                "no-vars message sites pass token-carrying constants:\n" + String.join("\n", violations));
    }

    private void scanClass(Path classFile, String internalName, Map<String, String> supers,
                           Map<String, String> pack, List<String> violations) throws Exception {
        try (InputStream in = Files.newInputStream(classFile)) {
            new ClassReader(in).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String descriptor,
                                                 String signature, String[] exceptions) {
                    String ownerSimple = internalName.substring(internalName.lastIndexOf('/') + 1);
                    String site = ownerSimple + "." + name;
                    return new MethodVisitor(Opcodes.ASM9) {
                        private final Deque<String> recentLdc = new ArrayDeque<>();
                        private boolean pendingZero;
                        private boolean emptyVarargs;

                        private void noteInsn() {
                            pendingZero = false;
                        }

                        @Override
                        public void visitLdcInsn(Object value) {
                            if (value instanceof String s) {
                                recentLdc.addLast(s);
                                if (recentLdc.size() > LDC_WINDOW) recentLdc.pollFirst();
                            }
                            noteInsn();
                        }

                        @Override
                        public void visitInsn(int opcode) {
                            pendingZero = (opcode == Opcodes.ICONST_0);
                        }

                        @Override
                        public void visitIntInsn(int opcode, int operand) { noteInsn(); }

                        @Override
                        public void visitTypeInsn(int opcode, String type) {
                            if (opcode == Opcodes.ANEWARRAY && "java/lang/String".equals(type) && pendingZero) {
                                emptyVarargs = true;
                            }
                            noteInsn();
                        }

                        @Override
                        public void visitVarInsn(int opcode, int varIndex) { noteInsn(); }

                        @Override
                        public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
                            noteInsn();
                        }

                        @Override
                        public void visitJumpInsn(int opcode, net.bytebuddy.jar.asm.Label label) {
                            noteInsn();
                        }

                        @Override
                        public void visitInvokeDynamicInsn(String name, String descriptor,
                                                           net.bytebuddy.jar.asm.Handle handle,
                                                           Object... args) {
                            noteInsn();
                        }

                        @Override
                        public void visitMethodInsn(int opcode, String owner, String name,
                                                    String descriptor, boolean isInterface) {
                            try {
                                boolean flaggedCall = false;
                                boolean throwableAutoFillsError = false;

                                if (GUI_MANAGER.equals(owner)
                                        && name.equals("tr")
                                        && descriptor.equals("(Lorg/bukkit/entity/Player;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;")) {
                                    flaggedCall = true;
                                } else if (MESSAGES.equals(owner)
                                        && name.equals("send")
                                        && descriptor.equals("(Lorg/bukkit/command/CommandSender;Ljava/lang/String;)V")) {
                                    flaggedCall = true;
                                } else if (MESSAGES.equals(owner)
                                        && name.equals("send")
                                        && descriptor.equals("(Lorg/bukkit/command/CommandSender;Ljava/lang/String;[Ljava/lang/String;)V")
                                        && emptyVarargs) {
                                    flaggedCall = true;
                                } else if (name.equals("sendKey")
                                        && descriptor.equals("(Lorg/bukkit/command/CommandSender;Ljava/lang/String;Ljava/lang/String;)V")
                                        && extendsCommandBase(owner, supers)) {
                                    flaggedCall = true;
                                } else if (LOG.equals(owner)
                                        && LOG_LEVELS.contains(name)
                                        && descriptor.endsWith("[Ljava/lang/String;)V")
                                        && emptyVarargs) {
                                    flaggedCall = true;
                                    throwableAutoFillsError = descriptor.contains("Ljava/lang/Throwable;");
                                }
                                if (!flaggedCall) return;
                                if (isAllowlisted(ownerSimple, name)) return;

                                for (String ldc : recentLdc) {
                                    String packText = pack.get(ldc);
                                    String flagged = null;
                                    if (packText != null) {
                                        if (hasUnresolvedToken(packText, throwableAutoFillsError)) {
                                            flagged = "key '" + ldc + "'";
                                        }
                                    } else if (hasUnresolvedToken(ldc, throwableAutoFillsError)) {
                                        flagged = "text: " + abbreviate(ldc);
                                    }
                                    if (flagged != null) {
                                        violations.add(site + " calls " + owner + "." + name + descriptor
                                                + " with " + flagged + " but supplies no vars");
                                    }
                                }
                            } finally {
                                emptyVarargs = false;
                                pendingZero = false;
                                recentLdc.clear();
                            }
                        }
                    };
                }
            }, ClassReader.SKIP_FRAMES);
        }
    }

    private static boolean extendsCommandBase(String owner, Map<String, String> supers) {
        for (String cur = owner; cur != null; cur = supers.get(cur)) {
            if (COMMAND_BASE.equals(cur)) return true;
        }
        return false;
    }

    /** True when the text still carries a token the call won't fill. */
    private static boolean hasUnresolvedToken(String text, boolean throwableAutoFillsError) {
        java.util.regex.Matcher m = TOKEN.matcher(text);
        while (m.find()) {
            if (throwableAutoFillsError && "{ERROR}".equals(m.group())) continue;
            return true;
        }
        return false;
    }

    private static boolean isAllowlisted(String ownerSimple, String method) {
        for (String entry : ALLOWLIST) {
            int dot = entry.lastIndexOf('.');
            String cls = entry.substring(0, dot);
            String m = entry.substring(dot + 1);
            if (ownerSimple.equals(cls) && (method.equals(m) || method.startsWith("lambda$" + m))) {
                return true;
            }
        }
        return false;
    }

    private static String abbreviate(String s) {
        return s.length() <= 60 ? s : s.substring(0, 57) + "...";
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> loadPack() throws Exception {
        Map<String, String> flattened = new HashMap<>();
        Yaml yaml = new Yaml();
        for (String bundle : List.of("guis.yml", "system.yml", "upgrades.yml", "expansions.yml")) {
            Object loaded = yaml.load(Files.readString(LANG_ROOT.resolve(bundle)));
            flatten("", (Map<String, Object>) loaded, flattened);
        }
        return flattened;
    }

    @SuppressWarnings("unchecked")
    private void flatten(String prefix, Map<String, Object> source, Map<String, String> target) {
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            String key = prefix.isEmpty() ? entry.getKey() : prefix + "." + entry.getKey();
            if (entry.getValue() instanceof Map<?, ?> nested) {
                flatten(key, (Map<String, Object>) nested, target);
            } else {
                target.put(key, String.valueOf(entry.getValue()));
            }
        }
    }
}
