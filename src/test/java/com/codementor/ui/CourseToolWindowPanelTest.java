package com.codementor.ui;

import com.codementor.course.CourseData;
import com.codementor.course.CourseLibraryCore;
import com.codementor.course.ProjectCourseState;
import com.codementor.course.SharedCourseLibrary;
import com.codementor.player.CoursePlayerService;
import com.codementor.player.PlayerTestSupport;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;

import javax.swing.JButton;
import javax.swing.SwingUtilities;
import javax.swing.JComboBox;
import javax.swing.JTextArea;
import java.awt.Component;
import java.awt.Container;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public class CourseToolWindowPanelTest extends LightPlatformTestCase {
    private static final String VIDEO = "BV12J41137hu";
    private CourseLibraryCore library;
    private CoursePlayerService player;
    private Object host;
    private String courseId;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        library = SharedCourseLibrary.getInstance();
        library.whenLoaded().get(10, TimeUnit.SECONDS);
        player = CoursePlayerService.getInstance();
        host = PlayerTestSupport.installFakeHost(player);
        courseId = "season:" + UUID.randomUUID();
        var course = new CourseData.Course(courseId, "JavaWeb");
        course.lessons.add(new CourseData.Lesson(VIDEO, 10, 1, "数组"));
        course.lessons.add(new CourseData.Lesson(VIDEO, 11, 2, "循环"));
        library.importCourse(course);
        library.recordResume(courseId, VIDEO + ":2", 1_120);
        ProjectCourseState.getInstance(getProject()).setActiveCourseId(courseId);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            PlayerTestSupport.restoreDefaultHost(player);
            library.remove(courseId);
            library.flush().get(10, TimeUnit.SECONDS);
            ProjectCourseState.getInstance(getProject()).removeCourse(courseId);
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        } finally {
            super.tearDown();
        }
    }

    public void testProgressReusesSelectorsAndOnlyVisibleChangesReplaceTheirModels() throws Exception {
        var panel = new CourseToolWindowPanel(getProject());
        try {
            settle();
            var courses = (JComboBox<?>) named(panel, "我的课程");
            var lessons = (JComboBox<?>) named(panel, "课节目录");
            var courseModel = courses.getModel();
            var lessonModel = lessons.getModel();
            lessons.setSelectedIndex(0);
            library.recordResume(courseId, VIDEO + ":2", 1_200);
            settle();
            assertSame(courseModel, courses.getModel());
            assertSame(lessonModel, lessons.getModel());
            assertEquals("playback does not override browsing", 0, lessons.getSelectedIndex());

            library.rename(courseId, "Java 核心");
            settle();
            assertEquals("Java 核心", String.valueOf(courses.getSelectedItem()));
            assertSame(lessonModel, lessons.getModel());
            library.setWatched(courseId, VIDEO + ":1", true);
            settle();
            assertEquals("第 1 集  数组（已看）", String.valueOf(lessons.getSelectedItem()));
        } finally {
            panel.dispose();
        }
    }

    public void testQuestionMemoryIsReadOnlyWhenItsCardIsSelected() throws Exception {
        var panel = new CourseToolWindowPanel(getProject());
        try {
            settle();
            assertNull(library.cachedQuestionMemory(courseId));
            var tab = find(panel, CourseMemoryTab.class);
            ((javax.swing.JTabbedPane) tab.getParent()).setSelectedComponent(tab);
            settle();
            assertNull(library.cachedQuestionMemory(courseId));
            ((javax.swing.JToggleButton) named(panel, "提问记忆")).doClick();
            settle();
            assertNotNull(library.cachedQuestionMemory(courseId));
        } finally {
            panel.dispose();
        }
    }

    public void testDraftFollowsSelectedLessonAndCanBeCleared() throws Exception {
        var panel = new CourseToolWindowPanel(getProject());
        try {
            settle();
            var lessons = (JComboBox<?>) named(panel, "课节目录");
            var question = (JTextArea) named(panel, "向跟课导师提问");
            assertEquals("resume lesson is shown first", 1, lessons.getSelectedIndex());
            lessons.setSelectedIndex(0);
            question.setText("下标为什么从 0 开始？");
            lessons.setSelectedIndex(1);
            assertEquals("", question.getText());
            question.setText("循环何时结束？");
            lessons.setSelectedIndex(0);
            assertEquals("下标为什么从 0 开始？", question.getText());
            question.setText("");
            lessons.setSelectedIndex(1);
            assertEquals("循环何时结束？", question.getText());
            lessons.setSelectedIndex(0);
            assertEquals("", question.getText());
        } finally {
            panel.dispose();
        }
    }

    public void testSharedNotesAppearAndBrowsingNeverInterruptsPlayback() throws Exception {
        library.updateNotes(courseId, VIDEO + ":2", "来自项目 A 的笔记").get(5, TimeUnit.SECONDS).durable().get(5, TimeUnit.SECONDS);
        var first = new CourseToolWindowPanel(getProject());
        var second = new CourseToolWindowPanel(getProject());
        try {
            settle();
            var notes = (JTextArea) named(first, "本集笔记");
            assertEquals("来自项目 A 的笔记", notes.getText());

            ((JButton) named(first, "继续学习")).doClick();
            settle();
            assertEquals(List.of(VIDEO + ":2@1120:load"), PlayerTestSupport.openedLessons(host));

            // Browsing in another panel changes only that panel.
            ((JComboBox<?>) named(second, "课节目录")).setSelectedIndex(0);
            settle();
            assertEquals(1, PlayerTestSupport.openedLessons(host).size());

            // Closing the panel that started playback leaves the IDE-wide player running.
            first.dispose();
            settle();
            assertFalse(PlayerTestSupport.closed(host));
            assertTrue(player.isOpen());
        } finally {
            first.dispose();
            second.dispose();
        }
    }

    public void testNotesTypedInTheTabAreSavedToTheSharedLibrary() throws Exception {
        var panel = new CourseToolWindowPanel(getProject());
        try {
            settle();
            var notes = (JTextArea) named(panel, "本集笔记");
            notes.setText("for 循环的边界");
            ((JComboBox<?>) named(panel, "课节目录")).setSelectedIndex(0);
            settle();
            library.flush().get(5, TimeUnit.SECONDS);
            assertEquals("switching lessons saves pending notes", "for 循环的边界",
                    library.content(courseId, VIDEO + ":2").get(5, TimeUnit.SECONDS).notes());
        } finally {
            panel.dispose();
        }
    }

    public void testRefreshingWhilePlayingReloadsTheLessonThatGainedASubtitle() throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("codementor-refresh");
        java.nio.file.Files.write(dir.resolve("01-IOC.mp4"), new byte[]{1});
        java.nio.file.Files.write(dir.resolve("02-AOP.mp4"), new byte[]{2});
        var media = new com.codementor.player.LocalMediaServer();
        PlayerTestSupport.useInlineLocalMedia(player, media);
        var scan1 = com.codementor.course.LocalCourseSource.scan(List.of(dir), true);
        var local = library.importCourse(com.codementor.course.LocalCourseSource.buildCourse(
                "Spring", scan1.sourceRoot(), true, scan1.lessons()));
        String ioc = local.lessons().get(0).id();
        var panel = new CourseToolWindowPanel(getProject());
        try {
            player.continueLearning(getProject(), local.id(), ioc);
            settle();
            assertEquals(List.of(ioc + "@0:load"), PlayerTestSupport.openedLessons(host));

            // A subtitle appears next to the playing video; the learner refreshes the folder.
            java.nio.file.Files.writeString(dir.resolve("01-IOC.srt"), "1\n00:00:01,000 --> 00:00:02,000\n控制反转\n");
            var before = library.course(local.id());
            var scan2 = com.codementor.course.LocalCourseSource.scan(List.of(dir), true);
            library.importCourse(com.codementor.course.LocalCourseSource.buildCourse(
                    "Spring", scan2.sourceRoot(), true, scan2.lessons()));
            var running = panel.importDiscoveredSubtitles(local.id(),
                    com.codementor.course.LocalCourseSource.subtitlesToImportOnRefresh(before, scan2.lessons()), "已刷新 2 集本地课程");
            assertEquals("feedback while the import runs", "已刷新 2 集本地课程，正在导入 1 个字幕…", panel.statusTextForTests());
            running.get(10, TimeUnit.SECONDS);
            settle();

            assertEquals("已刷新 2 集本地课程，自动导入 1 个字幕。", panel.statusTextForTests());
            List<String> opened = PlayerTestSupport.openedLessons(host);
            assertEquals("the playing lesson reloads once with its new subtitle track", 2, opened.size());
            assertEquals(ioc + "@0:load", opened.get(1));
            assertTrue(library.content(local.id(), ioc).get(5, TimeUnit.SECONDS).subtitles().contains("控制反转"));
        } finally {
            panel.dispose();
            library.remove(local.id());
            library.flush().get(10, TimeUnit.SECONDS);
            media.dispose();
        }
    }

    public void testManualCatalogueMistakesPointAtTheFieldAndLine() {
        String good = "https://www.bilibili.com/video/" + VIDEO + "/?p=2";
        assertNull(CourseToolWindowPanel.manualCourseProblem("Java", "", good));
        assertNull(CourseToolWindowPanel.manualCourseProblem("Java", " 3 ", good));

        var title = CourseToolWindowPanel.manualCourseProblem("  ", "", good);
        assertEquals(CourseToolWindowPanel.ManualField.TITLE, title.field());

        var count = CourseToolWindowPanel.manualCourseProblem("Java", "三", good);
        assertEquals(CourseToolWindowPanel.ManualField.PART_COUNT, count.field());
        assertEquals(CourseToolWindowPanel.ManualField.PART_COUNT,
                CourseToolWindowPanel.manualCourseProblem("Java", "-1", good).field());
        var tooFew = CourseToolWindowPanel.manualCourseProblem("Java", "1", good);
        assertEquals("p=2 needs at least two parts", CourseToolWindowPanel.ManualField.PART_COUNT, tooFew.field());

        var secondLine = CourseToolWindowPanel.manualCourseProblem("Java", "",
                good + "\n\nhttps://www.youtube.com/watch?v=x");
        assertEquals(CourseToolWindowPanel.ManualField.LINKS, secondLine.field());
        assertTrue(secondLine.message(), secondLine.message().startsWith("第 3 行："));
        var malformed = CourseToolWindowPanel.manualCourseProblem("Java", "", "https://www.bilibili.com/video/BV 1");
        assertEquals("第 1 行：不是有效的网址", malformed.message());
        var expandTwo = CourseToolWindowPanel.manualCourseProblem("Java", "3", good + "\n" + good.replace("p=2", "p=3"));
        assertEquals(CourseToolWindowPanel.ManualField.LINKS, expandTwo.field());
        assertEquals(CourseToolWindowPanel.ManualField.LINKS,
                CourseToolWindowPanel.manualCourseProblem("Java", "", "   ").field());
    }

    public void testFormDialogsValidateBeforeClosingSoInputIsKept() throws Throwable {
        assertNull(CourseToolWindowPanel.selfTestAnswerProblem("下标从 0 开始，所以最后一个是 length - 1"));
        assertNotNull(CourseToolWindowPanel.selfTestAnswerProblem("   "));
        assertTrue(CourseToolWindowPanel.selfTestAnswerProblem("答".repeat(2_001)).contains("2001"));

        com.intellij.testFramework.EdtTestUtil.runInEdtAndWait(() -> {
            JTextArea answer = new JTextArea("   ");
            var dialog = new CourseToolWindowPanel.FormDialog(getProject(), "本集自测", "提交回答", new javax.swing.JPanel(),
                    () -> {
                        String problem = CourseToolWindowPanel.selfTestAnswerProblem(answer.getText());
                        return problem == null ? null : new com.intellij.openapi.ui.ValidationInfo(problem, answer);
                    });
            try {
                var info = dialog.validateForTests();
                assertNotNull("a blank answer keeps the dialog open", info);
                assertSame(answer, info.component);
                answer.setText("先判断数组是否为空");
                assertNull(dialog.validateForTests());
            } finally {
                com.intellij.openapi.util.Disposer.dispose(dialog.getDisposable());
            }
        });
    }

    public void testNotesSavedElsewhereKeepTheCaretInsteadOfJumpingToTheTop() throws Exception {
        String lesson = VIDEO + ":2";
        library.updateNotes(courseId, lesson, "第一行\n第二行\n第三行").get(5, TimeUnit.SECONDS).durable().get(5, TimeUnit.SECONDS);
        var panel = new CourseToolWindowPanel(getProject());
        try {
            settle();
            var notes = (JTextArea) named(panel, "本集笔记");
            assertEquals("第一行\n第二行\n第三行", notes.getText());
            notes.setCaretPosition(6);

            // The floating player's notes pane autosaves while the learner types there.
            library.updateNotes(courseId, lesson, "第一行\n第二行\n第三行\n第四行").get(5, TimeUnit.SECONDS);
            settle();
            assertEquals("第一行\n第二行\n第三行\n第四行", notes.getText());
            assertEquals("the caret stays where the learner was reading", 6, notes.getCaretPosition());
            assertTrue(labels(panel).contains("已同步浮动播放器中的修改"));

            // A shorter text clamps the caret instead of failing.
            library.updateNotes(courseId, lesson, "短").get(5, TimeUnit.SECONDS);
            settle();
            assertEquals(1, notes.getCaretPosition());

            // Unsaved typing here is never replaced by the other editor.
            notes.setText("这里正在输入");
            library.updateNotes(courseId, lesson, "浮动窗口的版本").get(5, TimeUnit.SECONDS);
            for (int i = 0; i < 3; i++) {
                library.flush().get(5, TimeUnit.SECONDS);
                com.intellij.util.ui.UIUtil.dispatchAllInvocationEvents();
            }
            assertEquals("这里正在输入", notes.getText());
        } finally {
            panel.dispose();
        }
    }

    private static List<String> labels(Container root) {
        List<String> texts = new java.util.ArrayList<>();
        for (Component child : root.getComponents()) {
            if (child instanceof javax.swing.JLabel label && label.getText() != null) texts.add(label.getText());
            if (child instanceof Container container) texts.addAll(labels(container));
        }
        return texts;
    }

    public void testCitedClipsAcceptTheSameTimestampsAsNotes() {
        String report = """
                课程依据  [1:02:05] 事务回滚的条件
                课程依据  [5:30] 手写的时间点
                课程依据  [65:30] 字幕里的分钟数
                课程依据  [12:05:09] 第二部分
                课程依据  [1:60:00] 不是合法时间
                课程依据  [00:61] 也不是
                """;
        assertEquals(List.of(new CourseToolWindowPanel.EvidenceClip(3_725, "事务回滚的条件"),
                        new CourseToolWindowPanel.EvidenceClip(330, "手写的时间点"),
                        new CourseToolWindowPanel.EvidenceClip(3_930, "字幕里的分钟数"),
                        new CourseToolWindowPanel.EvidenceClip(43_509, "第二部分")),
                CourseToolWindowPanel.evidenceClips(report));
    }

    public void testCancellingTheSendPreviewSaysNothingWasSent() throws Exception {
        var consent = com.codementor.settings.CodeMentorProjectConsent.getInstance(getProject());
        consent.revoke();
        var panel = new CourseToolWindowPanel(getProject());
        List<String> previewed = new java.util.ArrayList<>();
        panel.setPreviewConfirmerForTests((config, data, first) -> {
            previewed.add(data);
            return false;
        });
        try {
            settle();
            var question = (JTextArea) named(panel, "向跟课导师提问");
            question.setText("为什么循环从 0 开始？");
            ((JButton) named(panel, "问导师")).doClick();
            waitForPreviews(previewed, 1);
            assertEquals("the first request is previewed", 1, previewed.size());
            assertTrue(previewed.get(0).contains("为什么循环从 0 开始？"));
            assertEquals("no stale \"正在…\" status after cancelling", "已取消发送，本次内容没有离开本机。",
                    panel.statusTextForTests());
            assertEquals("the question is kept for another try", "为什么循环从 0 开始？", question.getText());
            assertFalse("cancelling the preview grants nothing", consent.hasConsentFor(
                    com.codementor.model.ModelRequestConfig.capture(com.codementor.settings.CodeMentorSettings.getInstance())));
            assertTrue("the panel is idle again", named(panel, "问导师").isEnabled());
        } finally {
            panel.dispose();
        }
    }

    public void testAFinishedStepNeverLeavesItsProgressMessageBehind() throws Exception {
        // A manual catalogue lesson without a part ID goes through "正在定位本集视频…" before playing.
        String manualId = "season:" + UUID.randomUUID();
        var manual = new CourseData.Course(manualId, "手动目录");
        manual.lessons.add(new CourseData.Lesson("BVnotValid", 0, 1, "无效课节"));
        library.importCourse(manual);
        ProjectCourseState.getInstance(getProject()).setActiveCourseId(manualId);
        var panel = new CourseToolWindowPanel(getProject());
        try {
            settle();
            ((JButton) named(panel, "继续学习")).doClick();
            assertEquals("正在定位本集视频…", panel.statusTextForTests());
            for (int i = 0; i < 50 && "正在定位本集视频…".equals(panel.statusTextForTests()); i++) {
                Thread.sleep(20);
                settle();
            }
            assertFalse("the step finished; its progress message must not stay",
                    panel.statusTextForTests().startsWith("正在"));
            assertTrue("the panel is idle again", named(panel, "继续学习").isEnabled());
        } finally {
            panel.dispose();
            library.remove(manualId);
            library.flush().get(10, TimeUnit.SECONDS);
            ProjectCourseState.getInstance(getProject()).setActiveCourseId(courseId);
        }
    }

    public void testRememberPositionWhilePlayingMovesThePlayerInsteadOfBeingOverwritten() throws Exception {
        var panel = new CourseToolWindowPanel(getProject());
        var previous = com.intellij.openapi.ui.TestDialogManager.setTestInputDialog(message -> "10:00");
        try {
            settle();
            ((JButton) named(panel, "继续学习")).doClick();
            settle();
            player.sample(PlayerTestSupport.lastGeneration(host), "playing", 1_500, VIDEO, 2);

            panel.rememberPositionForTests();
            settle();
            assertEquals(List.of(600), PlayerTestSupport.seeks(host));
            assertEquals("已保存播放位置，播放器已跳到 10:00。", panel.statusTextForTests());

            player.close();
            settle();
            assertEquals("the typed position survives the player's own save on close", 600,
                    library.course(courseId).lesson(VIDEO + ":2").seconds());
        } finally {
            com.intellij.openapi.ui.TestDialogManager.setTestInputDialog(previous);
            panel.dispose();
        }
    }

    public void testRemovalWarningExplainsWhatIsDeleted() {
        String warning = CourseToolWindowPanel.removalWarning("JavaWeb");
        for (String part : List.of("所有项目共享", "笔记", "字幕", "导师问答", "练习绑定", "下次打开时删除", "重新导入", "无法撤销")) {
            assertTrue(part, warning.contains(part));
        }
    }

    public void testPlaybackPositionSupportsHoursAndLegacyFormats() {
        assertEquals(3930, CourseToolWindowPanel.positionSeconds(" 1:05:30 "));
        assertEquals(3930, CourseToolWindowPanel.positionSeconds("65:30"));
        assertEquals(3930, CourseToolWindowPanel.positionSeconds("3930"));
        for (int seconds : new int[]{0, 59, 60, 3599, 3600, 9_999_999}) {
            assertEquals(seconds, CourseToolWindowPanel.positionSeconds(CourseToolWindowPanel.formatPosition(seconds)));
        }
        for (String invalid : List.of("", "-1", "4:60", "1:60:00", "1:2:03", "9999:59:59")) {
            assertEquals(-1, CourseToolWindowPanel.positionSeconds(invalid));
        }
    }

    public void testReportOffersDistinctCitedClipsInReadingOrder() {
        String report = """
                课程依据  [65:30] 数组下标
                代码 [12:34] 示例
                课程依据  来自课件笔记
                课程依据  [03:42] 循环条件
                课程依据  [65:30] 重复引用
                """;
        assertEquals(List.of(new CourseToolWindowPanel.EvidenceClip(3930, "数组下标"),
                        new CourseToolWindowPanel.EvidenceClip(222, "循环条件")),
                CourseToolWindowPanel.evidenceClips(report));
        assertTrue(CourseToolWindowPanel.evidenceClips("只有课程笔记").isEmpty());
    }

    public void testRelatedHandoutsAppearInTheSendPreviewUnlessSwitchedOff() throws Exception {
        library.handouts().add(courseId, com.codementor.course.handout.HandoutImporter.paste("循环讲义",
                "## 循环从 0 开始\n\n循环变量从 0 开始，因为数组下标从 0 开始。\n"),
                com.codementor.course.handout.HandoutModels.Binding.course()).get(10, TimeUnit.SECONDS);
        var consent = com.codementor.settings.CodeMentorProjectConsent.getInstance(getProject());
        consent.revoke();
        var properties = com.intellij.ide.util.PropertiesComponent.getInstance();
        properties.setValue(CourseToolWindowPanel.ATTACH_HANDOUTS_KEY, true, true);
        var panel = new CourseToolWindowPanel(getProject());
        List<String> previewed = new java.util.ArrayList<>();
        panel.setPreviewConfirmerForTests((config, data, first) -> {
            previewed.add(data);
            return false;
        });
        try {
            settle();
            assertNotNull("handouts are listed in the 「记忆」 tab", named(panel, "这门课的讲义资料"));
            assertNotNull("the question memory keeps its place and name", named(panel, "这门课的提问记忆"));
            assertTrue("「讲义资料」 is shown first", ((javax.swing.JToggleButton) named(panel, "讲义资料")).isSelected());
            var question = (JTextArea) named(panel, "向跟课导师提问");
            question.setText("循环为什么从 0 开始？");
            ((JButton) named(panel, "问导师")).doClick();
            waitForPreviews(previewed, 1);
            assertEquals(1, previewed.size());
            assertTrue(previewed.get(0), previewed.get(0).contains("\"handouts\""));
            assertTrue("the whole excerpt is visible in the preview", previewed.get(0).contains("循环变量从 0 开始，因为数组下标从 0 开始。"));
            assertTrue(previewed.get(0).contains("《循环讲义》"));

            javax.swing.JCheckBox attach = null;
            for (Component box : all(panel)) {
                if (box instanceof javax.swing.JCheckBox check && "附带相关讲义".equals(check.getText())) attach = check;
            }
            assertNotNull(attach);
            attach.doClick();
            assertFalse(properties.getBoolean(CourseToolWindowPanel.ATTACH_HANDOUTS_KEY, true));
            ((JButton) named(panel, "问导师")).doClick();
            waitForPreviews(previewed, 2);
            assertEquals(2, previewed.size());
            assertFalse("switched off: no handouts at all", previewed.get(1).contains("handouts"));
        } finally {
            properties.setValue(CourseToolWindowPanel.ATTACH_HANDOUTS_KEY, true, true);
            panel.dispose();
        }
    }

    public void testLearnerMemoryAppearsInTheSendPreviewAndFollowsTheOneSwitch() throws Exception {
        var service = com.codementor.learning.memory.LearnerMemoryService.getInstance();
        var core = service.core();
        core.clearAll().get(10, TimeUnit.SECONDS);
        for (String session : List.of("s1", "s2")) {
            core.record(com.codementor.learning.memory.LearnerSignal.negative("test:" + session,
                    com.codementor.learning.memory.LearnerMemoryModels.Source.QUESTION, session, "循环变量起始值",
                    "循环变量起始值从 1 开始漏掉了第一个元素", "用下标画格子", "循环为什么从 0 开始", courseId, List.of(), null),
                    "/elsewhere").get(10, TimeUnit.SECONDS);
        }
        var consent = com.codementor.settings.CodeMentorProjectConsent.getInstance(getProject());
        consent.revoke();
        service.setAttachEnabled(true);
        var panel = new CourseToolWindowPanel(getProject());
        List<String> previewed = new java.util.concurrent.CopyOnWriteArrayList<>();
        panel.setPreviewConfirmerForTests((config, data, first) -> {
            previewed.add(data);
            return false;
        });
        try {
            settle();
            assertNotNull("a third segment in the 「记忆」 tab", named(panel, "我的卡点"));
            var points = (javax.swing.JList<?>) named(panel, "我的学习卡点");
            core.flush().get(5, TimeUnit.SECONDS);
            settle();
            assertEquals("no anchor view until requested", 0, points.getModel().getSize());
            assertNotNull("the question memory keeps its place and name", named(panel, "这门课的提问记忆"));
            assertTrue("「讲义资料」 is still shown first", ((javax.swing.JToggleButton) named(panel, "讲义资料")).isSelected());
            panel.showLearnerMemory();
            core.flush().get(5, TimeUnit.SECONDS);
            settle();
            assertTrue(points.getModel().getSize() > 0);
            ((javax.swing.JTabbedPane) find(panel, CourseMemoryTab.class).getParent()).setSelectedIndex(0);
            var question = (JTextArea) named(panel, "向跟课导师提问");
            question.setText("循环变量起始值为什么从 0 开始？");
            ((JButton) named(panel, "问导师")).doClick();
            waitForPreviews(previewed, 1);
            assertTrue(previewed.get(0), previewed.get(0).contains("\"learner_memory\""));
            assertTrue("the whole entry is visible in the preview", previewed.get(0).contains("循环变量起始值"));

            javax.swing.JCheckBox attach = null;
            for (Component box : all(panel)) {
                if (box instanceof javax.swing.JCheckBox check && "附带学习记忆".equals(check.getText())) attach = check;
            }
            assertNotNull(attach);
            assertTrue(attach.isSelected());
            attach.doClick();
            assertFalse("the checkbox is the global switch", service.isAttachEnabled());
            ((JButton) named(panel, "问导师")).doClick();
            waitForPreviews(previewed, 2);
            assertFalse("switched off: no learner_memory at all", previewed.get(1).contains("learner_memory"));

            service.setAttachEnabled(true);
            settle();
            assertTrue("changing it elsewhere updates the checkbox", attach.isSelected());
        } finally {
            service.setAttachEnabled(true);
            panel.dispose();
            core.clearAll().get(10, TimeUnit.SECONDS);
        }
    }

    private void waitForPreviews(List<String> previewed, int count) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (previewed.size() < count && System.currentTimeMillis() < deadline) {
            settle();
            Thread.sleep(20);
        }
        assertEquals(count, previewed.size());
    }

    private static List<Component> all(Container root) {
        List<Component> found = new java.util.ArrayList<>();
        for (Component child : root.getComponents()) {
            found.add(child);
            if (child instanceof Container container) found.addAll(all(container));
        }
        return found;
    }

    public void testDoubleClickReadsOnlyARealHandoutAndIgnoresLateSelectionChanges() throws Exception {
        library.handouts().add(courseId, com.codementor.course.handout.HandoutImporter.paste("讲义", "示例内容"),
                com.codementor.course.handout.HandoutModels.Binding.course()).get(10, TimeUnit.SECONDS);
        var messages = new java.util.ArrayList<String>();
        var flow = new HandoutFlow(getProject(), library, messages::add, () -> false);
        var view = new HandoutListView(library, flow, () -> null);
        try {
            view.showCourse(library.course(courseId));
            settle();
            var list = (javax.swing.JList<?>) named(view, "这门课的讲义资料");
            list.setSize(320, 200);
            for (int y : new int[]{190, 2}) {
                var event = new java.awt.event.MouseEvent(list, java.awt.event.MouseEvent.MOUSE_CLICKED,
                        System.currentTimeMillis(), 0, 4, y, 2, false, java.awt.event.MouseEvent.BUTTON1);
                list.dispatchEvent(event);
                assertEquals(y == 2, flow.isBusy());
            }
            list.clearSelection();
            settle();
            assertFalse(flow.isBusy());
            assertEquals(List.of("正在读取讲义…", "已取消查看讲义。"), messages);
        } finally {
            flow.dispose();
            view.dispose();
        }
    }

    public void testWaitingIndicatorHasAccessibleName() {
        var indicator = new MentorTraceIndicator(false);
        assertEquals("导师划线", indicator.getAccessibleContext().getAccessibleName());
        assertFalse(indicator.isRunning());
    }

    public void testNarrowComposerKeepsAllOptionsAndSendButtonVisible() throws Exception {
        var panel = new CourseToolWindowPanel(getProject());
        try {
            settle();
            Container options = named(panel, "附带相关讲义").getParent();
            Container actions = options.getParent();
            Container send = named(panel, "问导师").getParent();
            assertTrue(options.getLayout() instanceof WrapLayout);
            assertEquals(3, options.getComponentCount());
            for (int width : new int[]{320, 360, 420}) {
                actions.setSize(width, 200);
                actions.doLayout();
                actions.setSize(width, actions.getPreferredSize().height);
                actions.doLayout();
                options.doLayout();
                for (Component box : options.getComponents()) {
                    assertTrue(box.getX() + box.getWidth() <= width);
                    assertTrue(box.getY() + box.getHeight() <= send.getY());
                }
                assertEquals(send.getPreferredSize().height, send.getHeight());
            }
        } finally {
            panel.dispose();
        }
    }

    public void testLearnerShortcutSelectsBothMemoryTabs() throws Exception {
        var panel = new CourseToolWindowPanel(getProject());
        var dialog = new LearnerMemoryDialog(getProject());
        try {
            settle();
            assertNotNull(named(dialog.createCenterPanel(), "查看我的卡点…"));
            panel.showLearnerMemory();
            assertTrue(find(panel, CourseMemoryTab.class).isVisible());
            assertTrue(((javax.swing.JToggleButton) named(panel, "我的卡点")).isSelected());
            assertTrue(find(panel, LearnerMemoryView.class).isVisible());
        } finally {
            dialog.close(0);
            panel.dispose();
        }
    }

    public void testStoredHandoutViewerShowsReadOnlySectionsAndCode() throws Exception {
        var parsed = com.codementor.course.handout.HandoutImporter.paste("循环",
                "# 第一节\n循环示例\n```java\nint i = 0;\n```\n# 第二节\n结束条件\n");
        var doc = library.handouts().add(courseId, parsed,
                com.codementor.course.handout.HandoutModels.Binding.course()).get(10, TimeUnit.SECONDS);
        var panel = new CourseToolWindowPanel(getProject());
        try {
            settle();
            HandoutListView view = find(panel, HandoutListView.class);
            JButton button = (JButton) named(view, "查看");
            assertFalse(button.isEnabled());
            ((javax.swing.JList<?>) named(view, "这门课的讲义资料")).setSelectedIndex(0);
            assertTrue(button.isEnabled());
            var sections = library.handouts().sections(courseId, doc.docKey()).get(10, TimeUnit.SECONDS);
            var preview = HandoutImportDialog.previewPanel(sections);
            var text = (JTextArea) named(preview, "抽取出的正文与代码");
            assertFalse(text.isEditable());
            assertTrue(text.getText(), text.getText().contains("int i = 0;"));
            ((javax.swing.JList<?>) named(preview, "识别出的页码或章节")).setSelectedIndex(1);
            assertTrue(text.getText(), text.getText().contains("结束条件"));
        } finally {
            panel.dispose();
        }
    }

    public void testHandoutMemoryIsOptInAndCanBeManagedAfterImport() throws Exception {
        var parsed = com.codementor.course.handout.HandoutImporter.paste("示例", "数组下标从零开始。");
        var binding = com.codementor.course.handout.HandoutModels.Binding.course();
        var dialog = new HandoutImportDialog(getProject(), parsed, library.course(courseId), null, binding,
                null, null, false, "确认导入");
        try {
            assertFalse(dialog.organizeAfterSaving());
            var checkbox = (javax.swing.JCheckBox) named(dialog.createCenterPanel(), "保存后用 AI 整理为讲义记忆（发送前预览）");
            checkbox.doClick();
            assertTrue(dialog.organizeAfterSaving());
        } finally {
            dialog.close(0);
        }
        var doc = library.handouts().add(courseId, parsed, binding).get(5, TimeUnit.SECONDS);
        var panel = new CourseToolWindowPanel(getProject());
        try {
            settle();
            var list = (javax.swing.JList<?>) named(panel, "这门课的讲义资料");
            list.setSelectedIndex(0);
            assertTrue(named(panel, "AI 整理…").isEnabled());
            assertTrue(named(panel, "生成本集学习重点").isVisible());
            var point = new com.codementor.course.handout.HandoutMemory.Point(1, "数组", "访问时检查范围", "数组下标");
            var saved = library.handouts().saveMemory(courseId, doc, List.of(point)).get(5, TimeUnit.SECONDS);
            settle();
            assertTrue(named(panel, "讲义记忆…").isEnabled());
            library.handouts().saveMemory(courseId, saved, List.of()).get(5, TimeUnit.SECONDS);
            settle();
            assertTrue(named(panel, "AI 整理…").isEnabled());
        } finally {
            panel.dispose();
        }
    }

    public void testNarrowHandoutSidebarKeepsPointsAndMemoryActionsVisible() throws Exception {
        library.handouts().add(courseId, com.codementor.course.handout.HandoutImporter.paste("循环讲义", POINTS_HANDOUT),
                com.codementor.course.handout.HandoutModels.Binding.course()).get(10, TimeUnit.SECONDS);
        var panel = new CourseToolWindowPanel(getProject());
        try {
            settle();
            var tab = find(panel, CourseMemoryTab.class);
            ((javax.swing.JTabbedPane) tab.getParent()).setSelectedComponent(tab);
            tab.showHandouts();
            settle();
            HandoutListView list = find(panel, HandoutListView.class);
            ((javax.swing.JList<?>) named(list, "这门课的讲义资料")).setSelectedIndex(0);
            settle();
            assertNull("public links stay in the import menu", named(list, "公开链接…"));
            JButton generate = (JButton) named(list, "生成本集学习重点");
            JButton memory = (JButton) named(list, "AI 整理…");
            JButton importButton = (JButton) named(list, "导入…");
            assertNotNull(generate);
            assertNotNull(memory);
            assertNotNull(importButton);
            for (int width : new int[]{280, 320, 360}) {
                panel.setSize(width, 800);
                layoutTree(panel);
                list.setSize(width, Math.max(480, list.getPreferredSize().height));
                layoutTree(list);
                for (JButton button : List.of(generate, memory, importButton)) {
                    assertTrue(button.getText() + " " + button.getWidth() + "x" + button.getHeight(),
                            button.getWidth() > 0 && button.getHeight() > 0);
                    java.awt.Point at = SwingUtilities.convertPoint(button.getParent(), button.getLocation(), list);
                    assertTrue(button.getText() + " stays inside the narrow sidebar",
                            at.x + button.getWidth() <= width + 8);
                }
            }
        } finally {
            panel.dispose();
        }
    }

    public void testHandoutImportButtonOffersFilesPasteAndPublicLink() throws Exception {
        var panel = new CourseToolWindowPanel(getProject());
        try {
            settle();
            assertTrue("「讲义资料」 is still shown first", ((javax.swing.JToggleButton) named(panel, "讲义资料")).isSelected());
            HandoutListView list = find(panel, HandoutListView.class);
            assertNotNull(list);
            JButton importButton = null;
            for (JButton button : all(list, JButton.class)) if ("导入…".equals(button.getText())) importButton = button;
            assertNotNull("the button keeps its text", importButton);
            javax.swing.JPopupMenu menu = list.importMenu();
            assertEquals("导入讲义方式", menu.getAccessibleContext().getAccessibleName());
            List<String> items = new java.util.ArrayList<>();
            for (Component item : menu.getComponents()) {
                if (item instanceof javax.swing.JMenuItem menuItem) items.add(menuItem.getText());
            }
            assertEquals(List.of("文件或文件夹…", "粘贴文字 / Markdown…", "公开链接…"), items);
        } finally {
            panel.dispose();
        }
    }

    private static <T> T find(Container parent, Class<T> type) {
        List<T> found = all(parent, type);
        return found.isEmpty() ? null : found.get(0);
    }

    private static <T> List<T> all(Container parent, Class<T> type) {
        List<T> found = new java.util.ArrayList<>();
        for (Component child : parent.getComponents()) {
            if (type.isInstance(child)) found.add(type.cast(child));
            if (child instanceof Container container) found.addAll(all(container, type));
        }
        return found;
    }

    private static final String POINTS_HANDOUT = """
            ## 循环的边界

            用 for 循环按下标遍历数组，循环条件写 i < scores.length，不要写成小于等于，否则最后一次循环会越界。
            循环变量从 0 开始，每次加一，直到等于数组长度时停止，这样每个元素都会被访问一次。

            ## 循环里求和

            先把 sum 设为 0，再在循环里把每个元素加到 sum 上，循环结束后 sum 就是全部元素的和。
            如果要求平均值，再用 sum 除以数组长度，注意整数除法会舍去小数部分，需要时先转成 double。
            """;

    public void testLearningPointsAreAlwaysPreviewedAndCancellingStoresNothing() throws Exception {
        var settings = com.codementor.settings.CodeMentorSettings.getInstance();
        boolean previewEvery = settings.isPreviewEveryManualRequest();
        var consent = com.codementor.settings.CodeMentorProjectConsent.getInstance(getProject());
        var panel = new CourseToolWindowPanel(getProject());
        List<String> notices = new java.util.ArrayList<>();
        List<String> previews = new java.util.ArrayList<>();
        panel.setPointsPreviewConfirmerForTests((config, input, first) -> {
            notices.add(CourseToolWindowPanel.pointsPreviewNotice(config, input));
            previews.add(CourseToolWindowPanel.pointsPreviewText(input));
            return false;
        });
        try {
            settle();
            String lessonId = library.course(courseId).lessons().get(1).id();
            assertNotNull("the three-segment switch is unchanged", named(panel, "讲义资料"));
            assertNotNull(named(panel, "提问记忆"));
            assertNotNull(named(panel, "我的卡点"));
            assertTrue(((javax.swing.JToggleButton) named(panel, "讲义资料")).isSelected());
            assertNotNull(named(panel, "这门课的讲义资料"));
            assertNotNull(named(panel, "本集学习重点"));
            JButton generate = (JButton) named(panel, "生成本集学习重点");
            assertNotNull(generate);
            assertFalse("no handouts, nothing to generate from", generate.isEnabled());
            assertEquals(com.codementor.course.CourseHandoutPoints.State.NO_HANDOUTS,
                    library.handoutPoints().view(courseId, lessonId).get(10, TimeUnit.SECONDS).state());

            library.handouts().add(courseId, com.codementor.course.handout.HandoutImporter.paste("循环讲义", POINTS_HANDOUT),
                    com.codementor.course.handout.HandoutModels.Binding.course()).get(10, TimeUnit.SECONDS);
            awaitTrue(generate::isEnabled);
            assertEquals("生成本集学习重点", generate.getText());

            // Even with 「每次手动请求都预览」 off and the address already allowed, the preview always comes first.
            settings.setPreviewEveryManualRequest(false);
            consent.grant(com.codementor.model.ModelRequestConfig.capture(settings));
            generate.doClick();
            awaitTrue(() -> !notices.isEmpty() && panel.statusTextForTests().equals(CourseToolWindowPanel.POINTS_CANCELLED));
            assertEquals(1, notices.size());
            assertTrue(notices.get(0), notices.get(0).contains("调用一次模型") && notices.get(0).contains("计费"));
            assertTrue(notices.get(0), java.util.regex.Pattern.compile("共 \\d+ 节中的 \\d+ 节").matcher(notices.get(0)).find());
            assertTrue("the full content to be sent is shown", previews.get(0).contains("循环变量从 0 开始，每次加一"));
            assertTrue(previews.get(0).contains("【固定指令】"));
            assertEquals("cancelled: nothing stored", com.codementor.course.CourseHandoutPoints.State.NONE,
                    library.handoutPoints().view(courseId, lessonId).get(10, TimeUnit.SECONDS).state());
            assertTrue("idle again", generate.isEnabled());
        } finally {
            settings.setPreviewEveryManualRequest(previewEvery);
            consent.revoke();
            panel.dispose();
        }
    }

    public void testOutdatedPointsStayGreyedUnderANotice() throws Exception {
        var doc = library.handouts().add(courseId, com.codementor.course.handout.HandoutImporter.paste("循环讲义", POINTS_HANDOUT),
                com.codementor.course.handout.HandoutModels.Binding.course()).get(10, TimeUnit.SECONDS);
        String lessonId = library.course(courseId).lessons().get(1).id();
        var input = library.handoutPoints().prepare(courseId, lessonId, "", Runnable::run, () -> false).get(10, TimeUnit.SECONDS);
        assertTrue(input.problem(), input.sendable());
        var section = input.sections().get(0);
        List<com.codementor.course.handout.HandoutPoints.Point> points = List.of(
                new com.codementor.course.handout.HandoutPoints.Point("循环条件写小于数组长度", section.docKey(), section.sectionId(),
                        section.source(), "循环条件写 i < scores.length", ""),
                new com.codementor.course.handout.HandoutPoints.Point("循环变量从 0 开始", section.docKey(), section.sectionId(),
                        section.source(), "循环变量从 0 开始", ""),
                new com.codementor.course.handout.HandoutPoints.Point("每个元素访问一次", section.docKey(), section.sectionId(),
                        section.source(), "每个元素都会被访问一次", ""));
        library.handoutPoints().save(courseId, input, points).get(10, TimeUnit.SECONDS);
        var panel = new CourseToolWindowPanel(getProject());
        try {
            settle();
            HandoutPointsPanel view = (HandoutPointsPanel) SwingUtilities.getAncestorOfClass(HandoutPointsPanel.class,
                    named(panel, "生成本集学习重点"));
            awaitTrue(() -> view.stateForTests() == com.codementor.course.CourseHandoutPoints.State.READY);
            assertEquals(3, view.pointCountForTests());
            assertEquals("重新生成本集学习重点", view.generateButtonForTests().getText());

            library.handouts().replace(courseId, doc.docKey(), com.codementor.course.handout.HandoutImporter.paste("循环讲义",
                    POINTS_HANDOUT + "\n补充：越界会抛出异常。\n")).get(10, TimeUnit.SECONDS);
            awaitTrue(() -> view.stateForTests() == com.codementor.course.CourseHandoutPoints.State.STALE);
            assertEquals("讲义已变化，学习重点待更新。", view.noticeForTests());
            assertEquals("old points stay visible", 3, view.pointCountForTests());
            assertEquals("重新生成本集学习重点", view.generateButtonForTests().getText());
        } finally {
            panel.dispose();
        }
    }

    private void awaitTrue(java.util.function.BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!condition.getAsBoolean()) {
            assertTrue("timed out", System.nanoTime() < deadline);
            settle();
            Thread.sleep(20);
        }
    }

    private static void layoutTree(Container root) {
        root.doLayout();
        for (Component child : root.getComponents()) {
            if (child instanceof Container container) layoutTree(container);
        }
    }

    private void settle() throws Exception {
        for (int i = 0; i < 5; i++) {
            library.flush().get(5, TimeUnit.SECONDS);
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        }
    }

    private static Component named(Container parent, String name) {
        for (Component child : parent.getComponents()) {
            var accessible = child.getAccessibleContext();
            if (accessible != null && name.equals(accessible.getAccessibleName())) return child;
            if (child instanceof Container container) {
                Component found = named(container, name);
                if (found != null) return found;
            }
        }
        return null;
    }
}
