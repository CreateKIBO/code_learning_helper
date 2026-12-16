package com.codementor.ui;

import com.codementor.lang.SourceLanguages;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentFactory;
import com.intellij.ui.content.ContentManagerEvent;
import com.intellij.ui.content.ContentManagerListener;
import org.jetbrains.annotations.NotNull;

/**
 * 教练侧栏工厂 —— 由 plugin.xml 的 toolWindow 扩展点注册创建。
 *
 * <p>实现 {@link DumbAware}：即使在"建立索引中"（Dumb Mode）也能打开侧栏，
 * 工厂本身不依赖索引就绪；具体 PSI 读取由后台 ReadAction 完成。
 *
 * <p>「代码导师」页依赖 Java PSI，只在有 Java 插件的 IDE（IntelliJ IDEA）创建；PyCharm、GoLand、CLion 等只有「跟课助手」页。
 */
public class MentorToolWindowFactory implements ToolWindowFactory, DumbAware {

    /** Tool Window 的 ID，必须与 plugin.xml 里的 id 一致。 */
    public static final String TOOL_WINDOW_ID = "CodeMentor";
    private static final String COURSE_TAB_SELECTED = "CodeMentor.CourseTabSelected";

    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
        Content content = SourceLanguages.javaAvailable() ? codeMentorContent(project) : null;
        if (content != null) toolWindow.getContentManager().addContent(content);

        CourseToolWindowPanel courses = new CourseToolWindowPanel(project);
        Content courseContent = ContentFactory.getInstance().createContent(courses, "跟课助手", false);
        courseContent.setDisposer(courses);
        var manager = toolWindow.getContentManager();
        manager.addContent(courseContent);
        var properties = PropertiesComponent.getInstance(project);
        if (content == null || properties.getBoolean(COURSE_TAB_SELECTED)) manager.setSelectedContent(courseContent);
        manager.addContentManagerListener(new ContentManagerListener() {
            @Override
            public void selectionChanged(@NotNull ContentManagerEvent event) {
                Content selected = manager.getSelectedContent();
                if (content != null && (selected == content || selected == courseContent)) {
                    properties.setValue(COURSE_TAB_SELECTED, selected == courseContent, false);
                }
            }
        });
    }

    /** Only called with the Java plugin present: the panel and everything behind it use Java PSI. */
    private static Content codeMentorContent(Project project) {
        MentorToolWindowPanel panel = new MentorToolWindowPanel(project);
        Content content = ContentFactory.getInstance().createContent(panel, "代码导师", false);
        // 内容销毁（如项目关闭）时触发 panel.dispose()，退订会话监听，防止泄漏
        content.setDisposer(panel);
        return content;
    }

    static void showLearnerMemory(Project project) {
        if (project.isDisposed()) return;
        ToolWindow window = ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID);
        if (window == null) return;
        window.activate(() -> {
            if (project.isDisposed()) return;
            var manager = window.getContentManager();
            for (Content content : manager.getContents()) {
                if (content.getComponent() instanceof CourseToolWindowPanel courses) {
                    manager.setSelectedContent(content);
                    courses.showLearnerMemory();
                    return;
                }
            }
        });
    }

    public static void selectCodeMentor(ToolWindow window) {
        for (Content content : window.getContentManager().getContents()) {
            if (content.getComponent() instanceof MentorToolWindowPanel) {
                window.getContentManager().setSelectedContent(content);
                return;
            }
        }
    }
}
