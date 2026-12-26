package com.codementor.context;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Mentor routing and coordinators must load without optional Java PSI classes. */
class MentorArchitectureBoundaryTest {
    private static final List<String> GUARDED = List.of(
            "src/main/java/com/codementor/context/TextContextExtractor.java",
            "src/main/java/com/codementor/context/MentorContextExtractor.java",
            "src/main/java/com/codementor/review/ReviewCoordinator.java",
            "src/main/java/com/codementor/review/VerificationCoordinator.java",
            "src/main/java/com/codementor/review/FollowUpCoordinator.java",
            "src/main/java/com/codementor/review/ExpiryWatcher.java",
            "src/main/java/com/codementor/action/AbstractMentorAction.java",
            "src/main/java/com/codementor/action/MentorTargets.java",
            "src/main/java/com/codementor/action/ReviewAction.java",
            "src/main/java/com/codementor/action/ExplainAction.java",
            "src/main/java/com/codementor/action/NextStepAction.java",
            "src/main/java/com/codementor/action/AskAction.java",
            "src/main/java/com/codementor/model/PromptBuilder.java",
            "src/main/java/com/codementor/model/MultilangMentorPrompts.java",
            "src/main/java/com/codementor/model/ModelProtocol.java",
            "src/main/java/com/codementor/model/ZhiPuModelClient.java",
            "src/main/java/com/codementor/ui/MentorToolWindowFactory.java",
            "src/main/java/com/codementor/ui/MentorToolWindowPanel.java",
            "src/main/java/com/codementor/ui/MentorResultViewBuilder.java",
            "src/main/java/com/codementor/ui/MentorExerciseCardBuilder.java",
            "src/main/java/com/codementor/ui/CourseNotesPane.java",
            "src/main/java/com/codementor/ui/CourseCatalogController.java",
            "src/main/java/com/codementor/player/PlayerEditorBridge.java",
            "src/main/java/com/codementor/ui/EditorLocator.java",
            "src/main/java/com/codementor/context/EvidenceLocator.java",
            "src/main/java/com/codementor/privacy/OutboundRequestGuard.java",
            "src/main/java/com/codementor/privacy/SendPreviewFormatter.java",
            "src/main/java/com/codementor/privacy/MaskedReviewPayload.java");

    private static final List<String> JAVA_PSI = List.of(
            "com.intellij.psi.PsiJavaFile",
            "com.intellij.psi.PsiMethod",
            "com.intellij.psi.PsiClass",
            "com.intellij.psi.PsiAnnotation",
            "com.intellij.psi.PsiField",
            "com.intellij.psi.PsiImportList",
            "com.intellij.psi.PsiJavaCodeReferenceElement",
            "com.intellij.psi.PsiModifierList",
            "com.intellij.psi.PsiParameter",
            "com.intellij.psi.PsiParameterList",
            "com.intellij.psi.PsiReferenceExpression",
            "com.intellij.psi.PsiReferenceList",
            "com.intellij.psi.PsiClassType",
            "com.intellij.psi.PsiType");

    @Test
    void guardedSourcesDoNotImportOptionalJavaPsi() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (String relative : GUARDED) {
            Path file = Path.of(relative);
            assertTrue(Files.isRegularFile(file), relative);
            String text = Files.readString(file);
            for (String type : JAVA_PSI) {
                if (text.contains("import " + type) || text.contains(type + ";")) {
                    offenders.add(relative + " -> " + type);
                }
            }
        }
        assertEquals(List.of(), offenders);
    }
}
