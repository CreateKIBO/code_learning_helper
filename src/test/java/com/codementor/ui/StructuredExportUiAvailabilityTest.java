package com.codementor.ui;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Export stays reachable without the Java plugin, and the export core stays free of Swing and Java PSI. */
class StructuredExportUiAvailabilityTest {
    @Test
    void courseAssistantAndMemoryDialogsExposeExportWithoutTheJavaMentorTab() throws Exception {
        String course = Files.readString(Path.of("src/main/java/com/codementor/ui/CourseToolWindowPanel.java"));
        String memoryView = Files.readString(Path.of("src/main/java/com/codementor/ui/LearnerMemoryView.java"));
        String memoryDialog = Files.readString(Path.of("src/main/java/com/codementor/ui/LearnerMemoryDialog.java"));
        String mentor = Files.readString(Path.of("src/main/java/com/codementor/ui/MentorToolWindowPanel.java"));
        String plugin = Files.readString(Path.of("src/main/resources/META-INF/plugin.xml"));
        assertTrue(course.contains("导出学习资料…"));
        assertTrue(memoryView.contains("导出…"));
        assertTrue(memoryDialog.contains("导出学习资料…"));
        assertTrue(mentor.contains("导出学习资料…"));
        assertTrue(mentor.contains("导出复习清单…"), "the original review export stays");
        assertTrue(plugin.contains("optional=\"true\""));
        assertTrue(plugin.contains("com.intellij.java"));
    }

    @Test
    void exportCoreDoesNotDependOnSwingOrJavaPsi() throws Exception {
        Path root = Path.of("src/main/java/com/codementor/learning/export");
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                String text = Files.readString(file);
                assertFalse(text.contains("javax.swing"), file.toString());
                assertFalse(text.contains("com.intellij.psi"), file.toString());
                assertFalse(text.contains("PsiMethod"), file.toString());
            }
        }
        String history = Files.readString(Path.of("src/main/java/com/codementor/history/LearningEventStore.java"));
        assertTrue(history.contains("# CodeMentor 复习清单"));
    }
}
