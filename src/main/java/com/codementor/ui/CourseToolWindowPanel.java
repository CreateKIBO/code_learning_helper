package com.codementor.ui;

import com.codementor.CodeMentorService;
import com.codementor.context.ContextTarget;
import com.codementor.course.BilibiliCourseSource;
import com.codementor.course.CourseLibrary;
import com.codementor.course.CourseLibrary.Course;
import com.codementor.course.CourseLibrary.Exchange;
import com.codementor.course.CourseLibrary.Lesson;
import com.codementor.course.CoursePracticeTarget;
import com.codementor.course.CoursePracticeTarget.Capture;
import com.codementor.course.CourseTutor;
import com.codementor.course.CourseTutor.Task;
import com.codementor.model.ModelRequestConfig;
import com.codementor.model.PrivacyFilter;
import com.codementor.privacy.OutboundRequestGuard;
import com.codementor.review.CancellableRequest;
import com.codementor.review.ModelTaskGuards;
import com.codementor.review.ReviewContext;
import com.codementor.settings.CodeMentorProjectConsent;
import com.codementor.settings.CodeMentorSettings;
import com.intellij.ui.JBSplitter;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.InputValidator;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.Nullable;

import javax.swing.DefaultListCellRenderer;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JTabbedPane;
import javax.swing.KeyStroke;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.event.HierarchyEvent;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Local course library, tutor conversation and assessment inside the CodeMentor tool window. */
final class CourseToolWindowPanel extends JPanel implements Disposable {
    private static final Pattern TIMECODE = Pattern.compile("(?m)^课程依据  \\[(\\d{2,5}):([0-5]\\d)]([^\\r\\n]*)");
    private static final int SAVED_TURNS = 20;

    private final Project project;
    private final CourseLibrary library;
    private final Map<Lesson, String> questionDrafts = new WeakHashMap<>();
    private final BilibiliCourseSource source = new BilibiliCourseSource();
    private final ComboBox<Course> courses = new ComboBox<>();
    private final ComboBox<LessonChoice> lessons = new ComboBox<>();
    private final JBLabel progress = new JBLabel();
    private final JBLabel status = new JBLabel();
    private final JBTextArea conversation = readOnlyText();
    private final JBTextArea assessment = readOnlyText();
    private final JBTextArea question = new JBTextArea(3, 20);
    private final JBCheckBox attachCode = new JBCheckBox("附带当前 Java 选区或方法", true);
    private final JTabbedPane details = new JTabbedPane();
    private final JBSplitter videoSplit = new JBSplitter(true, "CodeMentor.courseVideo.height", 0.58f);
    private final CourseVideoPanel video = new CourseVideoPanel(this::closeVideo);
    private final JPanel extraTools = new JPanel();
    private final JButton toggleTools = button("展开课程工具", this::toggleTools);
    private final JButton add = button("添加 / 刷新课程", this::importCourse);
    private final JButton manage = button("课程管理", this::manageCourses);
    private final JButton play = button("继续看", this::play);
    private final JButton remember = button("记时间点", this::rememberPosition);
    private final JButton watch = button("标记已看", this::toggleWatched);
    private final JButton next = button("下一集", this::nextLesson);
    private final JButton earlier = button("标记前面已看", this::markEarlier);
    private final JButton subtitle = button("读取字幕", this::loadSubtitles);
    private final JButton material = button("课程材料", this::editMaterial);
    private final JButton bind = button("绑定当前方法", this::bindMethod);
    private final JButton openPractice = button("回到练习", this::openPractice);
    private final JButton check = button("检查练习", this::assess);
    private final JButton seek = button("回看课程依据", this::seekEvidence);
    private final JButton selfTest = button("回答自测", this::answerSelfTest);
    private final JButton ask = button("问导师", this::ask);
    private final JButton cancel = button("取消", this::cancelCurrent);

    private long playbackGeneration;
    private Course course;
    private Lesson lesson;
    private boolean updating;
    private volatile boolean disposed;
    private String operation;
    private CancellableRequest pending;

    CourseToolWindowPanel(Project project) {
        super(new BorderLayout(0, 8));
        this.project = project;
        library = project.getService(CourseLibrary.class);
        setBorder(JBUI.Borders.empty(8));
        courses.setRenderer(plainRenderer());
        lessons.setRenderer(plainRenderer());
        courses.setPrototypeDisplayValue(coursePrototype());
        lessons.setPrototypeDisplayValue(new LessonChoice(null, "第 000 集"));
        courses.getAccessibleContext().setAccessibleName("我的课程");
        lessons.getAccessibleContext().setAccessibleName("课节目录");
        courses.addActionListener(event -> {
            if (!updating) selectCourse((Course) courses.getSelectedItem());
        });
        lessons.addActionListener(event -> {
            if (!updating && lessons.getSelectedItem() instanceof LessonChoice item) selectLesson(item.lesson);
        });

        JPanel top = new JPanel();
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        top.add(courses);
        top.add(buttonGrid(add, manage));
        top.add(inRow(lessons, next));
        top.add(progress);
        top.add(buttonGrid(play, remember, watch, earlier));
        extraTools.setLayout(new BoxLayout(extraTools, BoxLayout.Y_AXIS));
        extraTools.add(buttonGrid(subtitle, material));
        extraTools.add(buttonGrid(bind, openPractice, check));
        top.add(toggleTools);
        top.add(extraTools);
        toggleTools.setVisible(false);
        add(top, BorderLayout.NORTH);

        details.addTab("问答", new JBScrollPane(conversation));
        JPanel result = new JPanel(new BorderLayout());
        result.add(new JBScrollPane(assessment), BorderLayout.CENTER);
        result.add(row(seek, selfTest), BorderLayout.SOUTH);
        details.addTab("练习报告", result);
        videoSplit.setSecondComponent(details);
        add(videoSplit, BorderLayout.CENTER);
        addHierarchyListener(event -> {
            if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && !isShowing()) closeVideo();
        });

        question.setLineWrap(true);
        question.setWrapStyleWord(true);
        question.getAccessibleContext().setAccessibleName("向跟课导师提问");
        question.registerKeyboardAction(event -> ask(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, KeyEvent.CTRL_DOWN_MASK),
                JComponent.WHEN_FOCUSED);
        JPanel composer = new JPanel(new BorderLayout(0, 4));
        composer.add(new JBScrollPane(question), BorderLayout.NORTH);
        JPanel questionActions = new JPanel(new BorderLayout());
        questionActions.add(attachCode, BorderLayout.NORTH);
        questionActions.add(buttonGrid(ask, cancel), BorderLayout.SOUTH);
        composer.add(questionActions, BorderLayout.CENTER);
        composer.add(status, BorderLayout.SOUTH);
        add(composer, BorderLayout.SOUTH);

        rebuildCourses(library.getState().activeCourse);
    }

    private void rebuildCourses(String activeId) {
        updating = true;
        courses.removeAllItems();
        Course selected = null;
        for (Course item : library.getState().courses) {
            courses.addItem(item);
            if (item.id.equals(activeId)) selected = item;
        }
        if (selected == null && courses.getItemCount() > 0) selected = courses.getItemAt(0);
        courses.setSelectedItem(selected);
        updating = false;
        selectCourse(selected);
    }

    private void selectCourse(@Nullable Course selected) {
        course = selected;
        library.getState().activeCourse = course == null ? "" : course.id;
        Lesson active = null;
        if (course != null) {
            active = course.lessons.stream().filter(item -> item.id().equals(course.activeLesson))
                    .findFirst().orElse(course.lessons.isEmpty() ? null : course.lessons.get(0));
        }
        selectLesson(active);
    }

    private void selectLesson(@Nullable Lesson active) {
        if (lesson != active) {
            closeVideo();
            if (lesson != null && !question.getText().isBlank()) {
                questionDrafts.put(lesson, question.getText());
            }
            String draft = questionDrafts.remove(active);
            question.setText(draft == null ? "" : draft);
            details.setSelectedIndex(0);
            setStatus(active == null ? "添加一门 B 站课程开始学习。" : "");
        }
        lesson = active;
        if (course != null && active != null) course.activeLesson = active.id();
        refresh();
    }

    private void refresh() {
        updating = true;
        lessons.removeAllItems();
        int index = 0;
        if (course != null) {
            for (int i = 0; i < course.lessons.size(); i++) {
                Lesson item = course.lessons.get(i);
                lessons.addItem(new LessonChoice(item, "第 " + (i + 1) + " 集  " + item.title
                        + (item.watched ? "（已看）" : "")));
                if (item == lesson) index = i;
            }
        }
        if (lesson != null) lessons.setSelectedIndex(index);
        updating = false;

        if (lesson == null) {
            progress.setText("我的课程");
            conversation.setText("粘贴 B 站合集、视频或分 P 链接，也可手动导入课节目录。");
            assessment.setText("");
            question.setToolTipText("添加课节后即可提问");
        } else {
            long watched = course.lessons.stream().filter(item -> item.watched).count();
            long practiced = course.lessons.stream().filter(item -> !item.assessment.isBlank()).count();
            progress.setText("已看 " + watched + "/" + course.lessons.size() + " 集   ·   "
                    + "已检查 " + practiced + " 集"
                    + (lesson.seconds > 0 ? "   ·   " + formatPosition(lesson.seconds) : ""));
            watch.setText(lesson.watched ? "取消已看" : "标记已看");
            openPractice.setToolTipText(lesson.practicePath + " " + lesson.practiceName);
            material.setToolTipText("字幕" + (lesson.subtitles.isBlank() ? "未导入" : "已保存")
                    + " · 讲义与笔记" + (lesson.notes.isBlank() ? "未添加" : "已保存"));

            StringBuilder transcript = new StringBuilder();
            for (Exchange turn : lesson.conversation) {
                transcript.append("我  ").append(turn.question).append("\n\n")
                        .append("导师  ").append(turn.answer).append("\n\n");
            }
            conversation.setText(transcript.isEmpty()
                    ? "可以问这一集的概念，也可以选中代码问具体一行。" : transcript.toString());
            conversation.setCaretPosition(conversation.getDocument().getLength());

            String report = lesson.practiceName.isBlank()
                    ? "把光标放在 Java 方法里，点击「绑定当前方法」。"
                    : "本集练习  " + lesson.practiceName + "\n" + lesson.practicePath;
            if (!lesson.assessment.isBlank()) report += "\n\n" + lesson.assessment;
            if (!lesson.selfTest.isBlank()) report += "\n\n独立自测  " + lesson.selfTest;
            if (!lesson.selfTestResult.isBlank()) report += "\n\n" + lesson.selfTestResult;
            assessment.setText(report);
            assessment.setCaretPosition(0);
            question.setToolTipText("输入问题，按 Ctrl+Enter 发送");
        }
        updateActions();
    }

    private void updateActions() {
        boolean idle = operation == null;
        boolean available = idle && lesson != null;
        boolean bound = available && !lesson.practicePath.isBlank();
        courses.setEnabled(idle && courses.getItemCount() > 0);
        lessons.setEnabled(available);
        add.setEnabled(idle);
        manage.setEnabled(idle);
        for (var control : new JComponent[]{play, remember, watch, subtitle, material, bind, ask,
                question, attachCode}) control.setEnabled(available);
        next.setEnabled(available && lessons.getSelectedIndex() + 1 < lessons.getItemCount());
        earlier.setEnabled(available && lessons.getSelectedIndex() > 0);
        openPractice.setEnabled(bound);
        check.setEnabled(bound);
        selfTest.setEnabled(available && !lesson.selfTest.isBlank());
        seek.setEnabled(available && TIMECODE.matcher(lesson.assessment).find());
        cancel.setEnabled(!idle);
    }

    private void importCourse() {
        String link = Messages.showInputDialog(project, "粘贴 B 站视频、分 P 或合集链接。",
                "添加或刷新课程", null);
        if (link == null || link.isBlank()) return;
        runIo("正在读取课程目录…", () -> source.load(link), imported -> {
            Course refreshed = library.addOrRefresh(imported);
            rebuildCourses(refreshed.id);
            setStatus("已保存 " + refreshed.lessons.size() + " 集课程目录。");
            if (lesson != null && lesson.subtitles.isBlank() && lesson.notes.isBlank()) loadSubtitles();
        });
    }

    private void manageCourses() {
        JPopupMenu menu = new JPopupMenu();
        menu.add("手动导入目录").addActionListener(event -> manualCourse());
        var remove = menu.add("移除本地课程");
        remove.setEnabled(course != null);
        remove.addActionListener(event -> {
            if (course == null || Messages.showYesNoDialog(project,
                    "移除本课程及它在此项目中的学习记录？", "移除课程",
                    "移除", "取消", Messages.getWarningIcon()) != Messages.YES) return;
            library.getState().courses.remove(course);
            rebuildCourses("");
            setStatus("已移除本地课程。");
        });
        menu.show(manage, 0, manage.getHeight());
    }

    private void manualCourse() {
        JBTextField title = new JBTextField();
        JBTextField partCount = new JBTextField();
        JBTextArea links = new JBTextArea(8, 36);
        title.getAccessibleContext().setAccessibleName("课程名称");
        partCount.getAccessibleContext().setAccessibleName("分 P 总数");
        links.getAccessibleContext().setAccessibleName("课节视频链接");
        JPanel fields = new JPanel(new GridLayout(0, 1, 4, 4));
        fields.add(new JBLabel("课程名称"));
        fields.add(title);
        fields.add(new JBLabel("分 P 总数（单个多 P 视频可填）"));
        fields.add(partCount);
        fields.add(new JBLabel("B 站 BV 视频链接，每行一条"));
        JPanel body = new JPanel(new BorderLayout(0, 6));
        body.add(fields, BorderLayout.NORTH);
        body.add(new JBScrollPane(links), BorderLayout.CENTER);
        if (!showDialog("手动导入目录", "保存课程", body)) return;
        try {
            int count = partCount.getText().isBlank() ? 0 : Integer.parseInt(partCount.getText().strip());
            Course saved = library.addOrRefresh(BilibiliCourseSource.manualCourse(title.getText(), links.getText(), count));
            rebuildCourses(saved.id);
            setStatus("已保存 " + saved.lessons.size() + " 集课程目录。");
        } catch (NumberFormatException error) {
            setStatus("请填写有效的分 P 总数。");
        } catch (IllegalArgumentException error) {
            setStatus(error.getMessage());
        }
    }

    private void play() {
        playAt(lesson.seconds);
    }

    private void playAt(int seconds) {
        Lesson active = lesson;
        if (active.cid > 0) {
            openVideo(seconds);
            return;
        }
        // Manual catalogues can lack a cid. Some external players only honour a resolved part ID.
        long generation = ++playbackGeneration;
        String videoId = active.video;
        int part = active.part;
        runIo("正在定位本集视频…", () -> {
            try {
                return source.resolveCid(videoId, part, 0);
            } catch (IOException unavailable) {
                return 0L;
            }
        }, cid -> {
            if (active != lesson || generation != playbackGeneration) return;
            if (cid > 0) active.cid = cid;
            setStatus(cid > 0 ? "" : "暂时无法读取分集标识，将按分 P 编号打开。");
            openVideo(seconds);
        });
    }

    private void openVideo(int seconds) {
        try {
            video.open(BilibiliCourseSource.playerUrl(lesson, seconds),
                    BilibiliCourseSource.watchUrl(lesson, seconds));
            if (videoSplit.getFirstComponent() == null) {
                videoSplit.setFirstComponent(video);
                extraTools.setVisible(false);
                toggleTools.setText("展开课程工具");
                toggleTools.setVisible(true);
            }
        } catch (IllegalArgumentException exception) {
            setStatus(exception.getMessage());
        }
    }

    private void closeVideo() {
        playbackGeneration++;
        if (videoSplit.getFirstComponent() == null) return;
        video.stop();
        videoSplit.setFirstComponent(null);
        toggleTools.setVisible(false);
        extraTools.setVisible(true);
    }

    private void toggleTools() {
        boolean expand = !extraTools.isVisible();
        extraTools.setVisible(expand);
        toggleTools.setText(expand ? "收起课程工具" : "展开课程工具");
    }

    private void rememberPosition() {
        String value = Messages.showInputDialog(project, "输入时:分:秒、分:秒或总秒数，例如 1:05:30。",
                "保存播放位置", null, formatPosition(lesson.seconds), new InputValidator() {
                    @Override public boolean checkInput(String input) { return positionSeconds(input) >= 0; }
                    @Override public boolean canClose(String input) { return checkInput(input); }
                });
        if (value == null) return;
        lesson.seconds = positionSeconds(value);
        refresh();
        setStatus("已保存播放位置。");
    }

    private void toggleWatched() {
        lesson.watched = !lesson.watched;
        refresh();
    }

    private void markEarlier() {
        int current = lessons.getSelectedIndex();
        for (int i = 0; i < current; i++) course.lessons.get(i).watched = true;
        refresh();
        setStatus("已标记前 " + current + " 集为已看。");
    }

    private void nextLesson() {
        selectLesson(course.lessons.get(lessons.getSelectedIndex() + 1));
    }

    private void loadSubtitles() {
        Lesson active = lesson;
        String video = active.video;
        int part = active.part;
        long cid = active.cid;
        runIo("正在尝试读取本集字幕…", () -> source.subtitles(video, part, cid), imported -> {
            if (!active.subtitles.equals(imported)) {
                active.subtitles = imported;
                invalidateAssessment();
            }
            refresh();
            setStatus("已保存本集字幕，可在「课程材料」查看。");
        });
    }

    private void editMaterial() {
        JBTextArea notes = new JBTextArea(lesson.notes);
        notes.setLineWrap(true);
        notes.setWrapStyleWord(true);
        notes.getAccessibleContext().setAccessibleName("讲义、笔记或课程示例代码");
        JTabbedPane materials = new JTabbedPane();
        materials.addTab("讲义、笔记或课程示例代码", new JBScrollPane(notes));
        JBTextArea subtitles = readOnlyText();
        subtitles.setText(lesson.subtitles);
        materials.addTab("已导入字幕", new JBScrollPane(subtitles));
        materials.setPreferredSize(new Dimension(620, 400));
        if (!showDialog("课程材料", "保存笔记", materials)) return;
        if (notes.getText().length() > BilibiliCourseSource.MAX_MATERIAL_CHARS) {
            setStatus("笔记最多可保存 " + BilibiliCourseSource.MAX_MATERIAL_CHARS + " 字。");
            return;
        }
        if (!lesson.notes.equals(notes.getText().strip())) {
            lesson.notes = notes.getText().strip();
            invalidateAssessment();
        }
        refresh();
        setStatus("已保存课程笔记。");
    }

    private void bindMethod() {
        withEditorCapture(true, captured -> {
            var context = captured.context();
            if (!lesson.practicePath.equals(context.getFilePath())
                    || !lesson.practiceTarget.equals(context.getTargetIdentity())) {
                invalidateAssessment();
            }
            lesson.practicePath = context.getFilePath();
            lesson.practiceTarget = context.getTargetIdentity();
            lesson.practiceName = context.getTargetName();
            details.setSelectedIndex(1);
            refresh();
            setStatus("已绑定练习方法。");
        });
    }

    private void openPractice() {
        withBoundMethod(captured -> {
            new OpenFileDescriptor(project, captured.file(), captured.context().getMethodStart()).navigate(true);
            boolean olderReport = !lesson.assessmentFingerprint.isBlank()
                    && !lesson.assessmentFingerprint.equals(captured.context().getFingerprint());
            setStatus(olderReport ? "代码已有改动，练习报告来自上次提交。" : "");
        });
    }

    private void assess() {
        if (lesson.notes.isBlank() && lesson.subtitles.isBlank()) {
            setStatus("请先读取字幕，或在「课程材料」添加本集讲义、笔记或课程示例。");
            return;
        }
        withBoundMethod(captured -> requestTutor(Task.ASSESSMENT, captured, ""));
    }

    private void answerSelfTest() {
        JBTextArea answer = new JBTextArea(6, 36);
        answer.setLineWrap(true);
        answer.setWrapStyleWord(true);
        JPanel body = new JPanel(new BorderLayout(0, 6));
        JBTextArea prompt = readOnlyText();
        prompt.setText(lesson.selfTest);
        body.add(new JBScrollPane(prompt), BorderLayout.NORTH);
        body.add(new JBScrollPane(answer), BorderLayout.CENTER);
        if (!showDialog("本集自测", "提交回答", body)) return;
        String text = answer.getText().strip();
        if (text.isBlank() || text.length() > 2_000) {
            setStatus("请输入 1 至 2000 字的自测回答。");
            return;
        }
        requestTutor(Task.SELF_TEST, null, text);
    }

    private void ask() {
        if (operation != null || lesson == null) return;
        String input = question.getText().strip();
        if (input.isBlank() || input.length() > 1_000) {
            setStatus("请输入 1 至 1000 字的问题。");
            return;
        }
        if (attachCode.isSelected()) {
            withEditorCapture(false, captured -> requestTutor(Task.QUESTION, captured, input));
        } else {
            requestTutor(Task.QUESTION, null, input);
        }
    }

    private void requestTutor(Task task, @Nullable Capture capture, String input) {
        ModelRequestConfig config = ModelTaskGuards.captureConfig(this::setStatus);
        if (config == null) return;
        ReviewContext context = capture == null ? null : capture.context();
        CourseTutor.Request request = CourseTutor.request(task, lesson, context, input);
        CodeMentorProjectConsent consent = CodeMentorProjectConsent.getInstance(project);
        CodeMentorSettings settings = CodeMentorSettings.getInstance();
        if (!settings.isReviewEnabled()) {
            setStatus("请在 CodeMentor 设置中启用评审与导师功能。");
            return;
        }
        boolean first = !consent.hasConsentFor(config);
        if (first || settings.isPreviewEveryManualRequest()) {
            if (!preview(config, request.data(), first)) return;
            if (first) consent.grant(config);
        }
        OutboundRequestGuard guard = OutboundRequestGuard.getInstance(project);
        var decision = guard.evaluate(config, context);
        if (!decision.allowed()) {
            setStatus(decision.reason());
            return;
        }
        if ((capture != null && capture.changed())) {
            setStatus("代码已修改，请用当前版本重试。");
            return;
        }
        String id = begin("正在等待导师回答…");
        pending = CodeMentorService.getInstance().getCourseModelClient().tutorCourse(
                config, request, id, () -> !disposed && (capture == null || !capture.changed()) && guard.evaluate(config, context).allowed(),
                reply -> later(() -> complete(id, () -> {
                    if (!guard.evaluate(config, context).allowed() || (capture != null && capture.changed())) {
                        setStatus("代码、模型设置或授权已变化，请重试。");
                        return;
                    }
                    storeReply(task, capture, input, reply);
                })),
                error -> later(() -> complete(id, () -> setStatus(error))));
    }

    private void storeReply(Task task, @Nullable Capture capture, String input, CourseTutor.Reply reply) {
        switch (task) {
            case QUESTION -> {
                lesson.conversation.add(new Exchange(PrivacyFilter.mask(input), reply.text()));
                if (lesson.conversation.size() > SAVED_TURNS) lesson.conversation.remove(0);
                question.setText("");
                details.setSelectedIndex(0);
            }
            case ASSESSMENT -> {
                lesson.assessment = reply.text();
                lesson.assessmentFingerprint = capture.context().getFingerprint();
                lesson.selfTest = reply.selfTest();
                lesson.selfTestResult = "";
                details.setSelectedIndex(1);
            }
            case SELF_TEST -> {
                lesson.selfTestResult = reply.text();
                details.setSelectedIndex(1);
            }
        }
        refresh();
        setStatus("已保存到本集学习记录。");
    }

    private void invalidateAssessment() {
        lesson.assessment = "";
        lesson.assessmentFingerprint = "";
        lesson.selfTest = "";
        lesson.selfTestResult = "";
    }

    private void seekEvidence() {
        List<EvidenceClip> clips = evidenceClips(lesson.assessment);
        if (clips.size() == 1) {
            playAt(clips.get(0).seconds());
        } else if (!clips.isEmpty()) {
            JPopupMenu menu = new JPopupMenu();
            for (EvidenceClip clip : clips) {
                String text = clip.excerpt();
                String preview = text.length() <= 32 ? text : text.substring(0, 32) + "…";
                menu.add(formatPosition(clip.seconds()) + "  " + preview)
                        .addActionListener(event -> playAt(clip.seconds()));
            }
            menu.show(seek, 0, seek.getHeight());
        }
    }

    private void withEditorCapture(boolean methodOnly, Consumer<Capture> success) {
        var editor = FileEditorManager.getInstance(project).getSelectedTextEditor();
        if (editor == null) {
            if (methodOnly) setStatus("请先在编辑器中打开 Java 方法。");
            else success.accept(null);
            return;
        }
        ContextTarget target = ContextTarget.capture(editor, null);
        long stamp = target.document().getModificationStamp();
        readCode(() -> {
            if (target.document().getModificationStamp() != stamp) {
                throw new IllegalArgumentException("代码已修改，请重试。");
            }
            return CoursePracticeTarget.fromEditor(project, target, methodOnly);
        }, success);
    }

    private void withBoundMethod(Consumer<Capture> success) {
        String path = lesson.practicePath;
        String target = lesson.practiceTarget;
        readCode(() -> CoursePracticeTarget.resolve(project, path, target), success);
    }

    private void readCode(Callable<Capture> action, Consumer<Capture> success) {
        String id = begin("正在定位 Java 代码…");
        var promise = ReadAction.nonBlocking(action).withDocumentsCommitted(project).inSmartMode(project)
                .expireWith(this)
                .finishOnUiThread(ModalityState.nonModal(), captured -> complete(id, () -> {
                    if (captured != null && captured.changed()) setStatus("代码已修改，请重试。");
                    else success.accept(captured);
                }))
                .submit(AppExecutorUtil.getAppExecutorService());
        promise.onError(error -> later(() -> complete(id, () -> reportError(error))));
        pending = CancellableRequest.forFuture(promise);
    }

    private <T> void runIo(String message, Callable<T> action, Consumer<T> success) {
        String id = begin(message);
        pending = CancellableRequest.forFuture(AppExecutorUtil.getAppExecutorService().submit(() -> {
            try {
                T result = action.call();
                later(() -> complete(id, () -> success.accept(result)));
            } catch (Exception error) {
                later(() -> complete(id, () -> reportError(error)));
            }
        }));
    }

    private String begin(String message) {
        operation = UUID.randomUUID().toString();
        setStatus(message);
        updateActions();
        return operation;
    }

    private void complete(String id, Runnable action) {
        if (disposed || !id.equals(operation)) return;
        operation = null;
        pending = null;
        updateActions();
        action.run();
    }

    private void cancelCurrent() {
        operation = null;
        if (pending != null) pending.cancel();
        pending = null;
        if (!disposed) {
            setStatus("已取消本次操作。");
            updateActions();
        }
    }

    @Override
    public void dispose() {
        disposed = true;
        closeVideo();
        cancelCurrent();
    }

    private void later(Runnable action) {
        if (!disposed && !project.isDisposed()) ToolWindowManager.getInstance(project).invokeLater(action);
    }

    private void reportError(Throwable error) {
        setStatus(error instanceof IllegalArgumentException
                || (error instanceof IOException && !(error instanceof java.net.SocketException)
                && !(error instanceof java.io.InterruptedIOException))
                ? error.getMessage() : "操作未完成，请检查网络或项目状态后重试。");
    }

    private void setStatus(String message) {
        status.setText(message == null || message.isBlank() ? " " : message);
        status.setToolTipText(message);
    }

    private boolean preview(ModelRequestConfig config, String data, boolean first) {
        JBTextArea text = readOnlyText();
        // Display the same masked data passed to the model.
        text.setText(new com.google.gson.GsonBuilder().setPrettyPrinting().create()
                .toJson(com.google.gson.JsonParser.parseString(data)));
        JPanel body = new JPanel(new BorderLayout(0, 6));
        body.add(new JBLabel("模型地址  " + config.endpoint()), BorderLayout.NORTH);
        body.add(new JBScrollPane(text), BorderLayout.CENTER);
        body.setPreferredSize(new Dimension(680, 420));
        return showDialog("跟课内容发送预览", first ? "发送并记住此地址" : "本次发送", body);
    }

    private boolean showDialog(String title, String action, JComponent component) {
        return new DialogWrapper(project, true) {
            {
                setTitle(title);
                setOKButtonText(action);
                setCancelButtonText("取消");
                init();
            }
            @Override protected JComponent createCenterPanel() { return component; }
        }.showAndGet();
    }

    static int positionSeconds(String input) {
        String value = input.strip();
        if (value.matches("\\d{1,7}")) return Integer.parseInt(value);
        if (!value.matches("(?:\\d{1,5}:|\\d{1,4}:[0-5]\\d:)[0-5]\\d")) return -1;
        int seconds = 0;
        for (String part : value.split(":")) seconds = seconds * 60 + Integer.parseInt(part);
        return seconds <= 9_999_999 ? seconds : -1;
    }

    static String formatPosition(int seconds) {
        if (seconds >= 3600) {
            return String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
        }
        return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
    }

    record EvidenceClip(int seconds, String excerpt) {}

    static List<EvidenceClip> evidenceClips(String report) {
        var clips = new LinkedHashMap<Integer, EvidenceClip>();
        var matcher = TIMECODE.matcher(report);
        while (matcher.find()) {
            int seconds = Integer.parseInt(matcher.group(1)) * 60 + Integer.parseInt(matcher.group(2));
            clips.putIfAbsent(seconds, new EvidenceClip(seconds, matcher.group(3).strip()));
        }
        return List.copyOf(clips.values());
    }

    private static JPanel row(JComponent... controls) {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        for (var control : controls) panel.add(control);
        return panel;
    }

    private static JPanel buttonGrid(JComponent... controls) {
        JPanel panel = new JPanel(new GridLayout(0, 2, 4, 2));
        panel.setBorder(JBUI.Borders.emptyBottom(2));
        for (var control : controls) panel.add(control);
        return panel;
    }

    private static DefaultListCellRenderer plainRenderer() {
        var renderer = new DefaultListCellRenderer();
        renderer.putClientProperty("html.disable", true);
        return renderer;
    }

    private static JPanel inRow(JComponent left, JComponent right) {
        JPanel panel = new JPanel(new BorderLayout(4, 4));
        panel.setBorder(JBUI.Borders.emptyBottom(4));
        panel.add(left, BorderLayout.CENTER);
        panel.add(right, BorderLayout.EAST);
        return panel;
    }

    private static JButton button(String text, Runnable action) {
        JButton button = new JButton(text);
        button.addActionListener(event -> action.run());
        return button;
    }

    private static JBTextArea readOnlyText() {
        JBTextArea area = new JBTextArea();
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setBorder(JBUI.Borders.empty(7));
        return area;
    }

    private static Course coursePrototype() {
        Course course = new Course();
        course.title = "我的课程";
        return course;
    }

    private record LessonChoice(Lesson lesson, String label) {
        @Override public String toString() { return label; }
    }

}

