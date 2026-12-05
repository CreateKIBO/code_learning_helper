package com.codementor.ui;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source-level guards for threading rules that differ across IntelliJ IDEA 2023.1–2026.3.
 *
 * <p>Since 2025.1, runnables queued through the raw Swing queue no longer receive the write-intent lock
 * or IDE modality handling, so UI work that rebuilds panels or opens dialogs must use
 * {@code Application.invokeLater}. Blocking cross-thread waits are never allowed on the EDT.
 */
class ThreadingConventionsTest {
    private static final Pattern RAW_SWING_QUEUE = Pattern.compile(
            "\\b(SwingUtilities|EventQueue)\\.invoke(Later|AndWait)\\s*\\(");
    private static final Pattern BLOCKING_CROSS_THREAD = Pattern.compile(
            "\\b(syncExec|invokeAndWait)\\s*\\(");

    @Test
    void productionCodeSchedulesUiWorkThroughTheIdeQueue() throws IOException {
        List<String> offenders = scan(RAW_SWING_QUEUE);
        assertEquals(List.of(), offenders, "use ApplicationManager.getApplication().invokeLater with a ModalityState");
    }

    @Test
    void noBlockingWaitsBetweenTheEdtAndTheSwtThread() throws IOException {
        List<String> offenders = scan(BLOCKING_CROSS_THREAD);
        assertEquals(List.of(), offenders, "post asynchronously instead of waiting on another UI thread");
    }

    private static List<String> scan(Pattern pattern) throws IOException {
        Path root = Path.of("src", "main", "java");
        assertTrue(Files.isDirectory(root), "run from the project directory");
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                List<String> lines = Files.readAllLines(file);
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i).strip();
                    if (line.startsWith("*") || line.startsWith("//") || line.startsWith("/*")) continue;
                    if (pattern.matcher(line).find()) offenders.add(root.relativize(file) + ":" + (i + 1));
                }
            }
        }
        return offenders;
    }
}
