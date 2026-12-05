package com.codementor.ui;

import com.codementor.review.ReviewContext;
import com.codementor.review.ReviewSession;
import com.codementor.review.FeedbackType;
import com.codementor.review.ReviewMode;
import com.codementor.review.ReviewResult;
import com.codementor.review.Suggestion;
import com.codementor.review.VerificationResult;
import com.codementor.review.VerificationStatus;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.util.ui.AsyncProcessIcon;

import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import com.intellij.ui.components.JBLabel;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;

public class MentorToolWindowPanelTest extends LightPlatformTestCase {

    public void testNextStepShowsTaskWithoutErrorCertaintyOrModificationVerification() throws Throwable {
        EdtTestUtil.runInEdtAndWait(() -> {
            ReviewSession session = ReviewSession.getInstance(getProject());
            session.reset();
            MentorToolWindowPanel panel = new MentorToolWindowPanel(getProject());
            try {
                assertTrue(descendants(panel, JButton.class).stream()
                        .anyMatch(button -> "下一步怎么写".equals(button.getText())));
                assertTrue(descendants(panel, JButton.class).stream()
                        .anyMatch(button -> "带着问题问导师…".equals(button.getText())));
                session.startRequest(context().withReviewMode(ReviewMode.NEXT_STEP), "next");
                session.succeed("next", new ReviewResult("先明确输入输出", List.of(
                        new Suggestion.Builder().id("S1").category(Suggestion.Category.JAVA_USAGE)
                                .certainty(Suggestion.Certainty.MEDIUM).title("写出输入输出")
                                .evidence("void run() {}").hint("预期是什么？")
                                .nextStep("写一行契约注释").verificationCriteria("能说明边界行为")
                                .selfCheckQuestion("空输入怎么办？").build())));
                assertTrue(descendants(panel, JBLabel.class).stream()
                        .anyMatch(label -> label.getText() != null && label.getText().startsWith("编码任务 · ")));
                assertTrue(descendants(panel, JButton.class).stream()
                        .anyMatch(button -> "继续编码指导".equals(button.getText())));
                assertTrue(descendants(panel, JButton.class).stream()
                        .anyMatch(button -> "问导师…".equals(button.getText()) && button.isVisible()));
                assertFalse(descendants(panel, JButton.class).stream()
                        .anyMatch(button -> "我改好了，验证".equals(button.getText())));
                assertTrue(descendants(panel, JCheckBox.class).stream()
                        .noneMatch(box -> "只看待处理".equals(box.getText())));
            } finally {
                panel.dispose();
                session.reset();
            }
        });
    }

    public void testHeadingsScaleWithTheIdeFontInsteadOfFixedPointSizes() throws Throwable {
        EdtTestUtil.runInEdtAndWait(() -> {
            java.awt.Font original = javax.swing.UIManager.getFont("Label.font");
            ReviewSession session = ReviewSession.getInstance(getProject());
            session.reset();
            try {
                // Simulate IDE zoom / Linux HiDPI: the IDE label font doubles.
                javax.swing.UIManager.put("Label.font",
                        new javax.swing.plaf.FontUIResource(original.getName(), java.awt.Font.PLAIN, original.getSize() * 2));
                float label = com.intellij.util.ui.JBUI.Fonts.label().getSize2D();
                assertEquals(original.getSize() * 2f, label, 0.01f);
                MentorToolWindowPanel panel = new MentorToolWindowPanel(getProject());
                try {
                    JTextArea header = descendants(panel, JTextArea.class).stream()
                            .filter(area -> "当前学习目标".equals(area.getAccessibleContext().getAccessibleName()))
                            .findFirst().orElseThrow();
                    assertTrue(header.getFont().isBold());
                    assertEquals("heading stays 3pt above the zoomed label font",
                            label + com.intellij.ui.scale.JBUIScale.scale(3f), header.getFont().getSize2D(), 0.01f);
                    assertTrue("the old fixed 16pt heading would be smaller than body text here",
                            header.getFont().getSize2D() > 16f);
                } finally {
                    panel.dispose();
                }
                assertEquals(label - com.intellij.ui.scale.JBUIScale.scale(2f), MentorUi.labelFont(-2, false).getSize2D(), 0.01f);
                assertEquals(label, MentorUi.labelFont(0, true).getSize2D(), 0.01f);
            } finally {
                javax.swing.UIManager.put("Label.font", original);
                session.reset();
            }
        });
    }

    public void testSidebarActionsWithoutAJavaEditorExplainWhatToDo() throws Throwable {
        List<String> dialogs = new ArrayList<>();
        com.intellij.openapi.ui.TestDialog previous = com.intellij.openapi.ui.TestDialogManager.setTestDialog(message -> {
            dialogs.add(message);
            return com.intellij.openapi.ui.Messages.OK;
        });
        EdtTestUtil.runInEdtAndWait(() -> {
            ReviewSession session = ReviewSession.getInstance(getProject());
            session.reset();
            MentorToolWindowPanel panel = new MentorToolWindowPanel(getProject());
            try {
                JButton nextStep = descendants(panel, JButton.class).stream()
                        .filter(button -> "下一步怎么写".equals(button.getText())).findFirst().orElseThrow();
                nextStep.doClick();
                assertEquals("a click with no editor is never a silent no-op", 1, dialogs.size());
                assertTrue(dialogs.get(0), dialogs.get(0).contains("请先在编辑器中打开一个 Java 文件"));
                assertNotSame(com.codementor.review.ReviewStatus.REQUESTING, session.getStatus());
            } finally {
                panel.dispose();
                session.reset();
                com.intellij.openapi.ui.TestDialogManager.setTestDialog(previous);
            }
        });
    }

    public void testProgressAndPendingFilterFollowFeedbackVerificationAndNewReview() throws Throwable {
        EdtTestUtil.runInEdtAndWait(() -> {
            ReviewSession session = ReviewSession.getInstance(getProject());
            session.reset();
            MentorToolWindowPanel panel = new MentorToolWindowPanel(getProject());
            try {
                session.startRequest(context(), "r1");
                List<Suggestion> suggestions = List.of(suggestion("S1", Suggestion.Certainty.HIGH),
                        suggestion("S2", Suggestion.Certainty.MEDIUM), suggestion("S3", Suggestion.Certainty.LOW));
                session.succeed("r1", suggestions);
                assertEquals(3, descendants(panel, SuggestionCardPanel.class).size());
                session.markExplanationViewed("S1");
                session.toggleExplanation("S1");
                assertTrue(progressText(panel).contains("已读讲解 1/3"));
                session.toggleExplanation("S1");
                assertTrue(progressText(panel).contains("已读讲解 1/3"));

                descendants(panel, JCheckBox.class).get(0).doClick();
                assertEquals(2, descendants(panel, SuggestionCardPanel.class).size());
                session.setFeedback("S1", FeedbackType.FALSE_POSITIVE);
                assertEquals(1, descendants(panel, SuggestionCardPanel.class).size());
                session.startVerification("S2", "verify");
                session.completeVerification("S2", "verify",
                        new VerificationResult(VerificationStatus.RESOLVED, "fixed", ""));
                assertEquals(0, descendants(panel, SuggestionCardPanel.class).size());
                assertTrue(progressText(panel).contains("已解决 1  ·  待处理 0"));
                session.invalidateCompletedVerifications();
                assertEquals(1, descendants(panel, SuggestionCardPanel.class).size());
                session.startRequest(context(), "r2");
                session.succeed("r2", suggestions);
                assertFalse(descendants(panel, JCheckBox.class).get(0).isSelected());
                assertEquals(3, descendants(panel, SuggestionCardPanel.class).size());
                assertTrue(progressText(panel).contains("已读讲解 0/3"));
            } finally {
                panel.dispose();
                session.reset();
            }
        });
    }

    public void testNarrowSidebarKeepsActionsInsideTheirContainers() throws Throwable {
        EdtTestUtil.runInEdtAndWait(() -> {
            ReviewSession session = ReviewSession.getInstance(getProject());
            session.reset();
            MentorToolWindowPanel panel = new MentorToolWindowPanel(getProject());
            try {
                layoutAt(panel, 320, 900);
                assertActionsFit(panel);
                savePreview(panel, "welcome");
                session.startRequest(context(), "layout");
                session.succeed("layout", List.of(suggestion("S1", Suggestion.Certainty.HIGH)));
                session.markExplanationViewed("S1");
                session.toggleExplanation("S1");
                for (int width : new int[]{280, 360, 520}) {
                    layoutAt(panel, width, 1100);
                    savePreview(panel, "review-" + width);
                    assertActionsFit(panel);
                    JScrollPane scroll = descendants(panel, JScrollPane.class).get(0);
                    assertEquals(scroll.getViewport().getWidth(), scroll.getViewport().getView().getWidth());
                }
                layoutAt(panel, 360, 1100);
                savePreview(panel, "review");
            } finally {
                panel.dispose();
                session.reset();
            }
        });
    }

    private static Suggestion suggestion(String id, Suggestion.Certainty certainty) {
        return new Suggestion.Builder().id(id).certainty(certainty)
                .category(Suggestion.Category.CORRECTNESS)
                .title("资源使用完成后，需要确保异常路径也能正确关闭连接")
                .knowledgePoint("资源管理")
                .evidence("Connection connection = dataSource.getConnection();")
                .hint("如果查询中途抛出异常，连接还能被关闭吗？")
                .nextStep("尝试使用 try-with-resources 管理连接的生命周期。")
                .explanation("将连接放进 try 的资源声明中，离开代码块时 Java 会自动调用 close。")
                .verificationCriteria("正常和异常路径都释放资源。")
                .example("try (Connection connection = dataSource.getConnection()) {\n    query(connection);\n}")
                .selfCheckQuestion("查询抛出异常后，close 还会执行吗？").build();
    }

    private static String progressText(Component panel) {
        return descendants(panel, JTextArea.class).stream().map(JTextArea::getText)
                .filter(text -> text.startsWith("本次学习 ·")).findFirst().orElseThrow();
    }

    private static void layoutAt(Container panel, int width, int height) {
        panel.setSize(new Dimension(width, height));
        // Swing validates top-down; a second pass propagates newly wrapped preferred heights.
        for (int i = 0; i < 5; i++) layoutTree(panel);
    }

    private static void layoutTree(Container parent) {
        parent.invalidate();
        parent.doLayout();
        for (Component child : parent.getComponents()) {
            if (child instanceof Container container) layoutTree(container);
        }
    }

    private static void assertActionsFit(Component panel) {
        for (JButton button : descendants(panel, JButton.class)) {
            if (!button.isVisible() || !(button.getParent().getLayout() instanceof WrapLayout)) continue;
            assertTrue(button.getText() + " exceeds row height",
                    button.getY() >= 0 && button.getY() + button.getHeight() <= button.getParent().getHeight());
            assertTrue(button.getText() + " exceeds row width: " + button.getBounds()
                            + " parent " + button.getParent().getBounds(),
                    button.getX() >= 0 && button.getX() + button.getWidth() <= button.getParent().getWidth());
        }
    }

    private static void savePreview(Component panel, String name) {
        try {
            Path directory = Path.of("build", "reports", "ui-preview");
            Files.createDirectories(directory);
            BufferedImage image = new BufferedImage(panel.getWidth(), panel.getHeight(), BufferedImage.TYPE_INT_RGB);
            var graphics = image.createGraphics();
            try {
                panel.printAll(graphics);
            } finally {
                graphics.dispose();
            }
            ImageIO.write(image, "png", directory.resolve(name + ".png").toFile());
        } catch (java.io.IOException error) {
            throw new AssertionError("Could not render sidebar preview", error);
        }
    }

    public void testCompactActivityIndicatorFollowsSessionLifecycle() throws Throwable {
        ReviewSession session = ReviewSession.getInstance(getProject());
        AtomicReference<MentorToolWindowPanel> panelRef = new AtomicReference<>();
        EdtTestUtil.runInEdtAndWait(() -> {
            session.reset();
            panelRef.set(new MentorToolWindowPanel(getProject()));
        });
        MentorToolWindowPanel panel = panelRef.get();
        AsyncProcessIcon indicator = descendants(panel, AsyncProcessIcon.class).get(0);
        try {
            assertFalse(indicator.isRunning());
            assertTrue("indicator should stay compact",
                    indicator.getPreferredSize().width <= 24
                            && indicator.getPreferredSize().height <= 24);

            EdtTestUtil.runInEdtAndWait(() ->
                    session.startRequest(context(), "review"));
            // 无头测试组件未挂到可显示窗口，IntelliJ 的 Animator 会自动暂停；
            // 工具提示仍能验证面板已切换到忙碌显示契约。
            assertEquals(
                    "CodeMentor 正在处理导师请求或本地学习数据",
                    indicator.getToolTipText());

            EdtTestUtil.runInEdtAndWait(() ->
                    session.fail("review", "failed"));
            assertEquals(
                    "CodeMentor 当前没有后台任务",
                    indicator.getToolTipText());
        } finally {
            EdtTestUtil.runInEdtAndWait(panel::dispose);
        }
        assertTrue(indicator.isDisposed());
    }

    private static ReviewContext context() {
        return new ReviewContext(
                "src/Demo.java",
                "Demo#run",
                "void run() {}",
                "class Demo { void run() {} }",
                false,
                1L,
                "fingerprint",
                0,
                13);
    }

    private static <T extends Component> List<T> descendants(
            Component root, Class<T> type) {
        List<T> matches = new ArrayList<>();
        collectDescendants(root, type, matches);
        return matches;
    }

    private static <T extends Component> void collectDescendants(
            Component component, Class<T> type, List<T> matches) {
        if (type.isInstance(component)) matches.add(type.cast(component));
        if (!(component instanceof Container container)) return;
        for (Component child : container.getComponents()) {
            collectDescendants(child, type, matches);
        }
    }
}
