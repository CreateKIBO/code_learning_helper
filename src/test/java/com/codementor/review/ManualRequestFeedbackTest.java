package com.codementor.review;

import com.codementor.settings.CodeMentorSettings;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase;

import java.util.ArrayList;
import java.util.List;

/** A manual request with reviews switched off explains itself; a save-triggered one stays silent. */
public class ManualRequestFeedbackTest extends LightJavaCodeInsightFixtureTestCase {
    private final List<String> dialogs = new ArrayList<>();
    private TestDialog previous;
    private boolean reviewWasEnabled;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        reviewWasEnabled = CodeMentorSettings.getInstance().isReviewEnabled();
        previous = TestDialogManager.setTestDialog(message -> {
            dialogs.add(message);
            return Messages.NO;
        });
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            TestDialogManager.setTestDialog(previous);
            CodeMentorSettings.getInstance().setReviewEnabled(reviewWasEnabled);
            ReviewSession.getInstance(getProject()).reset();
        } finally {
            super.tearDown();
        }
    }

    public void testManualRequestWithReviewsOffIsExplainedInsteadOfIgnored() {
        CodeMentorSettings.getInstance().setReviewEnabled(false);
        var file = myFixture.configureByText("Demo.java", "class Demo { void run() { int <caret>x = 1; } }");
        ReviewSession session = ReviewSession.getInstance(getProject());
        ReviewStatus before = session.getStatus();

        ReviewCoordinator.getInstance(getProject())
                .review(myFixture.getEditor(), file, ReviewCoordinator.Trigger.MANUAL, ReviewMode.REVIEW, "");
        assertEquals(1, dialogs.size());
        assertTrue(dialogs.get(0), dialogs.get(0).contains("已在设置中关闭"));
        assertTrue(dialogs.get(0).contains("没有发送任何请求"));
        assertEquals("nothing started", before, session.getStatus());

        ReviewCoordinator.getInstance(getProject())
                .review(myFixture.getEditor(), file, ReviewCoordinator.Trigger.SAVE, ReviewMode.REVIEW, "");
        assertEquals("a save-triggered review never opens a dialog", 1, dialogs.size());

        assertFalse(ReviewCoordinator.confirmEnabledForManualRequest(getProject()));
        CodeMentorSettings.getInstance().setReviewEnabled(true);
        int shown = dialogs.size();
        assertTrue(ReviewCoordinator.confirmEnabledForManualRequest(getProject()));
        assertEquals("enabled: no dialog", shown, dialogs.size());
    }
}
