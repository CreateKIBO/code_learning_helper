package com.codementor.action;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.event.EditorFactoryEvent;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Regression test verifying {@link LastEditTracker} never retains closed documents in the Disposer tree. */
public class LastEditTrackerTest extends LightJavaCodeInsightFixtureTestCase {

    public void testClosingEditorDisposesPerDocumentRegistration() {
        Disposable parent = Disposer.newDisposable("LastEditTrackerTest.parent");
        LastEditTracker tracker = new LastEditTracker(parent);
        var psiFile = myFixture.configureByText("TrackerDemo.java", "class TrackerDemo { int x = 1; }");
        Document document = myFixture.getDocument(psiFile);
        Editor editor = EditorFactory.getInstance().createEditor(document, getProject());
        try {
            EditorFactoryEvent event = new EditorFactoryEvent(EditorFactory.getInstance(), editor);
            tracker.editorCreated(event);
            assertEquals(1, tracker.trackedCountForTests());
            Disposable registration = tracker.registrationForTests(document);
            assertNotNull(registration);
            assertFalse(Disposer.isDisposed(registration));

            // Second editor on the same document increments refcount without creating a duplicate registration
            tracker.editorCreated(event);
            assertEquals(1, tracker.trackedCountForTests());
            tracker.editorReleased(event);
            assertEquals(1, tracker.trackedCountForTests());
            assertFalse(Disposer.isDisposed(registration));

            // Closing the last editor removes the document and disposes its Disposer node immediately
            tracker.editorReleased(event);
            assertEquals(0, tracker.trackedCountForTests());
            assertTrue(Disposer.isDisposed(registration));
            assertEquals(-1, LastEditTracker.consumeLastEditOffset(document, document.getModificationStamp()));
        } finally {
            EditorFactory.getInstance().releaseEditor(editor);
            tracker.dispose();
            Disposer.dispose(parent);
        }
    }
}
