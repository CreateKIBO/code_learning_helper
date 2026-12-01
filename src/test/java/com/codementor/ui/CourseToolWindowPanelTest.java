package com.codementor.ui;

import com.codementor.course.CourseLibrary;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.LightPlatformTestCase;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JTextArea;
import java.awt.Component;
import java.awt.Container;
import java.util.List;

public class CourseToolWindowPanelTest extends LightPlatformTestCase {
    public void testDraftFollowsSelectedLessonAndCanBeCleared() throws Throwable {
        EdtTestUtil.runInEdtAndWait(() -> {
            CourseLibrary library = getProject().getService(CourseLibrary.class);
            var saved = library.getState();
            library.loadState(new CourseLibrary.LibraryState());
            var course = new CourseLibrary.Course();
            course.id = "java";
            course.lessons.add(new CourseLibrary.Lesson("BV", 1, 1, "数组"));
            course.lessons.add(new CourseLibrary.Lesson("BV", 2, 2, "循环"));
            library.addOrRefresh(course);
            var panel = new CourseToolWindowPanel(getProject());
            try {
                var lessons = (JComboBox<?>) named(panel, "课节目录");
                var question = (JTextArea) named(panel, "向跟课导师提问");
                assertNotNull(lessons);
                assertNotNull(question);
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
                library.loadState(saved);
            }
        });
    }

    public void testOpenSeekCollapseAndSwitchPreserveStudyPosition() throws Throwable {
        EdtTestUtil.runInEdtAndWait(() -> {
            var library = getProject().getService(CourseLibrary.class);
            var saved = library.getState();
            library.loadState(new CourseLibrary.LibraryState());
            var course = new CourseLibrary.Course();
            course.id = "java";
            var first = new CourseLibrary.Lesson("BV12J41137hu", 10, 1, "数组");
            first.seconds = 760;
            first.assessment = "课程依据  [00:35] 数组下标";
            course.lessons.add(first);
            course.lessons.add(new CourseLibrary.Lesson("BV12J41137hu", 11, 2, "循环"));
            library.addOrRefresh(course);
            var panel = new CourseToolWindowPanel(getProject());
            try {
                var resume = (JButton) named(panel, "继续看");
                assertNull(named(panel, "收起视频"));
                resume.doClick();
                var close = (JButton) named(panel, "收起视频");
                assertNotNull(close);
                assertNotNull(named(panel, "在浏览器打开"));
                assertNotNull(named(panel, "向跟课导师提问"));
                ((JButton) named(panel, "回看课程依据")).doClick();
                assertEquals(760, first.seconds);
                assertSame(close, named(panel, "收起视频"));
                close.doClick();
                assertNull(named(panel, "收起视频"));
                resume.doClick();
                ((JComboBox<?>) named(panel, "课节目录")).setSelectedIndex(1);
                assertNull(named(panel, "收起视频"));
                assertEquals(760, first.seconds);
                resume.doClick();
                panel.dispose();
                assertNull(named(panel, "收起视频"));
            } finally {
                panel.dispose();
                library.loadState(saved);
            }
        });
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

    public void testOriginalPageKeepsTopLevelNavigationOnSelectedVideo() {
        var page = java.net.URI.create("https://www.bilibili.com/video/BV12J41137hu/?p=2&t=35");
        assertTrue(WindowsVideoCanvas.sameCoursePage(page, "https://www.bilibili.com/video/BV12J41137hu?p=2"));
        for (var target : List.of("https://www.bilibili.com.evil.invalid/video/BV12J41137hu/",
                "https://www.bilibili.com/video/BV17F411T7Ao/", "file:///tmp/x", "invalid url")) {
            assertFalse(WindowsVideoCanvas.sameCoursePage(page, target));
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
}
