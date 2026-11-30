package com.codementor.ui;

import com.codementor.course.CourseLibrary;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.LightPlatformTestCase;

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
