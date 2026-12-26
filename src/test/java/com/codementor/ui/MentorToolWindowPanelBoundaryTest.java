package com.codementor.ui;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The mentor tab must open without the Java plugin, and must not name Java scanner classes. */
class MentorToolWindowPanelBoundaryTest {
    @Test
    void panelAndFactoryDoNotReferenceJavaProjectScannerTypes() throws Exception {
        String panel = Files.readString(Path.of("src/main/java/com/codementor/ui/MentorToolWindowPanel.java"));
        String factory = Files.readString(Path.of("src/main/java/com/codementor/ui/MentorToolWindowFactory.java"));
        String plugin = Files.readString(Path.of("src/main/resources/META-INF/plugin.xml"));
        String javaXml = Files.readString(Path.of("src/main/resources/META-INF/codementor-java.xml"));

        assertFalse(panel.contains("ProjectKnowledgeService"));
        assertFalse(panel.contains("ProjectScanner"));
        assertFalse(panel.contains("ProjectKnowledgeDialogs"));
        assertTrue(panel.contains("SourceLanguages.javaAvailable()"));
        assertTrue(panel.contains("JavaMentorSupport.open"));
        assertFalse(factory.contains("javaAvailable"));
        assertTrue(factory.contains("new MentorToolWindowPanel"));

        assertTrue(plugin.contains("id=\"CodeMentor.ReviewCurrent\""));
        assertTrue(plugin.contains("id=\"CodeMentor.ExplainCurrent\""));
        assertTrue(plugin.contains("id=\"CodeMentor.NextStep\""));
        assertTrue(plugin.contains("id=\"CodeMentor.AskMentor\""));
        assertFalse(javaXml.contains("CodeMentor.ReviewCurrent"));
        assertTrue(javaXml.contains("SaveReviewListener"));
    }
}
