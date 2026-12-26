package com.codementor.context;

import com.codementor.lang.SourceLanguages;
import com.codementor.review.ReviewContext;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.util.Computable;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase;

/** Routing: Java stays on the PSI extractor; Python uses the text extractor; other files return null. */
public class MentorContextExtractorTest extends LightJavaCodeInsightFixtureTestCase {
    public void testJavaFileKeepsPsiMethodIdentity() {
        var file = myFixture.configureByText("Demo.java", """
                class Demo {
                    void run() {
                        int <caret>x = 1;
                    }
                }
                """);
        ReviewContext context = extract(file);
        assertNotNull(context);
        assertTrue(context.isJava());
        assertEquals("", context.getSourceLanguage());
        assertTrue(context.getTargetName().contains("run"));
        assertFalse(context.getTargetIdentity().isBlank());
        assertTrue(context.getMethodStart() >= 0);
    }

    public void testPythonFileUsesTextExtractor() {
        var file = myFixture.configureByText("cart.py", """
                def load():
                    return 1<caret>
                """);
        ReviewContext context = extract(file);
        assertNotNull(context);
        assertEquals(SourceLanguages.PYTHON, context.getSourceLanguage());
        assertEquals("load", context.getTargetName());
        assertTrue(context.getTargetIdentity().startsWith("Python:load:"));
        assertTrue(context.getMethodStart() >= 0);
    }

    public void testUnsupportedFileReturnsNull() {
        var file = myFixture.configureByText("notes.txt", "hello <caret>world");
        assertNull(extract(file));
    }

    private ReviewContext extract(com.intellij.psi.PsiFile file) {
        return ApplicationManager.getApplication().runReadAction(
                (Computable<ReviewContext>) () -> MentorContextExtractor.extract(
                        getProject(),
                        ContextTarget.capture(myFixture.getEditor(), null),
                        file));
    }
}
