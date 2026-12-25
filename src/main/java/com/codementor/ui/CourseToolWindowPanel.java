package com.codementor.ui;

import com.codementor.CodeMentorService;
import com.codementor.context.ContextTarget;
import com.codementor.course.BilibiliCourseSource;
import com.codementor.course.CourseData.CourseChoice;
import com.codementor.course.CourseData.CourseView;
import com.codementor.course.CourseData.LessonView;
import com.codementor.course.CourseData.ResumeChoiceView;
import com.codementor.course.CourseData.ResumeOptionView;
import com.codementor.course.CourseLibraryCore;
import com.codementor.course.CoursePracticeTarget;
import com.codementor.course.CourseQuestionMemory;
import com.codementor.course.CoursePracticeTarget.Capture;
import com.codementor.course.CourseTutor;
import com.codementor.course.CourseTutor.Task;
import com.codementor.course.LessonContent;
import com.codementor.learning.memory.LearnerMemoryBridge;
import com.codementor.learning.memory.LearnerMemorySelector;
import com.codementor.learning.memory.LearnerMemoryService;
import com.codementor.learning.memory.LearnerSignal;
import com.codementor.lang.SourceLanguages;
import com.codementor.course.LocalCourseSource;
import com.codementor.course.LocalSubtitleParser;
import com.codementor.course.ProjectCourseState;
import com.codementor.course.ProjectCourseState.ExerciseView;
import com.codementor.course.SharedCourseLibrary;
import com.codementor.course.handout.HandoutExcerpt;
import com.codementor.course.handout.HandoutPoints;
import com.codementor.model.ModelRequestConfig;
import com.codementor.model.PrivacyFilter;
import com.codementor.player.CoursePlayerService;
import com.codementor.privacy.OutboundRequestGuard;
import com.codementor.review.CancellableRequest;
import com.codementor.review.ModelTaskGuards;
import com.codementor.review.ReviewContext;
import com.codementor.settings.CodeMentorProjectConsent;
import com.codementor.settings.CodeMentorSettings;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileChooser.FileChooser;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.InputValidator;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.Nullable;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JProgressBar;
import javax.swing.JTabbedPane;
import javax.swing.KeyStroke;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.undo.CannotRedoException;
import javax.swing.undo.CannotUndoException;
import javax.swing.undo.UndoManager;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Course tab of the CodeMentor tool window.
 *
 * <p>Course identity, progress, notes, subtitles and conversations come from the IDE-wide
 * {@link CourseLibraryCore}; practice bindings and reports come from this project's
 * {@link ProjectCourseState}. Playback happens in the global {@link CoursePlayerService}, so hiding this
 * tab or closing the project does not stop the video. All methods run on the EDT.
 */
final class CourseToolWindowPanel extends JPanel implements Disposable {
    /** A cited course source that starts with a timestamp; the timestamp itself is parsed by {@link com.codementor.player.Timestamps}. */
    private static final Pattern TIMECODE = Pattern.compile("(?m)^课程依据  (\\[[0-9:]{3,9}])([^\\r\\n]*)");
    private static final com.google.gson.Gson PRETTY_GSON =
            new com.google.gson.GsonBuilder().setPrettyPrinting().create();
    private static final int MAX_QUESTION_DRAFTS = 30;

    private final Project project;
    private final CourseLibraryCore library;
    private final ProjectCourseState exercises;
    private final CoursePlayerService player;
    private final Map<String, String> questionDrafts = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > MAX_QUESTION_DRAFTS;
        }
    };
    private final BilibiliCourseSource source = new BilibiliCourseSource();
    private final ComboBox<CourseChoice> courses = new ComboBox<>();
    private final ComboBox<LessonChoice> lessons = new ComboBox<>();
    private final JBLabel progress = new JBLabel();
    private final JProgressBar progressBar = new JProgressBar(0, 100);
    private final JBLabel status = new JBLabel();
    private final JBLabel playerStatus = new JBLabel();
    private final JPanel playerRow = new JPanel(new BorderLayout(6, 0));
    private final JPanel resumeBanner = new JPanel(new BorderLayout(6, 0));
    private final JBLabel resumeText = new JBLabel();
    /** Chat-style Q&A: learner bubbles on the right, tutor answers on the left, 「导师划线」 while waiting. */
    private final ChatTranscriptPanel conversation = new ChatTranscriptPanel();
    private final CourseMemoryTab memoryTab;
    private final HandoutListView handoutList;
    private final HandoutFlow handoutFlow;
    private final JBTextArea assessment = readOnlyText();
    private final JBTextArea subtitlesView = readOnlyText();
    private final JBTextArea notesEditor = new JBTextArea();
    private final JBScrollPane notesScroll = new JBScrollPane(notesEditor);
    private final JBLabel notesStatus = new JBLabel(" ");
    private final JButton versionsButton = button("其他版本", this::showVersions);
    private final UndoManager notesUndo = new UndoManager();
    private final Timer notesAutosave = new Timer(800, event -> saveNotes());
    private final JBTextArea question = new JBTextArea(3, 20);
    private final JBCheckBox attachCode = new JBCheckBox("附带当前选区或方法（含配置文件）", true);
    /** Off: requests carry no handouts at all (no {@code handouts} field). Remembered across sessions. */
    private final JBCheckBox attachHandouts = new JBCheckBox("附带相关讲义",
            PropertiesComponent.getInstance().getBoolean(ATTACH_HANDOUTS_KEY, true));
    /**
     * The one global 「附带学习记忆」 switch (also in 「更多… → 学习记忆…」 of the code mentor). Off: no
     * {@code learner_memory} field at all.
     */
    private final JBCheckBox attachLearnerMemory = new JBCheckBox("附带学习记忆",
            LearnerMemoryService.getInstance().isAttachEnabled());
    private final LearnerMemoryService.AttachListener attachListener =
            attach -> later(() -> attachLearnerMemory.setSelected(attach));
    private final JTabbedPane details = new JTabbedPane();
    private final JButton add = button("添加", this::importCourse);
    private final JButton manage = button("管理", this::manageCourses);
    private final JButton resume = button("继续学习", this::continueLearning);
    private final JButton play = button("播放本集", this::playSelected);
    private final JButton watch = button("标记已看", this::toggleWatched);
    private final JButton next = button("下一集", this::nextLesson);
    private final JButton subtitle = button("读取字幕", this::loadSubtitles);
    private final JButton lessonMore = button("更多 ▾", this::showLessonMoreMenu);
    private final JButton bind = button("绑定当前方法", this::bindMethod);
    private final JButton openPractice = button("回到练习", this::openPractice);
    private final JButton check = button("检查练习", this::assess);
    /** Practice binding and checking use Java PSI: only in an IDE with the Java plugin (not PyCharm, GoLand, CLion). */
    private final boolean javaPractice = SourceLanguages.javaAvailable();
    private final JButton seek = button("回看课程依据", this::seekEvidence);
    private final JButton selfTest = button("回答自测", this::answerSelfTest);
    private final JButton ask = button("问导师", this::ask);
    private final JButton cancel = button("取消", this::cancelCurrent);
    private final JButton showPlayer = button("显隐", () -> CoursePlayerService.getInstance().toggleVisible());
    private final JButton closePlayer = button("关闭", () -> CoursePlayerService.getInstance().close());
    private final JComponent[] lessonControls = {resume, play, watch, subtitle, lessonMore, bind, ask, question, attachCode,
            attachHandouts, attachLearnerMemory};
    private final CourseLibraryCore.Listener libraryListener = new CourseLibraryCore.Listener() {
        @Override public void catalogChanged() { onCatalogChanged(); }

        @Override public void contentChanged(LessonContent.Snapshot snapshot) { onContentChanged(snapshot); }
    };

    private String courseId = "";
    private String lessonId = "";
    private CourseView course;
    private LessonView lesson;
    private LessonContent.Snapshot content;
    private List<CourseChoice> renderedCourses = List.of();
    private String renderedSubtitles;
    private String renderedAssessment;
    private Map<String, Long> lastPrunedTombstones = Map.of();
    private boolean updating;
    private boolean applyingNotes;
    private boolean notesDirty;
    private long notesRevision;
    private volatile boolean disposed;
    private String operation;
    private String operationMessage;
    private CancellableRequest pending;

    static final String ATTACH_HANDOUTS_KEY = "CodeMentor.course.attachHandouts";

    CourseToolWindowPanel(Project project) {
        super(new BorderLayout(0, JBUI.scale(6)));
        this.project = project;
        library = SharedCourseLibrary.getInstance();
        handoutFlow = new HandoutFlow(project, library, this::setStatus, () -> disposed);
        handoutList = new HandoutListView(library, handoutFlow, () -> lessonId, this::generateHandoutPoints);
        memoryTab = new CourseMemoryTab(handoutList,
                new CourseMemoryPanel(library), new LearnerMemoryView(project, this::openLearnerLesson));
        exercises = ProjectCourseState.getInstance(project);
        player = CoursePlayerService.getInstance();
        setBorder(JBUI.Borders.empty(8, 10));
        courses.setRenderer(plainRenderer());
        lessons.setRenderer(plainRenderer());
        courses.setPrototypeDisplayValue(new CourseChoice("", "我的课程"));
        lessons.setPrototypeDisplayValue(new LessonChoice("", "", false, "第 000 集"));
        courses.getAccessibleContext().setAccessibleName("我的课程");
        lessons.getAccessibleContext().setAccessibleName("课节目录");
        add.setToolTipText("添加 / 刷新 B 站或本地视频课程");
        manage.setToolTipText("课程管理：手动导入目录、重命名或移除课程");
        resume.setToolTipText("打开浮动播放器并从当前课程续学位置继续");
        play.setToolTipText("在浮动播放器中播放当前选中的课节");
        lessonMore.setToolTipText("记时间点、标记前面已看等课节操作");
        showPlayer.setToolTipText("显示或隐藏浮动课程播放器");
        closePlayer.setToolTipText("保存进度并关闭浮动课程播放器");
        courses.addActionListener(event -> {
            if (!updating && courses.getSelectedItem() instanceof CourseChoice item) selectCourse(item.id());
        });
        lessons.addActionListener(event -> {
            if (!updating && lessons.getSelectedItem() instanceof LessonChoice item) {
                selectLesson(item.id());
            }
        });

        JPanel top = new JPanel();
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));

        // 第 1 行：课程选择 + 添加 / 管理
        JPanel courseRow = new JPanel(new BorderLayout(JBUI.scale(4), 0));
        courseRow.setBorder(JBUI.Borders.emptyBottom(4));
        courseRow.add(courses, BorderLayout.CENTER);
        JPanel courseBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, JBUI.scale(4), 0));
        courseBtns.setOpaque(false);
        courseBtns.add(add);
        courseBtns.add(manage);
        courseRow.add(courseBtns, BorderLayout.EAST);
        top.add(courseRow);

        MentorUi.accentSurface(resumeBanner);
        resumeText.setFont(JBUI.Fonts.smallFont());
        resumeBanner.add(resumeText, BorderLayout.CENTER);
        resumeBanner.add(button("选择续学位置", this::chooseResume), BorderLayout.EAST);
        resumeBanner.setVisible(false);
        top.add(resumeBanner);

        // 第 2 行：课节选择 + 下一集
        top.add(inRow(lessons, next));

        // 第 3 行：进度文字 + 轻量进度条
        JPanel progressBlock = new JPanel(new BorderLayout(0, JBUI.scale(3)));
        progressBlock.setBorder(JBUI.Borders.empty(2, 2, 6, 2));
        progress.setForeground(JBColor.GRAY);
        progress.setFont(JBUI.Fonts.smallFont());
        progressBar.setBorderPainted(false);
        progressBar.setPreferredSize(new Dimension(0, JBUI.scale(4)));
        progressBar.setForeground(MentorUi.ACCENT);
        progressBlock.add(progress, BorderLayout.NORTH);
        progressBlock.add(progressBar, BorderLayout.SOUTH);
        top.add(progressBlock);

        // 第 4 行：紧凑单区学习操作栏（自适应换行，窄侧栏不裁切）
        JPanel actionBar = new JPanel(new WrapLayout(FlowLayout.LEFT, JBUI.scale(4), JBUI.scale(3)));
        actionBar.setBorder(JBUI.Borders.emptyBottom(4));
        actionBar.add(resume);
        actionBar.add(play);
        actionBar.add(watch);
        actionBar.add(subtitle);
        actionBar.add(lessonMore);
        top.add(actionBar);

        // 播放器实时状态条：仅在播放器打开或有提示消息时显示，平时把垂直空间留给内容区
        MentorUi.accentSurface(playerRow);
        playerStatus.setFont(JBUI.Fonts.smallFont());
        playerRow.add(playerStatus, BorderLayout.CENTER);
        JPanel playerBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, JBUI.scale(4), 0));
        playerBtns.setOpaque(false);
        playerBtns.add(showPlayer);
        playerBtns.add(closePlayer);
        playerRow.add(playerBtns, BorderLayout.EAST);
        playerRow.setVisible(false);
        top.add(playerRow);
        add(top, BorderLayout.NORTH);

        JBScrollPane conversationScroll = new JBScrollPane(conversation);
        conversationScroll.setBorder(JBUI.Borders.empty());
        conversationScroll.getViewport().setBackground(JBColor.PanelBackground);
        details.addTab("问答", conversationScroll);
        details.addTab("笔记", notesPanel());
        details.addTab("字幕", new JBScrollPane(subtitlesView));
        JPanel result = new JPanel(new BorderLayout(0, JBUI.scale(4)));
        JPanel practiceTop = new JPanel(new WrapLayout(FlowLayout.LEFT, JBUI.scale(4), JBUI.scale(3)));
        practiceTop.setBorder(BorderFactory.createCompoundBorder(
                JBUI.Borders.customLineBottom(JBColor.border()),
                JBUI.Borders.empty(4, 2)));
        if (!javaPractice) {
            String javaOnly = "绑定练习和检查练习只支持 Java 方法，需要在 IntelliJ IDEA 中使用。";
            bind.setToolTipText(javaOnly);
            check.setToolTipText(javaOnly);
        }
        practiceTop.add(bind);
        practiceTop.add(openPractice);
        practiceTop.add(check);
        result.add(practiceTop, BorderLayout.NORTH);
        result.add(new JBScrollPane(assessment), BorderLayout.CENTER);
        JPanel practiceBottom = new JPanel(new WrapLayout(FlowLayout.LEFT, JBUI.scale(4), JBUI.scale(3)));
        practiceBottom.add(seek);
        practiceBottom.add(selfTest);
        result.add(practiceBottom, BorderLayout.SOUTH);
        details.addTab("练习报告", result);
        details.addTab("记忆", memoryTab);
        details.addChangeListener(event -> memoryTab.setActive(details.getSelectedComponent() == memoryTab));
        add(details, BorderLayout.CENTER);

        question.setLineWrap(true);
        question.setWrapStyleWord(true);
        question.setBorder(JBUI.Borders.empty(2, 4));
        question.getEmptyText().setText("输入问题，Ctrl+Enter 发送…");
        question.getAccessibleContext().setAccessibleName("向跟课导师提问");
        question.registerKeyboardAction(event -> ask(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, KeyEvent.CTRL_DOWN_MASK), JComponent.WHEN_FOCUSED);
        JPanel composer = new JPanel(new BorderLayout(0, JBUI.scale(4)));
        composer.setBorder(JBUI.Borders.emptyTop(2));
        composer.add(new RoundedInputPanel(question), BorderLayout.NORTH);
        JPanel questionActions = new JPanel(new BorderLayout(JBUI.scale(4), 0));
        attachCode.setFont(JBUI.Fonts.smallFont());
        if (!javaPractice) attachCode.setText("附带当前选区或函数（含配置文件）");
        attachCode.setToolTipText("<html>" + (javaPractice ? "Java 文件：选区，没有选区时附带光标所在方法。<br>" : "")
                + "Python 文件：选区，没有选区时附带光标所在的 def / async def 函数（最多 "
                + com.codementor.course.ConfigFileContext.MAX_SELECTION_CHARS + " 字），不在函数里时附带光标附近一段。<br>"
                + "Go、C、C++ 文件：同样按选区、光标所在函数（Go 的 func，C/C++ 的函数定义）、光标附近一段的顺序附带。<br>"
                + "XML、YAML、properties、Gradle、TOML、JSON 配置文件：选区（最多 "
                + com.codementor.course.ConfigFileContext.MAX_SELECTION_CHARS + " 字），没有选区时附带光标附近一段（最多 "
                + com.codementor.course.ConfigFileContext.MAX_NEARBY_CHARS + " 字）。<br>"
                + "发送前会脱敏，并遵守文件排除规则；开启预览时可以看到全部内容。</html>");
        attachHandouts.setFont(JBUI.Fonts.smallFont());
        attachHandouts.setToolTipText("按问题从这门课的讲义中找出相关章节一起发送，发送预览里可以看到全部内容");
        attachHandouts.addActionListener(event ->
                PropertiesComponent.getInstance().setValue(ATTACH_HANDOUTS_KEY, attachHandouts.isSelected(), true));
        JPanel attachOptions = new JPanel(new WrapLayout(FlowLayout.LEFT, 0, 0));
        attachOptions.setOpaque(false);
        attachOptions.add(attachCode);
        attachOptions.add(attachHandouts);
        attachLearnerMemory.setFont(JBUI.Fonts.smallFont());
        attachLearnerMemory.setToolTipText("按问题附带你以往卡点的摘要（不含源码），发送预览里可以看到全部内容");
        attachLearnerMemory.addActionListener(event ->
                LearnerMemoryService.getInstance().setAttachEnabled(attachLearnerMemory.isSelected()));
        attachOptions.add(attachLearnerMemory);
        questionActions.add(attachOptions, BorderLayout.CENTER);
        JPanel sendRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, JBUI.scale(4), 0));
        sendRow.setOpaque(false);
        cancel.setVisible(false);
        sendRow.add(cancel);
        sendRow.add(ask);
        questionActions.add(sendRow, BorderLayout.SOUTH);
        composer.add(questionActions, BorderLayout.CENTER);
        status.setForeground(JBColor.GRAY);
        status.setFont(JBUI.Fonts.smallFont());
        composer.add(status, BorderLayout.SOUTH);
        add(composer, BorderLayout.SOUTH);

        library.addListener(libraryListener);
        LearnerMemoryService.getInstance().addAttachListener(attachListener);
        player.addListener(this::playerChanged, this);
        if (library.isLoaded()) {
            rebuildCourses(exercises.activeCourseId());
        } else {
            setStatus("正在读取课程库…");
            updateActions();
            library.whenLoaded().whenComplete((ignored, error) -> later(() -> {
                if (error != null) setStatus("课程库读取失败，请查看 IDE 日志。");
                else rebuildCourses(exercises.activeCourseId());
            }));
        }
    }

    private void showLessonMoreMenu() {
        JPopupMenu menu = new JPopupMenu();
        var posItem = menu.add("记时间点…");
        posItem.setEnabled(lesson != null && operation == null);
        posItem.addActionListener(event -> rememberPosition());
        var earlierItem = menu.add("标记前面已看");
        earlierItem.setEnabled(lesson != null && operation == null && lessons.getSelectedIndex() > 0);
        earlierItem.addActionListener(event -> markEarlier());
        menu.addSeparator();
        var bindItem = menu.add("绑定当前 Java 方法为练习");
        bindItem.setEnabled(javaPractice && lesson != null && operation == null);
        bindItem.addActionListener(event -> bindMethod());
        ExerciseView exercise = lesson == null ? null : exercises.exercise(courseId, lessonId);
        var checkItem = menu.add("检查本集练习");
        checkItem.setEnabled(javaPractice && lesson != null && operation == null && exercise != null && exercise.bound());
        checkItem.addActionListener(event -> assess());
        menu.addSeparator();
        boolean canImport = lesson != null && course != null && operation == null && !handoutFlow.isBusy();
        var importHandout = menu.add("导入本集讲义…");
        importHandout.setEnabled(canImport);
        importHandout.addActionListener(event -> handoutFlow.importFiles(course, lessonId));
        var pasteHandout = menu.add("粘贴本集讲义…");
        pasteHandout.setEnabled(canImport);
        pasteHandout.addActionListener(event -> handoutFlow.paste(course, lessonId));
        var pointsItem = menu.add(HandoutPointsPanel.GENERATE + "…");
        pointsItem.setEnabled(lesson != null && course != null && operation == null && lesson.hasHandouts());
        pointsItem.addActionListener(event -> {
            memoryTab.showHandouts();
            details.setSelectedComponent(memoryTab);
            generateHandoutPoints();
        });
        var linkHandout = menu.add("从公开链接导入本集讲义…");
        linkHandout.setEnabled(canImport);
        linkHandout.addActionListener(event -> handoutFlow.importLink(course, lessonId));
        menu.show(lessonMore, 0, lessonMore.getHeight());
    }

    // ------------------------------------------------------------------ selection and rendering

    private JPanel notesPanel() {
        notesEditor.setLineWrap(true);
        notesEditor.setWrapStyleWord(true);
        notesEditor.setBorder(JBUI.Borders.empty(7));
        notesEditor.getEmptyText().setText("在这里记笔记、贴代码片段（自动保存，Ctrl+S 立即保存）");
        notesEditor.getAccessibleContext().setAccessibleName("本集笔记");
        notesEditor.getDocument().addUndoableEditListener(event -> {
            if (!applyingNotes) notesUndo.addEdit(event.getEdit());
        });
        notesEditor.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { notesEdited(); }

            @Override public void removeUpdate(DocumentEvent e) { notesEdited(); }

            @Override public void changedUpdate(DocumentEvent e) {}
        });
        notesEditor.registerKeyboardAction(event -> flushNotes(),
                KeyStroke.getKeyStroke(KeyEvent.VK_S, KeyEvent.CTRL_DOWN_MASK), JComponent.WHEN_FOCUSED);
        notesEditor.registerKeyboardAction(event -> {
            try {
                if (notesUndo.canUndo()) notesUndo.undo();
            } catch (CannotUndoException ignored) {
                // nothing to undo
            }
        }, KeyStroke.getKeyStroke(KeyEvent.VK_Z, KeyEvent.CTRL_DOWN_MASK), JComponent.WHEN_FOCUSED);
        notesEditor.registerKeyboardAction(event -> {
            try {
                if (notesUndo.canRedo()) notesUndo.redo();
            } catch (CannotRedoException ignored) {
                // nothing to redo
            }
        }, KeyStroke.getKeyStroke(KeyEvent.VK_Y, KeyEvent.CTRL_DOWN_MASK), JComponent.WHEN_FOCUSED);
        notesAutosave.setRepeats(false);
        notesStatus.setForeground(JBColor.GRAY);
        notesStatus.setFont(JBUI.Fonts.smallFont());
        JPanel panel = new JPanel(new BorderLayout(0, 4));
        panel.add(notesScroll, BorderLayout.CENTER);
        JPanel footer = new JPanel(new BorderLayout(4, 0));
        footer.setBorder(JBUI.Borders.empty(0, 2));
        footer.add(notesStatus, BorderLayout.CENTER);
        footer.add(versionsButton, BorderLayout.EAST);
        versionsButton.setVisible(false);
        panel.add(footer, BorderLayout.SOUTH);
        return panel;
    }

    private void rebuildCourses(String activeId) {
        selectCourse(syncCourseCombo(activeId));
    }

    private String syncCourseCombo(String preferredId) {
        List<CourseChoice> choices = library.courseChoices();
        int index = choices.isEmpty() ? -1 : 0;
        for (int i = 0; i < choices.size(); i++) {
            if (choices.get(i).id().equals(preferredId)) {
                index = i;
                break;
            }
        }
        updating = true;
        try {
            if (!choices.equals(renderedCourses)) {
                courses.setModel(new DefaultComboBoxModel<>(choices.toArray(CourseChoice[]::new)));
                renderedCourses = choices;
            }
            if (courses.getSelectedIndex() != index) courses.setSelectedIndex(index);
        } finally {
            updating = false;
        }
        return index < 0 ? "" : choices.get(index).id();
    }

    private void selectCourse(String id) {
        CourseView selected = id.isEmpty() ? null : library.course(id);
        String selectedId = selected == null ? "" : selected.id();
        boolean changed = !selectedId.equals(courseId);
        if (changed) exercises.setActiveCourseId(selectedId);
        courseId = selectedId;
        course = selected;
        LessonView active = selected == null || changed ? null : selected.lesson(lessonId);
        if (active == null && selected != null) active = selected.resumeLesson();
        selectLesson(active == null ? "" : active.id());
    }

    private void selectLesson(String id) {
        if (!id.equals(lessonId)) {
            flushNotes();
            if (!lessonId.isEmpty() && !question.getText().isBlank()) questionDrafts.put(draftKey(), question.getText());
            else if (!lessonId.isEmpty()) questionDrafts.remove(draftKey());
            lessonId = id;
            String draft = questionDrafts.remove(draftKey());
            question.setText(draft == null ? "" : draft);
            content = null;
            conversation.hideWaiting();
            details.setSelectedIndex(0);
            setStatus(id.isEmpty() ? "点上方「添加」导入 B 站或本地视频课程。" : "");
            loadContent();
        }
        lesson = course == null ? null : course.lesson(lessonId);
        refresh();
    }

    private String draftKey() {
        return courseId + "\u0000" + lessonId;
    }

    private void loadContent() {
        if (course == null || lessonId.isEmpty()) {
            showNotes("", false);
            return;
        }
        String wantedCourse = courseId;
        String wantedLesson = lessonId;
        library.content(wantedCourse, wantedLesson).whenComplete((snapshot, error) -> later(() -> {
            if (!wantedCourse.equals(courseId) || !wantedLesson.equals(lessonId)) return;
            if (error != null) {
                setStatus("本集材料读取失败，请稍后重试。");
                return;
            }
            content = snapshot;
            showNotes(snapshot.notes(), true);
            refresh();
        }));
    }

    private void refresh() {
        syncLessonCombo();
        updateResumeBanner();
        memoryTab.showCourse(course);

        if (lesson == null) {
            progress.setText("尚未添加课程");
            progressBar.setVisible(false);
            conversation.showPlaceholder("点上方「添加」粘贴 B 站链接，或直接导入本地视频文件夹。");
            setTextIfChanged(assessment, "", false, renderedAssessment, v -> renderedAssessment = v);
            setTextIfChanged(subtitlesView, "", false, renderedSubtitles, v -> renderedSubtitles = v);
            question.setToolTipText("添加课节后即可提问");
        } else {
            exercises.invalidateIfMaterialChanged(courseId, lessonId, lesson.materialHash());
            ExerciseView exercise = exercises.exercise(courseId, lessonId);
            int totalLessons = course.lessons().size();
            int watched = 0;
            for (LessonView item : course.lessons()) if (item.watched()) watched++;
            progress.setText("已看 " + watched + "/" + totalLessons + " 集  ·  "
                    + "本项目已检查 " + exercises.assessedCount(courseId) + " 集"
                    + (lesson.seconds() > 0 ? "  ·  上次看到 " + formatPosition(lesson.seconds()) : ""));
            progressBar.setVisible(totalLessons > 0);
            progressBar.setValue(totalLessons == 0 ? 0 : (int) Math.round(watched * 100.0 / totalLessons));
            watch.setText(lesson.watched() ? "取消已看" : "标记已看");
            subtitle.setText(lesson.isLocal() ? "导入字幕" : "读取字幕");
            subtitle.setToolTipText(lesson.isLocal()
                    ? "选择本地 .srt 或 .vtt 字幕文件导入本集" : "尝试读取本集 B 站公开字幕");
            openPractice.setToolTipText(exercise.practicePath() + " " + exercise.practiceName());
            if (content == null) {
                conversation.showPlaceholder("正在加载本集笔记与字幕…");
                setTextIfChanged(subtitlesView, "", false, renderedSubtitles, v -> renderedSubtitles = v);
            } else {
                if (content.conversation().isEmpty()) {
                    conversation.showPlaceholder(draftKey(), "有不懂的地方可以直接问，也可以在编辑器里选中代码一起发。");
                } else {
                    conversation.showExchanges(draftKey(), content.conversation());
                }
                String subText = content.subtitles().isBlank()
                        ? "本集还没有字幕，点上方「" + (lesson.isLocal() ? "导入字幕" : "读取字幕") + "」获取。"
                        : content.subtitles();
                setTextIfChanged(subtitlesView, subText, false, renderedSubtitles, v -> renderedSubtitles = v);
            }
            int versions = content == null ? 0 : content.alternates().size();
            versionsButton.setVisible(versions > 0);
            versionsButton.setText("其他版本 (" + versions + ")");
            String report = exercise.practiceName().isBlank()
                    ? "把光标放在你的练习方法里，点上方「绑定当前方法」即可关联本集（仅对当前项目生效）。"
                    : "本集练习（本项目）  " + exercise.practiceName() + "\n" + exercise.practicePath();
            if (!exercise.assessment().isBlank()) report += "\n\n" + exercise.assessment();
            if (!exercise.selfTest().isBlank()) report += "\n\n独立自测  " + exercise.selfTest();
            if (!exercise.selfTestResult().isBlank()) report += "\n\n" + exercise.selfTestResult();
            setTextIfChanged(assessment, report, false, renderedAssessment, v -> renderedAssessment = v);
            question.setToolTipText("输入问题，按 Ctrl+Enter 发送");
        }
        updateActions();
    }

    private void syncLessonCombo() {
        List<LessonView> list = course == null ? List.of() : course.lessons();
        // Progress ticks change seconds, not the labels. Rebuild only when a displayed field changes.
        boolean rebuild = lessons.getItemCount() != list.size();
        int index = -1;
        for (int i = 0; i < list.size(); i++) {
            LessonView item = list.get(i);
            if (!rebuild && !lessons.getItemAt(i).matches(item)) rebuild = true;
            if (item.id().equals(lessonId)) index = i;
        }
        updating = true;
        try {
            if (rebuild) {
                LessonChoice[] choices = new LessonChoice[list.size()];
                for (int i = 0; i < choices.length; i++) choices[i] = LessonChoice.of(list.get(i), i);
                lessons.setModel(new DefaultComboBoxModel<>(choices));
            }
            if (index >= 0 && lessons.getSelectedIndex() != index) lessons.setSelectedIndex(index);
        } finally {
            updating = false;
        }
    }

    private static void setTextIfChanged(JBTextArea target, String nextText, boolean scrollToEnd,
                                         @Nullable String previous, Consumer<String> remember) {
        if (Objects.equals(previous, nextText)) return;
        target.setText(nextText);
        target.setCaretPosition(scrollToEnd ? target.getDocument().getLength() : 0);
        remember.accept(nextText);
    }

    private void updateActions() {
        boolean idle = operation == null;
        boolean loaded = library.isLoaded();
        boolean available = idle && lesson != null;
        ExerciseView exercise = lesson == null ? null : exercises.exercise(courseId, lessonId);
        boolean bound = available && exercise.bound();
        courses.setEnabled(idle && courses.getItemCount() > 0);
        lessons.setEnabled(available);
        add.setEnabled(idle && loaded);
        manage.setEnabled(idle && loaded);
        for (var control : lessonControls) {
            control.setEnabled(available);
        }
        bind.setEnabled(available && javaPractice);
        notesEditor.setEditable(lesson != null && content != null);
        next.setEnabled(available && lessons.getSelectedIndex() + 1 < lessons.getItemCount());
        openPractice.setEnabled(bound && javaPractice);
        check.setEnabled(bound && javaPractice);
        selfTest.setEnabled(available && !exercise.selfTest().isBlank());
        seek.setEnabled(available && !evidenceClips(exercise.assessment()).isEmpty());
        cancel.setEnabled(!idle);
        cancel.setVisible(!idle);
        if (handoutList != null) handoutList.setPointsBusy(!idle || handoutFlow.isBusy());
    }

    private void onCatalogChanged() {
        if (disposed) return;
        Map<String, Long> tombstones = library.tombstones();
        if (!tombstones.equals(lastPrunedTombstones)) {
            exercises.prune(tombstones);
            lastPrunedTombstones = tombstones;
        }
        String selected = syncCourseCombo(courseId.isEmpty() ? exercises.activeCourseId() : courseId);
        if (!courseId.isEmpty() && !selected.equals(courseId)) {
            setStatus("这门课程已从本机课程库移除。");
            lessonId = "";
        }
        selectCourse(selected);
    }

    private void onContentChanged(LessonContent.Snapshot snapshot) {
        if (disposed || !snapshot.courseId().equals(courseId) || !snapshot.lessonId().equals(lessonId)) return;
        content = snapshot;
        if (!notesDirty && !notesEditor.getText().equals(snapshot.notes())) syncNotesFromElsewhere(snapshot.notes());
        refresh();
    }

    /**
     * Another editor (usually the floating player's notes pane, autosaving while the learner types there)
     * changed the shared notes. Keep the caret and scroll position here instead of jumping to the top on
     * every autosave. Undo history is dropped because its offsets refer to the replaced text.
     */
    private void syncNotesFromElsewhere(String text) {
        int caret = notesEditor.getCaretPosition();
        java.awt.Point view = notesScroll.getViewport().getViewPosition();
        applyingNotes = true;
        try {
            notesAutosave.stop();
            notesEditor.setText(text);
            notesEditor.setCaretPosition(Math.min(caret, notesEditor.getDocument().getLength()));
            notesUndo.discardAllEdits();
            notesDirty = false;
            notesStatus.setText("已同步浮动播放器中的修改");
        } finally {
            applyingNotes = false;
        }
        notesScroll.getViewport().setViewPosition(view);
    }

    private void playerChanged(CoursePlayerService.State state) {
        if (disposed) return;
        boolean showBar = state.open() || !state.message().isBlank();
        String text;
        if (state.open()) {
            String mode = state.mode() == com.codementor.player.PlaybackTracker.Mode.EVIDENCE ? "回看依据" : "正在学习";
            text = mode + "：" + state.lessonTitle() + "（" + state.host() + "）";
        } else {
            text = "";
        }
        if (!state.message().isBlank()) text = text.isEmpty() ? state.message() : text + " · " + state.message();
        playerStatus.setText(text);
        playerStatus.setToolTipText(text);
        showPlayer.setVisible(state.open());
        closePlayer.setVisible(state.open());
        showPlayer.setEnabled(state.open());
        closePlayer.setEnabled(state.open());
        if (playerRow.isVisible() != showBar) {
            playerRow.setVisible(showBar);
            revalidate();
        }
    }

    private void updateResumeBanner() {
        ResumeChoiceView choice = pendingChoice();
        resumeBanner.setVisible(choice != null);
        if (choice != null) resumeText.setText("旧版本里这门课有 " + choice.options().size() + " 处不同进度，选一个作为当前进度。");
    }

    private @Nullable ResumeChoiceView pendingChoice() {
        if (courseId.isEmpty()) return null;
        for (ResumeChoiceView choice : library.resumeChoices()) if (choice.courseId().equals(courseId)) return choice;
        return null;
    }

    // ------------------------------------------------------------------ catalogue commands

    private void importCourse() {
        JPopupMenu menu = new JPopupMenu();
        menu.add("从 B 站链接添加 / 刷新…").addActionListener(event -> importBilibiliCourse());
        menu.add("导入本地视频或文件夹…").addActionListener(event -> importLocalCourse());
        if (course != null && course.isLocal() && !course.sourceRoot().isBlank()) {
            menu.addSeparator();
            menu.add("刷新当前本地文件夹").addActionListener(event -> refreshLocalCourse());
        }
        menu.show(add, 0, add.getHeight());
    }

    private void importBilibiliCourse() {
        String link = Messages.showInputDialog(project, "粘贴 B 站视频、分 P 或合集链接。", "添加或刷新课程", null);
        if (link == null || link.isBlank()) return;
        runIo("正在读取课程目录…", () -> source.load(link), imported -> {
            CourseView refreshed;
            try {
                refreshed = library.importCourse(imported);
            } catch (IllegalArgumentException | IllegalStateException error) {
                setStatus(error.getMessage());
                return;
            }
            courseId = "";
            rebuildCourses(refreshed.id());
            setStatus("已保存 " + refreshed.lessons().size() + " 集课程目录，所有项目都能看到。");
        });
    }

    private void importLocalCourse() {
        FileChooserDescriptor descriptor = new FileChooserDescriptor(true, true, false, false, false, true)
                .withTitle("选择本地视频或课程文件夹")
                .withDescription("可一次选中多个视频文件，或直接选择一个/多个课程文件夹（支持 mp4 / webm / mkv / mov / m4v / avi / flv）。")
                .withFileFilter(file -> file.isDirectory() || isSupportedLocalVideo(file));
        VirtualFile[] chosen = FileChooser.chooseFiles(descriptor, project, null);
        if (chosen.length == 0) return;
        List<Path> paths = new ArrayList<>(chosen.length);
        for (VirtualFile file : chosen) {
            try {
                paths.add(file.toNioPath());
            } catch (UnsupportedOperationException ignored) {
                // Skip non-local virtual files.
            }
        }
        if (paths.isEmpty()) {
            setStatus("所选条目不是本地文件或文件夹。");
            return;
        }
        runIo("正在扫描本地视频…", () -> LocalCourseSource.scan(paths, true), scan -> {
            LocalCourseImportDialog dialog = new LocalCourseImportDialog(project, paths, scan);
            if (!dialog.showAndGet()) return;
            LocalCourseImportDialog.Result confirmed = dialog.result();
            CourseView saved;
            try {
                saved = library.importCourse(LocalCourseSource.buildCourse(
                        confirmed.title(), confirmed.sourceRoot(), confirmed.recursive(), confirmed.selected()));
            } catch (IllegalArgumentException | IllegalStateException error) {
                setStatus(error.getMessage());
                return;
            }
            courseId = "";
            rebuildCourses(saved.id());
            if (confirmed.importSubtitles()) {
                importDiscoveredSubtitles(saved.id(), confirmed.selected(),
                        "已保存 " + saved.lessons().size() + " 集本地课程");
            } else {
                setStatus("已保存 " + saved.lessons().size() + " 集本地课程，所有项目都能看到。");
            }
        });
    }

    private void refreshLocalCourse() {
        if (course == null || course.sourceRoot().isBlank()) return;
        String sourceRoot = course.sourceRoot();
        CourseView before = course;
        String currentTitle = course.title();
        boolean recursive = course.recursive();
        // The folder may live on a slow or disconnected drive: check it on the I/O thread, not the EDT.
        runIo("正在刷新本地课程文件夹…", () -> {
            Path root;
            try {
                root = Path.of(sourceRoot);
            } catch (java.nio.file.InvalidPathException invalid) {
                throw new IOException("原课程文件夹路径无效：" + sourceRoot);
            }
            if (!Files.isDirectory(root)) throw new IOException("原课程文件夹不存在或已移动：" + sourceRoot);
            return LocalCourseSource.scan(List.of(root), recursive);
        }, scan -> {
            CourseView refreshed;
            try {
                refreshed = library.importCourse(LocalCourseSource.buildCourse(
                        currentTitle, scan.sourceRoot(), recursive, scan.lessons()));
            } catch (IllegalArgumentException | IllegalStateException error) {
                setStatus(error.getMessage());
                return;
            }
            rebuildCourses(refreshed.id());
            importDiscoveredSubtitles(refreshed.id(), LocalCourseSource.subtitlesToImportOnRefresh(before, scan.lessons()),
                    "已刷新 " + refreshed.lessons().size() + " 集本地课程");
        });
    }

    /**
     * Imports sibling subtitle files in the background. The status says so right away (the folder scan is
     * already finished), and a lesson that is playing locally reloads so its new subtitle track appears,
     * just like after importing a subtitle by hand.
     */
    java.util.concurrent.Future<?> importDiscoveredSubtitles(String targetCourseId,
                                                            List<LocalCourseSource.ScannedLesson> lessonsToScan,
                                                            String baseMessage) {
        List<LocalCourseSource.ScannedLesson> withSubs = lessonsToScan.stream()
                .filter(item -> item.subtitlePath() != null).toList();
        if (withSubs.isEmpty()) {
            setStatus(baseMessage + "，所有项目都能看到。");
            return java.util.concurrent.CompletableFuture.completedFuture(null);
        }
        setStatus(baseMessage + "，正在导入 " + withSubs.size() + " 个字幕…");
        return AppExecutorUtil.getAppExecutorService().submit(() -> {
            List<String> imported = new ArrayList<>();
            for (LocalCourseSource.ScannedLesson item : withSubs) {
                try {
                    String transcript = LocalSubtitleParser.toTranscript(item.subtitlePath());
                    // Count only subtitles that actually reached disk; this runs on a pooled thread.
                    library.updateSubtitles(targetCourseId, item.lessonId(), transcript)
                            .thenCompose(CourseLibraryCore.Accepted::durable)
                            .get(30, java.util.concurrent.TimeUnit.SECONDS);
                    imported.add(item.lessonId());
                } catch (IOException | RuntimeException | java.util.concurrent.ExecutionException
                         | java.util.concurrent.TimeoutException ignored) {
                    // Skip unreadable or unsaved individual subtitle files without blocking course import.
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            int count = imported.size();
            later(() -> {
                for (String lessonKey : imported) player.reloadLocalIfPlaying(targetCourseId, lessonKey);
                setStatus(baseMessage + (count > 0 ? "，自动导入 " + count + " 个字幕。" : "，所有项目都能看到。"));
            });
        });
    }

    /** The "记时间点…" item of the lesson menu; popup menus cannot be opened in headless tests. */
    void rememberPositionForTests() {
        rememberPosition();
    }

    String statusTextForTests() {
        return status.getText();
    }

    private static boolean isSupportedLocalVideo(VirtualFile file) {
        try {
            return LocalCourseSource.isVideoFile(file.toNioPath());
        } catch (UnsupportedOperationException ignored) {
            return false;
        }
    }

    private void manageCourses() {
        JPopupMenu menu = new JPopupMenu();
        menu.add("手动导入目录").addActionListener(event -> manualCourse());
        var rename = menu.add("重命名课程");
        rename.setEnabled(course != null);
        rename.addActionListener(event -> renameCourse());
        var choose = menu.add("选择续学位置");
        choose.setEnabled(pendingChoice() != null);
        choose.addActionListener(event -> chooseResume());
        menu.addSeparator();
        var importHandouts = menu.add("导入课程讲义（文件或文件夹）…");
        importHandouts.setEnabled(course != null && !handoutFlow.isBusy());
        importHandouts.addActionListener(event -> handoutFlow.importFiles(course, null));
        var linkHandouts = menu.add("从公开链接导入讲义…");
        linkHandouts.setEnabled(course != null && !handoutFlow.isBusy());
        linkHandouts.addActionListener(event -> handoutFlow.importLink(course, null));
        var manageHandouts = menu.add("管理讲义…");
        manageHandouts.setEnabled(course != null);
        manageHandouts.addActionListener(event -> {
            memoryTab.showHandouts();
            details.setSelectedComponent(memoryTab);
        });
        menu.add("导出学习资料…").addActionListener(event -> StructuredExportUi.start(project, courseId));
        menu.addSeparator();
        var remove = menu.add("移除课程…");
        remove.setEnabled(course != null);
        remove.addActionListener(event -> removeCourse());
        menu.show(manage, 0, manage.getHeight());
    }

    private void renameCourse() {
        if (course == null) return;
        String id = courseId;
        String title = Messages.showInputDialog(project, "新的课程名称（只改名称，学习记录保持不变）。", "重命名课程", null,
                course.title(), null);
        if (title == null) return;
        try {
            library.rename(id, title);
            setStatus("已重命名课程。");
        } catch (IllegalArgumentException | IllegalStateException error) {
            setStatus(error.getMessage());
        }
    }

    static String removalWarning(String title) {
        return "将从本机课程库移除「" + title + "」。\n\n"
                + "· 所有项目共享的课程目录、播放进度、已看标记、笔记、字幕、导师问答和这门课的提问记忆都会被删除。\n"
                + "· 每个项目中这门课的练习绑定、练习报告和自测记录也会删除：已打开的项目立即删除，其他项目下次打开时删除。\n"
                + "· 旧版本项目工作区里的同一门课不会再被迁移回来。\n"
                + "· 之后重新导入这门课，会从空白记录开始。\n\n此操作无法撤销。";
    }

    private void removeCourse() {
        if (course == null) return;
        String id = courseId;
        if (Messages.showYesNoDialog(project, removalWarning(course.title()), "移除课程", "移除", "取消",
                Messages.getWarningIcon()) != Messages.YES) return;
        exercises.removeCourse(id);
        library.remove(id);
        setStatus("已移除课程及其学习记录。");
    }

    private void chooseResume() {
        ResumeChoiceView choice = pendingChoice();
        if (choice == null) return;
        String[] labels = new String[choice.options().size()];
        CourseView view = library.course(choice.courseId());
        for (int i = 0; i < labels.length; i++) {
            ResumeOptionView option = choice.options().get(i);
            int index = view == null ? -1 : view.indexOf(option.lessonId());
            labels[i] = (index >= 0 ? "第 " + (index + 1) + " 集 " : "") + option.lessonTitle() + " · "
                    + formatPosition(option.seconds()) + (option.origin().isBlank() ? "" : "（" + option.origin() + "）");
        }
        JPanel body = new JPanel(new GridLayout(0, 1, 4, 4));
        body.add(new JBLabel("旧版本按项目分别保存了进度，请选一个作为当前进度，之后所有项目都会从这里继续。"));
        javax.swing.ButtonGroup group = new javax.swing.ButtonGroup();
        javax.swing.JRadioButton[] buttons = new javax.swing.JRadioButton[labels.length];
        for (int i = 0; i < labels.length; i++) {
            buttons[i] = new javax.swing.JRadioButton(labels[i], i == 0);
            buttons[i].putClientProperty("html.disable", true);
            group.add(buttons[i]);
            body.add(buttons[i]);
        }
        if (!showDialog("选择续学位置：" + choice.courseTitle(), "保存", body)) return;
        int selected = 0;
        for (int i = 0; i < buttons.length; i++) if (buttons[i].isSelected()) selected = i;
        ResumeOptionView option = choice.options().get(selected);
        library.resolveResumeChoice(choice.courseId(), option.lessonId(), option.seconds());
        setStatus("已保存续学位置。");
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
        // Validated inside the dialog: a mistake keeps it open with everything the learner pasted.
        if (!showDialog("手动导入目录", "保存课程", body, () -> {
            ManualCourseProblem problem = manualCourseProblem(title.getText(), partCount.getText(), links.getText());
            if (problem == null) return null;
            JComponent field = switch (problem.field()) {
                case TITLE -> title;
                case PART_COUNT -> partCount;
                case LINKS -> links;
            };
            return new com.intellij.openapi.ui.ValidationInfo(problem.message(), field);
        })) return;
        try {
            int count = partCount.getText().isBlank() ? 0 : Integer.parseInt(partCount.getText().strip());
            CourseView saved = library.importCourse(BilibiliCourseSource.manualCourse(title.getText(), links.getText(), count));
            courseId = "";
            rebuildCourses(saved.id());
            setStatus("已保存 " + saved.lessons().size() + " 集课程目录。");
        } catch (NumberFormatException error) {
            setStatus("请填写有效的分 P 总数。");
        } catch (IllegalArgumentException | IllegalStateException error) {
            setStatus(error.getMessage());
        }
    }

    enum ManualField { TITLE, PART_COUNT, LINKS }

    record ManualCourseProblem(ManualField field, String message) {}

    /** What is wrong with the manual catalogue form, or null; parses exactly like saving does (no network). */
    static @Nullable ManualCourseProblem manualCourseProblem(String title, String partCount, String links) {
        String cleanTitle = title == null ? "" : title.strip();
        if (cleanTitle.isEmpty() || cleanTitle.length() > 150) {
            return new ManualCourseProblem(ManualField.TITLE, "请输入 1 至 150 字的课程名称。");
        }
        int count;
        try {
            count = partCount == null || partCount.isBlank() ? 0 : Integer.parseInt(partCount.strip());
        } catch (NumberFormatException invalid) {
            return new ManualCourseProblem(ManualField.PART_COUNT, "分 P 总数请填写整数，或留空。");
        }
        if (count < 0) return new ManualCourseProblem(ManualField.PART_COUNT, "分 P 总数不能是负数。");
        String text = links == null ? "" : links;
        // Point at the first bad line instead of a generic (or English URI parser) message.
        List<String> lines = text.lines().toList();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).strip();
            if (line.isEmpty()) continue;
            try {
                BilibiliCourseSource.manualCourse(cleanTitle, line, 0);
            } catch (IllegalArgumentException invalid) {
                String reason = invalid.getMessage() == null || invalid.getMessage().isBlank()
                        || invalid.getCause() instanceof java.net.URISyntaxException
                        ? "不是有效的网址" : invalid.getMessage();
                return new ManualCourseProblem(ManualField.LINKS, "第 " + (i + 1) + " 行：" + reason);
            }
        }
        try {
            BilibiliCourseSource.manualCourse(cleanTitle, text, count);
            return null;
        } catch (IllegalArgumentException invalid) {
            String message = invalid.getMessage() == null ? "课节链接无法识别。" : invalid.getMessage();
            return new ManualCourseProblem(message.contains("分 P 总数") ? ManualField.PART_COUNT : ManualField.LINKS, message);
        }
    }

    /** What is wrong with a self-test answer, or null. */
    static @Nullable String selfTestAnswerProblem(String answer) {
        String text = answer == null ? "" : answer.strip();
        if (text.isEmpty()) return "请先写下你的回答。";
        if (text.length() > 2_000) return "回答最多 2000 字，当前 " + text.length() + " 字，请精简后再提交。";
        return null;
    }

    // ------------------------------------------------------------------ playback

    private void continueLearning() {
        if (course == null) return;
        LessonView target = course.resumeLesson();
        if (target == null) return;
        if (!target.id().equals(lessonId)) selectLesson(target.id());
        startPlayback(target, () -> player.continueLearning(project, courseId, target.id()));
    }

    private void playSelected() {
        if (lesson == null) return;
        LessonView target = lesson;
        startPlayback(target, () -> player.continueLearning(project, courseId, target.id()));
    }

    /** Manual catalogues can lack a part ID that the embeddable fallback player needs; resolve it first. */
    private void startPlayback(LessonView target, Runnable start) {
        if (target.isLocal() || target.cid() > 0) {
            start.run();
            return;
        }
        String id = courseId;
        runIo("正在定位本集视频…", () -> {
            try {
                return source.resolveCid(target.video(), target.part(), 0);
            } catch (IOException unavailable) {
                return 0L;
            }
        }, cid -> {
            if (cid > 0) {
                try {
                    library.setCid(id, target.id(), cid);
                } catch (IllegalStateException removed) {
                    return;
                }
            }
            start.run();
        });
    }

    private void rememberPosition() {
        if (lesson == null) return;
        String id = courseId;
        String lessonKey = lessonId;
        String value = Messages.showInputDialog(project, "输入时:分:秒、分:秒或总秒数，例如 1:05:30。",
                "保存播放位置", null, formatPosition(lesson.seconds()), new InputValidator() {
                    @Override public boolean checkInput(String input) { return positionSeconds(input) >= 0; }

                    @Override public boolean canClose(String input) { return checkInput(input); }
                });
        if (value == null) return;
        try {
            int seconds = positionSeconds(value);
            library.recordResume(id, lessonKey, seconds);
            // If this lesson is playing, move the player too; its own saves would overwrite the position.
            setStatus(player.seekPlayingLesson(id, lessonKey, seconds)
                    ? "已保存播放位置，播放器已跳到 " + formatPosition(seconds) + "。" : "已保存播放位置。");
        } catch (IllegalStateException removed) {
            setStatus(removed.getMessage());
        }
    }

    private void toggleWatched() {
        if (lesson != null) library.setWatched(courseId, lessonId, !lesson.watched());
    }

    private void markEarlier() {
        if (lesson == null) return;
        int count = library.markEarlierWatched(courseId, lessonId);
        setStatus("已标记前 " + count + " 集为已看。");
    }

    private void nextLesson() {
        int index = lessons.getSelectedIndex() + 1;
        if (course != null && index < course.lessons().size()) selectLesson(course.lessons().get(index).id());
    }

    private void seekEvidence() {
        if (lesson == null) return;
        String id = courseId;
        String lessonKey = lessonId;
        List<EvidenceClip> clips = evidenceClips(exercises.exercise(id, lessonKey).assessment());
        if (clips.size() == 1) {
            player.reviewEvidence(project, id, lessonKey, clips.get(0).seconds());
        } else if (!clips.isEmpty()) {
            JPopupMenu menu = new JPopupMenu();
            for (EvidenceClip clip : clips) {
                String text = clip.excerpt();
                String preview = text.length() <= 32 ? text : text.substring(0, 32) + "…";
                menu.add(formatPosition(clip.seconds()) + "  " + preview)
                        .addActionListener(event -> player.reviewEvidence(project, id, lessonKey, clip.seconds()));
            }
            menu.show(seek, 0, seek.getHeight());
        }
    }

    // ------------------------------------------------------------------ notes and subtitles

    private void showNotes(String text, boolean editable) {
        applyingNotes = true;
        try {
            notesAutosave.stop();
            notesEditor.setText(text);
            notesEditor.setCaretPosition(0);
            notesUndo.discardAllEdits();
            notesDirty = false;
            notesStatus.setText(editable ? " " : "选择课节后可记笔记。");
        } finally {
            applyingNotes = false;
        }
        notesEditor.setEditable(editable);
    }

    private void notesEdited() {
        if (applyingNotes) return;
        notesDirty = true;
        notesRevision++;
        notesStatus.setText("未保存");
        notesAutosave.restart();
    }

    private void flushNotes() {
        if (notesDirty) saveNotes();
    }

    private void saveNotes() {
        notesAutosave.stop();
        if (!notesDirty || lessonId.isEmpty()) return;
        String id = courseId;
        String lessonKey = lessonId;
        String text = notesEditor.getText();
        long revision = notesRevision;
        notesDirty = false;
        notesStatus.setText("保存中…");
        library.updateNotes(id, lessonKey, text).whenComplete((accepted, error) -> {
            if (error != null) {
                later(() -> notesSaved(id, lessonKey, revision, error));
                return;
            }
            accepted.durable().whenComplete((saved, writeError) -> later(() -> notesSaved(id, lessonKey, revision, writeError)));
        });
    }

    private void notesSaved(String id, String lessonKey, long revision, @Nullable Throwable error) {
        if (!id.equals(courseId) || !lessonKey.equals(lessonId)) return;
        if (error != null) {
            Throwable cause = error.getCause() != null ? error.getCause() : error;
            notesDirty = true;
            notesStatus.setText(cause instanceof IllegalArgumentException ? cause.getMessage() : "保存失败，请稍后重试。");
        } else if (revision == notesRevision && !notesDirty) {
            notesStatus.setText("已保存");
        }
    }

    /** Conflicting notes or subtitles kept by migration: view, make current, or dismiss. */
    private void showVersions() {
        if (content == null || content.alternates().isEmpty()) return;
        String id = courseId;
        String lessonKey = lessonId;
        JPopupMenu menu = new JPopupMenu();
        for (LessonContent.AlternateView version : content.alternates()) {
            String kind = version.kind() == LessonContent.Kind.NOTES ? "笔记" : "字幕";
            var item = new javax.swing.JMenu(kind + " · " + (version.origin().isBlank() ? "未知来源" : version.origin()));
            item.add("查看").addActionListener(event -> {
                JBTextArea text = readOnlyText();
                text.setText(version.text());
                JBScrollPane scroll = new JBScrollPane(text);
                scroll.setPreferredSize(JBUI.size(560, 360));
                showDialog(kind + "版本：" + version.origin(), "关闭", scroll);
            });
            item.add("设为当前（当前内容保留为其他版本）").addActionListener(event -> {
                flushNotes();
                library.adoptAlternate(id, lessonKey, version.kind(), version.origin(), version.text())
                        .whenComplete((accepted, error) -> later(() -> {
                            if (error != null) setStatus("未能切换版本，请重试。");
                            else if (id.equals(courseId) && lessonKey.equals(lessonId)) showNotes(accepted.snapshot().notes(), true);
                        }));
            });
            item.add("忽略这个版本").addActionListener(event ->
                    library.dismissAlternate(id, lessonKey, version.kind(), version.origin(), version.text()));
            menu.add(item);
        }
        menu.show(versionsButton, 0, versionsButton.getHeight());
    }

    private void loadSubtitles() {
        if (lesson == null) return;
        String id = courseId;
        LessonView target = lesson;
        if (target.isLocal()) {
            importLocalSubtitleFile(id, target);
            return;
        }
        runIo("正在尝试读取本集字幕…", () -> source.subtitles(target.video(), target.part(), target.cid()), imported ->
                library.updateSubtitles(id, target.id(), imported).whenComplete((accepted, error) -> later(() ->
                        setStatus(error == null ? "已保存本集字幕，所有项目共享。" : "字幕未能保存，请重试。"))));
    }

    private void importLocalSubtitleFile(String id, LessonView target) {
        FileChooserDescriptor descriptor = new FileChooserDescriptor(true, false, false, false, false, false)
                .withTitle("选择本集字幕文件")
                .withDescription("支持 .srt 和 .vtt 字幕文件（自动兼容 UTF-8 与 GBK/GB18030 中文编码）。")
                .withFileFilter(file -> {
                    try {
                        return LocalSubtitleParser.isSubtitleFile(file.toNioPath());
                    } catch (UnsupportedOperationException ignored) {
                        return false;
                    }
                });
        VirtualFile startDir = null;
        if (!target.localPath().isBlank()) {
            Path parent = Path.of(target.localPath()).getParent();
            if (parent != null) startDir = LocalFileSystem.getInstance().findFileByNioFile(parent);
        }
        VirtualFile chosen = FileChooser.chooseFile(descriptor, project, startDir);
        if (chosen == null) return;
        Path subtitlePath;
        try {
            subtitlePath = chosen.toNioPath().toAbsolutePath().normalize();
        } catch (UnsupportedOperationException invalid) {
            setStatus("所选字幕不是本地文件。");
            return;
        }
        // Native choosers (Windows/macOS, IDEA 2024.3+) ignore withFileFilter, so check the choice itself.
        if (!LocalSubtitleParser.isSubtitleFile(subtitlePath)) {
            setStatus("请选择 .srt 或 .vtt 字幕文件。");
            return;
        }
        runIo("正在解析本地字幕…", () -> LocalSubtitleParser.toTranscript(subtitlePath), imported ->
                library.updateSubtitles(id, target.id(), imported).whenComplete((accepted, error) -> later(() -> {
                    if (error != null) {
                        setStatus("字幕未能保存，请重试。");
                        return;
                    }
                    try {
                        library.setSubtitlePath(id, target.id(), subtitlePath.toString());
                    } catch (IllegalStateException ignored) {
                        // Course was removed concurrently.
                    }
                    player.reloadLocalIfPlaying(id, target.id());
                    setStatus("已导入本集本地字幕，所有项目共享。");
                })));
    }

    // ------------------------------------------------------------------ practice (project-local)

    private void bindMethod() {
        String id = courseId;
        String lessonKey = lessonId;
        withEditorCapture(true, captured -> {
            var context = captured.context();
            exercises.bind(id, lessonKey, context.getFilePath(), context.getTargetIdentity(), context.getTargetName(),
                    System.currentTimeMillis());
            if (id.equals(courseId) && lessonKey.equals(lessonId)) {
                details.setSelectedIndex(3);
                refresh();
            }
            setStatus("已在本项目绑定练习方法。");
        });
    }

    private void openPractice() {
        String id = courseId;
        String lessonKey = lessonId;
        withBoundMethod(id, lessonKey, captured -> {
            new OpenFileDescriptor(project, captured.file(), captured.context().getMethodStart()).navigate(true);
            ExerciseView exercise = exercises.exercise(id, lessonKey);
            boolean olderReport = !exercise.assessmentFingerprint().isBlank()
                    && !exercise.assessmentFingerprint().equals(captured.context().getFingerprint());
            setStatus(olderReport ? "代码已有改动，练习报告来自上次提交。" : "");
        });
    }

    private void assess() {
        // Handouts linked to this lesson count as material too (when they are sent).
        boolean handouts = lesson != null && lesson.hasHandouts() && attachHandouts.isSelected();
        if (content == null || (!content.hasMaterial() && !handouts)) {
            setStatus("请先读取字幕，或在「笔记」页添加本集讲义、笔记或课程示例。");
            return;
        }
        String id = courseId;
        String lessonKey = lessonId;
        withLatestNotes(learnerMemoryReady(),
                () -> withBoundMethod(id, lessonKey, captured -> requestTutor(Task.ASSESSMENT, captured, "", id, lessonKey)));
    }

    private void answerSelfTest() {
        String id = courseId;
        String lessonKey = lessonId;
        ExerciseView exercise = exercises.exercise(id, lessonKey);
        JBTextArea answer = new JBTextArea(6, 36);
        answer.setLineWrap(true);
        answer.setWrapStyleWord(true);
        JPanel body = new JPanel(new BorderLayout(0, 6));
        JBTextArea prompt = readOnlyText();
        prompt.setText(exercise.selfTest());
        body.add(new JBScrollPane(prompt), BorderLayout.NORTH);
        body.add(new JBScrollPane(answer), BorderLayout.CENTER);
        if (!showDialog("本集自测", "提交回答", body, () -> {
            String problem = selfTestAnswerProblem(answer.getText());
            return problem == null ? null : new com.intellij.openapi.ui.ValidationInfo(problem, answer);
        })) return;
        String text = answer.getText().strip();
        withLatestNotes(() -> requestTutor(Task.SELF_TEST, null, text, id, lessonKey));
    }

    private void ask() {
        if (operation != null || lesson == null) return;
        String input = question.getText().strip();
        if (input.isBlank() || input.length() > 1_000) {
            setStatus("请输入 1 至 1000 字的问题。");
            return;
        }
        String id = courseId;
        String lessonKey = lessonId;
        boolean attach = attachCode.isSelected();
        // The course's question memory must be read before the request (and its preview) is built.
        withLatestNotes(CompletableFuture.allOf(library.questionMemory(id), learnerMemoryReady()), () -> {
            if (attach) withEditorCapture(false, captured -> requestTutor(Task.QUESTION, captured, input, id, lessonKey));
            else requestTutor(Task.QUESTION, null, input, id, lessonKey);
        });
    }

    /** Hands over notes typed here or in the floating player before a request reads them. */
    private void withLatestNotes(Runnable action) {
        withLatestNotes(CompletableFuture.completedFuture(null), action);
    }

    /** Also waits for {@code alsoReady}; its failure only means the request goes without what it provides. */
    private void withLatestNotes(CompletableFuture<?> alsoReady, Runnable action) {
        flushNotes();
        String id = begin("正在保存笔记…");
        CompletableFuture.allOf(player.flushNotes(), alsoReady.handle((value, error) -> null))
                .whenComplete((ignored, error) -> later(() -> complete(id, action)));
    }

    /**
     * Looks up the related handout sections first when 「附带相关讲义」 is on and handouts cover the lesson; a
     * lesson without handouts goes straight on, so its request is exactly as before.
     */
    private void requestTutor(Task task, @Nullable Capture capture, String input, String id, String lessonKey) {
        CourseView view = library.course(id);
        LessonView target = view == null ? null : view.lesson(lessonKey);
        var courseMemory = task == Task.QUESTION ? library.cachedQuestionMemory(id) : null;
        boolean includeLearner = task != Task.SELF_TEST && target != null && attachLearnerMemory.isSelected();
        boolean includeHandouts = target != null && target.hasHandouts() && attachHandouts.isSelected();
        if (!includeHandouts && courseMemory == null && !includeLearner) {
            sendTutor(task, capture, input, id, lessonKey, null, null, LearnerMemorySelector.Injection.EMPTY);
            return;
        }
        // Handout recall is steered by source code (Java, Python, Go, C, C++), learner memory by Java only (its entries point at
        // Java code); a configuration file piece steers neither.
        String code = capture == null || !capture.isCode() ? "" : capture.context().getCode();
        String learnerCode = capture == null || !capture.isJava() ? "" : code;
        String query = switch (task) {
            case QUESTION -> input;
            case ASSESSMENT -> target == null ? "" : target.title();
            case SELF_TEST -> exercises.exercise(id, lessonKey).selfTest() + "\n" + input;
        };
        var learner = LearnerMemoryService.getInstance().core();
        runIo("正在整理学习记忆…", () -> {
            var hints = courseMemory == null ? null : CourseQuestionMemory.hints(courseMemory, view, PrivacyFilter.mask(input));
            var injection = includeLearner
                    ? LearnerMemoryBridge.selectForCourse(learner.snapshot(), query + "\n" + learnerCode, id, hints)
                    : LearnerMemorySelector.Injection.EMPTY;
            return new TutorMemory(hints, injection);
        }, memory -> {
            if (!includeHandouts) {
                sendTutor(task, capture, input, id, lessonKey, null, memory.hints(), memory.injection());
                return;
            }
            String operationId = begin("正在查找相关讲义…");
            var recall = library.handouts().recall(id, lessonKey, query, code);
            pending = CancellableRequest.forFuture(recall);
            recall.whenComplete((excerpts, error) -> later(() -> complete(operationId, () ->
                    sendTutor(task, capture, input, id, lessonKey,
                            error == null && attachHandouts.isSelected() ? excerpts : List.of(),
                            memory.hints(), memory.injection()))));
        });
    }

    private record TutorMemory(@Nullable List<CourseTutor.MemoryHint> hints, LearnerMemorySelector.Injection injection) {}

    /** The shared learner memory is read before a question or assessment request (and its preview) is built. */
    private CompletableFuture<?> learnerMemoryReady() {
        return attachLearnerMemory.isSelected()
                ? LearnerMemoryService.getInstance().core().ready()
                : CompletableFuture.completedFuture(null);
    }

    private void sendTutor(Task task, @Nullable Capture capture, String input, String id, String lessonKey,
                           @Nullable List<HandoutExcerpt> handouts, @Nullable List<CourseTutor.MemoryHint> memory,
                           LearnerMemorySelector.Injection learnerMemory) {
        CourseView view = library.course(id);
        LessonView target = view == null ? null : view.lesson(lessonKey);
        LessonContent.Snapshot material = library.cachedContent(id, lessonKey);
        if (material == null && content != null && content.courseId().equals(id) && content.lessonId().equals(lessonKey)) {
            material = content;
        }
        if (target == null || material == null) {
            setStatus("本集材料尚未读取完成，请稍后重试。");
            return;
        }
        ModelRequestConfig config = ModelTaskGuards.captureConfig(this::setStatus);
        if (config == null) return;
        ReviewContext context = capture == null ? null : capture.context();
        String fileKind = capture == null ? "" : capture.fileKind();
        ExerciseView exercise = exercises.exercise(id, lessonKey);
        CourseTutor.Request request = CourseTutor.request(task, new CourseTutor.Material(target.title(), material.notes(),
                material.subtitles(), material.conversation(), exercise.selfTest(), memory, handouts,
                attachLearnerMemory.isSelected() ? learnerMemory : null), context, fileKind, input);
        String materialHash = target.materialHash();
        // Consent is per project: authorisation granted in another project does not cover this one.
        CodeMentorProjectConsent consent = CodeMentorProjectConsent.getInstance(project);
        CodeMentorSettings settings = CodeMentorSettings.getInstance();
        if (!settings.isReviewEnabled()) {
            setStatus("请先在 CodeMentor 设置中启用代码导师功能。");
            return;
        }
        boolean first = !consent.hasConsentFor(config);
        if (first || settings.isPreviewEveryManualRequest()) {
            if (!previewConfirmer.confirm(config, request.data(), first)) {
                // The previous step left a "正在…" status; say plainly that nothing was sent.
                setStatus("已取消发送，本次内容没有离开本机。");
                return;
            }
            if (first) consent.grant(config);
        }
        OutboundRequestGuard guard = OutboundRequestGuard.getInstance(project);
        var decision = guard.evaluate(config, context);
        if (!decision.allowed()) {
            setStatus(decision.reason());
            return;
        }
        if (capture != null && capture.changed()) {
            setStatus("代码已修改，请用当前版本重试。");
            return;
        }
        String operationId = begin("思考中…");
        if (task == Task.QUESTION) {
            // 「导师划线」 at the end of the Q&A, where the tutor's reply will appear.
            details.setSelectedIndex(0);
            conversation.showWaiting("思考中…");
        }
        pending = CodeMentorService.getInstance().getCourseModelClient().tutorCourse(
                config, request, operationId,
                () -> !disposed && (capture == null || !capture.changed()) && guard.evaluate(config, context).allowed(),
                reply -> later(() -> complete(operationId, () -> {
                    if (!guard.evaluate(config, context).allowed() || (capture != null && capture.changed())) {
                        setStatus("代码、模型设置或授权已变化，请重试。");
                        return;
                    }
                    int timesAsked = memory == null || memory.isEmpty() || !memory.get(0).sameAsCurrent()
                            ? 1 : memory.get(0).timesAsked() + 1;
                    storeReply(task, capture, input, reply, id, lessonKey, materialHash, timesAsked);
                })),
                error -> later(() -> complete(operationId, () -> setStatus(error))));
    }

    /** Stores the reply under the lesson it was asked about, even if the learner has moved on. */
    private void storeReply(Task task, @Nullable Capture capture, String input, CourseTutor.Reply reply,
                            String id, String lessonKey, String materialHash, int timesAsked) {
        long now = System.currentTimeMillis();
        boolean current = id.equals(courseId) && lessonKey.equals(lessonId);
        switch (task) {
            case QUESTION -> {
                library.appendExchange(id, lessonKey, PrivacyFilter.mask(input), reply.text(), "项目 " + project.getName());
                recordLearner(LearnerMemoryBridge.questionSignal("question:" + UUID.randomUUID(),
                        courseSession(id, lessonKey), id, lessonKey, input, reply, timesAsked,
                        // Learner-memory anchors point at Java code; a configuration file piece records none.
                        capture == null || !capture.isJava() ? null : capture.context()));
                if (current) {
                    question.setText("");
                    details.setSelectedIndex(0);
                } else {
                    questionDrafts.remove(id + "\u0000" + lessonKey);
                }
            }
            case ASSESSMENT -> {
                exercises.storeAssessment(id, lessonKey, reply.text(), capture.context().getFingerprint(), materialHash,
                        reply.selfTest(), now);
                for (LearnerSignal signal : LearnerMemoryBridge.assessmentSignals("assessment:" + UUID.randomUUID(),
                        courseSession(id, lessonKey), id, lessonKey, reply, capture.context())) {
                    recordLearner(signal);
                }
                if (current) details.setSelectedIndex(3);
            }
            case SELF_TEST -> {
                exercises.storeSelfTestResult(id, lessonKey, reply.text(), now);
                if (Boolean.TRUE.equals(reply.passed())) {
                    LearnerMemoryService.getInstance().core().recordLessonPositive(
                            LearnerMemoryService.projectKey(project), id, lessonKey,
                            "selftest:" + UUID.randomUUID(), courseSession(id, lessonKey));
                }
                if (current) details.setSelectedIndex(3);
            }
        }
        if (current) refresh();
        setStatus(current ? "回答已保存。" : "回答已保存到对应课节。");
    }

    /** 「我的卡点」 jumps to the lesson a sticking point came from. */
    private void openLearnerLesson(String targetCourse, String targetLesson) {
        if (disposed || targetCourse == null || targetCourse.isBlank()) return;
        CourseView view = library.course(targetCourse);
        if (view == null || view.lesson(targetLesson) == null) {
            setStatus("这条卡点对应的课节已不在课程库中。");
            return;
        }
        if (!targetCourse.equals(courseId)) selectCourse(targetCourse);
        selectLesson(targetLesson);
    }

    private static String courseSession(String id, String lessonKey) {
        return LearnerMemoryBridge.courseSession(id, lessonKey, java.time.LocalDate.now());
    }

    /** Signals are written by the learner-memory store on its own thread; only this project's file gets the anchor. */
    private void recordLearner(@Nullable LearnerSignal signal) {
        if (signal != null) {
            LearnerMemoryService.getInstance().core().record(signal, LearnerMemoryService.projectKey(project));
        }
    }

    private void withEditorCapture(boolean methodOnly, Consumer<Capture> success) {
        var editor = FileEditorManager.getInstance(project).getSelectedTextEditor();
        if (editor == null) {
            if (methodOnly) setStatus("请先在编辑器中打开 Java 方法。");
            else success.accept(null);
            return;
        }
        player.rememberEditor(project, editor);
        ContextTarget target = ContextTarget.capture(editor, null);
        long stamp = target.document().getModificationStamp();
        readCode(methodOnly ? "正在定位 Java 代码…" : "正在读取编辑器内容…", () -> {
            if (target.document().getModificationStamp() != stamp) throw new IllegalArgumentException("代码已修改，请重试。");
            return CoursePracticeTarget.fromEditor(project, target, methodOnly);
        }, success);
    }

    private void withBoundMethod(String id, String lessonKey, Consumer<Capture> success) {
        ExerciseView exercise = exercises.exercise(id, lessonKey);
        String path = exercise.practicePath();
        String target = exercise.practiceTarget();
        readCode("正在定位 Java 代码…", () -> CoursePracticeTarget.resolve(project, path, target), success);
    }

    private void readCode(String message, Callable<Capture> action, Consumer<Capture> success) {
        String id = begin(message);
        var promise = ReadAction.nonBlocking(action).withDocumentsCommitted(project).inSmartMode(project)
                .expireWith(this)
                .finishOnUiThread(ModalityState.NON_MODAL, captured -> complete(id, () -> {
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
        operationMessage = message;
        setStatus(message);
        updateActions();
        return operation;
    }

    private void complete(String id, Runnable action) {
        if (disposed || !id.equals(operation)) return;
        conversation.hideWaiting();
        operation = null;
        pending = null;
        // A finished step must not keep saying "正在…": clear its own message unless something replaced it.
        // The action may set a new status or begin the next step.
        if (operationMessage != null && operationMessage.equals(status.getText())) setStatus("");
        operationMessage = null;
        updateActions();
        action.run();
    }

    private void cancelCurrent() {
        operation = null;
        conversation.hideWaiting();
        if (pending != null) pending.cancel();
        pending = null;
        if (!disposed) {
            setStatus("已取消本次操作。");
            updateActions();
        }
    }

    void showLearnerMemory() {
        if (disposed) return;
        memoryTab.showLearner();
        details.setSelectedComponent(memoryTab);
    }

    @Override
    public void dispose() {
        // Playback belongs to the IDE-wide player and continues; only this tab's work stops.
        flushNotes();
        notesAutosave.stop();
        disposed = true;
        library.removeListener(libraryListener);
        LearnerMemoryService.getInstance().removeAttachListener(attachListener);
        handoutFlow.dispose();
        memoryTab.dispose();
        cancelCurrent();
        questionDrafts.clear();
        notesUndo.discardAllEdits();
        content = null;
        renderedCourses = List.of();
        renderedSubtitles = null;
        renderedAssessment = null;
        applyingNotes = true;
        try {
            notesEditor.setText("");
            conversation.dispose();
            subtitlesView.setText("");
            assessment.setText("");
        } finally {
            applyingNotes = false;
        }
    }

    /**
     * Completion callbacks of background work. Same non-modal semantics as the tool window queue, but through
     * the application queue with an expiry condition, so results never touch a disposed panel or project
     * (the headless tool window manager used in tests silently dropped them).
     */
    private void later(Runnable action) {
        if (disposed || project.isDisposed()) return;
        com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater(action, ModalityState.NON_MODAL,
                ignored -> disposed || project.isDisposed());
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

    interface PreviewConfirmer {
        boolean confirm(ModelRequestConfig config, String data, boolean first);
    }

    private PreviewConfirmer previewConfirmer = this::preview;

    void setPreviewConfirmerForTests(PreviewConfirmer confirmer) {
        previewConfirmer = confirmer;
    }

    // ------------------------------------------------------------------ 本集学习重点

    static final String POINTS_CANCELLED = "已取消，没有调用模型，也没有保存学习重点。";

    /** Always shown before learning points are generated, whatever the 「每次手动请求都预览」 setting says. */
    interface PointsPreviewConfirmer {
        boolean confirm(ModelRequestConfig config, HandoutPoints.Input input, boolean first);
    }

    private PointsPreviewConfirmer pointsPreviewConfirmer = this::previewPoints;

    void setPointsPreviewConfirmerForTests(PointsPreviewConfirmer confirmer) {
        pointsPreviewConfirmer = confirmer;
    }

    /**
     * 「生成本集学习重点」: picks the lesson's handout sections off the UI thread (the notes only help pick, and
     * are not sent), then previews, then makes one model call and stores the checked points. Cancelling at any
     * step leaves the cache untouched.
     */
    void generateHandoutPoints() {
        if (disposed || operation != null || course == null || lesson == null || handoutFlow.isBusy()) return;
        if (!lesson.hasHandouts()) {
            setStatus(HandoutPoints.NO_HANDOUTS);
            return;
        }
        String id = courseId;
        String lessonKey = lessonId;
        String operationId = begin("正在挑选本集讲义…");
        java.util.concurrent.atomic.AtomicBoolean stopped = new java.util.concurrent.atomic.AtomicBoolean();
        pending = new com.codementor.review.CancellableRequest() {
            @Override
            public void cancel() {
                stopped.set(true);
            }

            @Override
            public boolean isCancelled() {
                return stopped.get();
            }
        };
        library.content(id, lessonKey)
                .thenCompose(snapshot -> library.handoutPoints().prepare(id, lessonKey,
                        snapshot == null ? "" : snapshot.notes(), AppExecutorUtil.getAppExecutorService(), stopped::get))
                .whenComplete((input, error) -> later(() -> complete(operationId, () -> {
                    if (error != null) {
                        Throwable cause = error instanceof java.util.concurrent.CompletionException && error.getCause() != null
                                ? error.getCause() : error;
                        setStatus(cause instanceof com.codementor.course.handout.HandoutException
                                || cause instanceof IllegalStateException || cause instanceof IllegalArgumentException
                                ? cause.getMessage() : "本集讲义读取失败，请查看 IDE 日志。");
                        return;
                    }
                    if (!input.sendable()) {
                        setStatus(input.problem());
                        return;
                    }
                    sendHandoutPoints(id, input);
                })));
    }

    private void sendHandoutPoints(String id, HandoutPoints.Input input) {
        ModelRequestConfig config = ModelTaskGuards.captureConfig(this::setStatus);
        if (config == null) return;
        CodeMentorSettings settings = CodeMentorSettings.getInstance();
        if (!settings.isReviewEnabled()) {
            setStatus("请先在 CodeMentor 设置中启用代码导师功能。");
            return;
        }
        CodeMentorProjectConsent consent = CodeMentorProjectConsent.getInstance(project);
        boolean first = !consent.hasConsentFor(config);
        if (!pointsPreviewConfirmer.confirm(config, input, first)) {
            setStatus(POINTS_CANCELLED);
            return;
        }
        if (first) consent.grant(config);
        OutboundRequestGuard guard = OutboundRequestGuard.getInstance(project);
        var decision = guard.evaluate(config, null);
        if (!decision.allowed()) {
            setStatus(decision.reason());
            return;
        }
        String operationId = begin("正在生成本集学习重点…");
        pending = CodeMentorService.getInstance().getCourseModelClient().summarizeHandoutPoints(
                config, input, operationId,
                () -> !disposed && guard.evaluate(config, null).allowed(),
                points -> later(() -> complete(operationId, () -> library.handoutPoints().save(id, input, points)
                        .whenComplete((view, error) -> later(() -> setStatus(error == null
                                ? "已生成本集学习重点（" + points.size() + " 条）。"
                                : error instanceof IllegalStateException || error instanceof IllegalArgumentException
                                ? error.getMessage() : "学习重点保存失败，请查看 IDE 日志。"))))),
                error -> later(() -> complete(operationId, () -> setStatus(error))));
    }

    static String pointsPreviewNotice(ModelRequestConfig config, HandoutPoints.Input input) {
        return "这会调用一次模型，由你的模型服务计费。将把本集讲义共 " + input.totalSections() + " 节中的 "
                + input.sections().size() + " 节（约 " + input.chars() + " 字，上限 " + HandoutPoints.MAX_SEND_CHARS
                + " 字）发送到 " + config.endpoint() + "，用于生成本集 3~5 条学习重点。"
                + (input.sections().size() < input.totalSections()
                ? "只发送了其中 " + input.sections().size() + " 节。" : "");
    }

    static String pointsPreviewText(HandoutPoints.Input input) {
        return "【发送的讲义内容】\n" + PRETTY_GSON.toJson(com.google.gson.JsonParser.parseString(input.data()))
                + "\n\n【固定指令】\n" + HandoutPoints.instructions();
    }

    private boolean previewPoints(ModelRequestConfig config, HandoutPoints.Input input, boolean first) {
        JBTextArea text = readOnlyText();
        text.setText(pointsPreviewText(input));
        JPanel body = new JPanel(new BorderLayout(0, 6));
        JBLabel notice = new JBLabel("<html>" + com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(
                pointsPreviewNotice(config, input)) + "</html>");
        body.add(notice, BorderLayout.NORTH);
        body.add(new JBScrollPane(text), BorderLayout.CENTER);
        body.setPreferredSize(JBUI.size(680, 460));
        return showDialog("学习重点发送预览", first ? "发送并记住此地址" : "发送并生成", body);
    }

    private boolean preview(ModelRequestConfig config, String data, boolean first) {
        JBTextArea text = readOnlyText();
        // Display the same masked data passed to the model.
        text.setText(PRETTY_GSON.toJson(com.google.gson.JsonParser.parseString(data)));
        JPanel body = new JPanel(new BorderLayout(0, 6));
        body.add(new JBLabel("模型地址  " + config.endpoint()), BorderLayout.NORTH);
        body.add(new JBScrollPane(text), BorderLayout.CENTER);
        body.setPreferredSize(JBUI.size(680, 420));
        return showDialog("跟课内容发送预览", first ? "发送并记住此地址" : "本次发送", body);
    }

    private boolean showDialog(String title, String action, JComponent component) {
        return showDialog(title, action, component, () -> null);
    }

    /** OK runs {@code validator} first; a problem keeps the dialog open and marks the field. */
    private boolean showDialog(String title, String action, JComponent component,
                               java.util.function.Supplier<com.intellij.openapi.ui.ValidationInfo> validator) {
        return new FormDialog(project, title, action, component, validator).showAndGet();
    }

    static final class FormDialog extends DialogWrapper {
        private final JComponent component;
        private final java.util.function.Supplier<com.intellij.openapi.ui.ValidationInfo> validator;

        FormDialog(Project project, String title, String action, JComponent component,
                   java.util.function.Supplier<com.intellij.openapi.ui.ValidationInfo> validator) {
            super(project, true);
            this.component = component;
            this.validator = validator;
            setTitle(title);
            setOKButtonText(action);
            setCancelButtonText("取消");
            init();
        }

        @Override protected JComponent createCenterPanel() { return component; }

        @Override protected @Nullable com.intellij.openapi.ui.ValidationInfo doValidate() { return validator.get(); }

        @Nullable com.intellij.openapi.ui.ValidationInfo validateForTests() { return doValidate(); }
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
            // Same rules as notes: [mm:ss] for subtitles, [h:mm:ss] past an hour, [5:30] typed by hand.
            var parsed = com.codementor.player.Timestamps.find(matcher.group(1));
            if (parsed.size() != 1 || parsed.get(0).end() != matcher.group(1).length()) continue;
            int seconds = parsed.get(0).seconds();
            clips.putIfAbsent(seconds, new EvidenceClip(seconds, matcher.group(2).strip()));
        }
        return List.copyOf(clips.values());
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
        button.getAccessibleContext().setAccessibleName(text);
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

    private record LessonChoice(String id, String title, boolean watched, String label) {
        static LessonChoice of(LessonView item, int index) {
            String label = "第 " + (index + 1) + " 集  " + item.title() + (item.watched() ? "（已看）" : "");
            return new LessonChoice(item.id(), item.title(), item.watched(), label);
        }

        boolean matches(LessonView item) {
            return id.equals(item.id()) && Objects.equals(title, item.title()) && watched == item.watched();
        }


        @Override public String toString() { return label; }
    }
}
