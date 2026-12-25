package com.codementor.ui;

import com.codementor.context.EvidenceLocator;
import com.codementor.learning.memory.LearnerMemoryCore;
import com.codementor.learning.memory.LearnerMemoryCore.AnchorView;
import com.codementor.learning.memory.LearnerMemoryCore.EntryView;
import com.codementor.learning.memory.LearnerMemoryModels.Source;
import com.codementor.learning.memory.LearnerMemoryModels.Status;
import com.codementor.learning.memory.LearnerMemorySelector;
import com.codementor.learning.memory.LearnerMemoryService;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.ScrollType;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.CollectionListModel;
import com.intellij.ui.JBColor;
import com.intellij.ui.JBSplitter;
import com.intellij.ui.SimpleListCellRenderer;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBList;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.ui.JBUI;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.ListSelectionModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;

/**
 * 「我的卡点」 in the 「记忆」 tab: the learner's own sticking points across courses and the code mentor. Each
 * entry shows its status, where it came from, earlier questions and explanations; the places in this project's
 * code are listed only for this project (other projects' files are never read). 「我已掌握」 masters it at once.
 */
final class LearnerMemoryView extends JPanel {
    static final String ACCESSIBLE_NAME = "我的学习卡点";

    private final Project project;
    private final LearnerMemoryCore core;
    private final String projectKey;
    private final BiConsumer<String, String> openLesson;
    private final CollectionListModel<EntryView> model = new CollectionListModel<>();
    private final JBList<EntryView> list = new JBList<>(model);
    private final CollectionListModel<AnchorView> anchorModel = new CollectionListModel<>();
    private final JBList<AnchorView> anchors = new JBList<>(anchorModel);
    private final JBTextArea detail = new JBTextArea();
    private final JBLabel summary = new JBLabel(" ");
    private final JButton master = new JButton("我已掌握");
    private final JButton delete = new JButton("删除");
    private final JButton export = new JButton("导出…");
    private final JButton jump = new JButton("跳转");
    private final LearnerMemoryCore.Listener listener = () -> later(this::load);

    private Map<String, List<AnchorView>> anchorsById = Map.of();
    private CompletableFuture<?> loading;
    private Future<?> locating;
    private boolean listening;
    private boolean reloadAfter;
    private boolean disposed;

    LearnerMemoryView(Project project, BiConsumer<String, String> openLesson) {
        super(new BorderLayout(0, JBUI.scale(4)));
        this.project = project;
        this.core = LearnerMemoryService.getInstance().core();
        this.projectKey = LearnerMemoryService.projectKey(project);
        this.openLesson = openLesson;

        JPanel top = new JPanel(new BorderLayout(JBUI.scale(6), 0));
        top.setBorder(BorderFactory.createCompoundBorder(
                JBUI.Borders.customLineBottom(JBColor.border()), JBUI.Borders.empty(4, 2)));
        summary.setFont(JBUI.Fonts.smallFont());
        summary.setForeground(JBColor.GRAY);
        top.add(summary, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, JBUI.scale(4), 0));
        master.setToolTipText("立即标为已掌握；以后在新的学习里再卡住会重新打开");
        delete.setToolTipText("删除这条卡点和它在本项目中的代码位置");
        export.setToolTipText("把学习记忆、课程笔记和薄弱点导出到本机，不联网");
        buttons.add(master);
        buttons.add(delete);
        buttons.add(export);
        top.add(buttons, BorderLayout.EAST);
        add(top, BorderLayout.NORTH);

        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(SimpleListCellRenderer.create("", LearnerMemoryView::label));
        list.getAccessibleContext().setAccessibleName(ACCESSIBLE_NAME);
        list.getEmptyText().setText("还没有卡点。问导师、检查练习或代码评审中反复出现的问题会记在这里。");
        list.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) showSelected();
        });

        detail.setEditable(false);
        detail.setLineWrap(true);
        detail.setWrapStyleWord(true);
        detail.setOpaque(false);
        detail.setBorder(JBUI.Borders.empty(4));
        detail.getAccessibleContext().setAccessibleName("卡点详情");
        anchors.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        anchors.setCellRenderer(SimpleListCellRenderer.create("", LearnerMemoryView::anchorLabel));
        anchors.getAccessibleContext().setAccessibleName("本项目中的位置");
        anchors.getEmptyText().setText("本项目中没有记录到相关代码位置。");
        anchors.addListSelectionListener(event -> updateButtons());
        anchors.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if (event.getClickCount() == 2) jumpToSelected();
            }
        });
        jump.setToolTipText("打开代码位置或对应课节");
        JPanel anchorPanel = new JPanel(new BorderLayout(0, JBUI.scale(2)));
        JPanel anchorTop = new JPanel(new BorderLayout());
        JBLabel anchorTitle = new JBLabel("本项目中的位置（代码只保存在本机，不会发送）");
        anchorTitle.setFont(JBUI.Fonts.smallFont());
        anchorTitle.setForeground(JBColor.GRAY);
        anchorTop.add(anchorTitle, BorderLayout.CENTER);
        anchorTop.add(jump, BorderLayout.EAST);
        anchorPanel.add(anchorTop, BorderLayout.NORTH);
        anchorPanel.add(new JBScrollPane(anchors), BorderLayout.CENTER);

        JPanel details = new JPanel(new BorderLayout(0, JBUI.scale(4)));
        details.add(new JBScrollPane(detail), BorderLayout.CENTER);
        details.add(anchorPanel, BorderLayout.SOUTH);

        JBSplitter split = new JBSplitter(true, 0.45f);
        JBScrollPane scroll = new JBScrollPane(list);
        scroll.setBorder(JBUI.Borders.empty());
        split.setFirstComponent(scroll);
        split.setSecondComponent(details);
        add(split, BorderLayout.CENTER);

        master.addActionListener(event -> {
            EntryView entry = list.getSelectedValue();
            if (entry != null) core.master(entry.memoryId());
        });
        delete.addActionListener(event -> deleteSelected());
        export.addActionListener(event -> StructuredExportUi.start(project, ""));
        jump.addActionListener(event -> jumpToSelected());
        updateButtons();
    }

    /** Reads entries and this project's anchors on the store's thread. */
    void load() {
        if (disposed) return;
        // Subscribe on the first visit so opening the course panel alone never loads the anchor file.
        if (!listening) {
            core.addListener(listener);
            listening = true;
        }
        if (loading != null) {
            reloadAfter = true;
            return;
        }
        var request = core.view(projectKey);
        loading = request;
        request.whenComplete((view, error) -> later(() -> {
            loading = null;
            if (error == null && view != null) render(view);
            else summary.setText("学习记忆暂时读不出来，请查看 IDE 日志。");
            if (reloadAfter) {
                reloadAfter = false;
                load();
            }
        }));
    }

    private void render(LearnerMemoryCore.View view) {
        String selected = list.getSelectedValue() == null ? null : list.getSelectedValue().memoryId();
        List<EntryView> entries = new ArrayList<>(view.entries());
        entries.sort(Comparator.comparingInt((EntryView e) -> order(e.status()))
                .thenComparing(Comparator.comparingLong(EntryView::lastTriggeredAt).reversed()));
        anchorsById = view.anchors();
        if (!entries.equals(model.getItems())) model.replaceAll(entries);
        for (int i = 0; selected != null && i < entries.size(); i++) {
            if (entries.get(i).memoryId().equals(selected)) list.setSelectedIndex(i);
        }
        long practice = entries.stream().filter(e -> e.status() == Status.NEEDS_PRACTICE).count();
        long mastered = entries.stream().filter(EntryView::mastered).count();
        summary.setText(entries.isEmpty() ? "跨课程和代码导师汇总你的卡点，只保存在本机。"
                : entries.size() + " 条卡点 · " + practice + " 条高频需练习 · " + mastered + " 条已掌握");
        showSelected();
    }

    private void showSelected() {
        EntryView entry = list.getSelectedValue();
        anchorModel.removeAll();
        if (entry == null) {
            detail.setText(model.isEmpty() ? "" : "选择一条卡点查看详情。");
            updateButtons();
            return;
        }
        detail.setText(describe(entry));
        detail.setCaretPosition(0);
        anchorModel.replaceAll(anchorsById.getOrDefault(entry.memoryId(), List.of()));
        updateButtons();
    }

    static String describe(EntryView entry) {
        StringBuilder text = new StringBuilder(entry.knowledgePoint()).append(" · ")
                .append(LearnerMemorySelector.statusLabel(entry.status()));
        text.append("\n来源：").append(sources(entry.sources()))
                .append(" · 出现 ").append(entry.occurrences()).append(" 次 · ")
                .append(entry.distinctSessions()).append(" 次学习中");
        if (!entry.patternSummary().isBlank()) text.append("\n以前卡在：").append(entry.patternSummary());
        if (!entry.recentQuestions().isEmpty()) {
            text.append("\n以前的提问：");
            for (String question : entry.recentQuestions()) text.append("\n  · ").append(question);
        }
        if (!entry.priorAngles().isEmpty()) {
            text.append("\n讲过的角度：");
            for (String angle : entry.priorAngles()) text.append("\n  · ").append(angle);
        }
        if (entry.lastTriggeredAt() > 0) {
            text.append("\n最近一次：").append(new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date(entry.lastTriggeredAt())));
        }
        return text.toString();
    }

    static String label(EntryView entry) {
        return entry.knowledgePoint() + " · " + LearnerMemorySelector.statusLabel(entry.status()) + " · "
                + sources(entry.sources()) + " · " + entry.occurrences() + " 次";
    }

    private static String anchorLabel(AnchorView anchor) {
        String where = anchor.targetName().isBlank() ? fileName(anchor.filePath()) : anchor.targetName();
        if (where.isBlank()) where = anchor.lessonId().isBlank() ? "课程" : "课节";
        String issue = anchor.issueSummary().isBlank() ? "" : " · " + anchor.issueSummary();
        return LearnerMemorySelector.sourceLabel(anchor.source()) + " · " + where + issue;
    }

    private static String sources(List<Source> sources) {
        if (sources.isEmpty()) return "—";
        List<String> labels = new ArrayList<>();
        for (Source source : sources) labels.add(LearnerMemorySelector.sourceLabel(source));
        return String.join("、", labels);
    }

    private static int order(Status status) {
        return switch (status) {
            case NEEDS_PRACTICE -> 0;
            case ACTIVE -> 1;
            case MASTERED -> 2;
        };
    }

    private static String fileName(String path) {
        if (path == null || path.isBlank()) return "";
        String normalized = path.replace('\\', '/');
        return normalized.substring(normalized.lastIndexOf('/') + 1);
    }

    private void updateButtons() {
        EntryView entry = list.getSelectedValue();
        master.setEnabled(entry != null && !entry.mastered());
        delete.setEnabled(entry != null);
        jump.setEnabled(anchors.getSelectedValue() != null);
    }

    private void deleteSelected() {
        EntryView entry = list.getSelectedValue();
        if (entry == null) return;
        int answer = Messages.showYesNoDialog(project,
                "删除卡点「" + entry.knowledgePoint() + "」？它在本项目中的代码位置也会一并删除，不可撤销。",
                "删除学习卡点", "删除", "取消", null);
        if (answer == Messages.YES) core.delete(entry.memoryId(), projectKey);
    }

    /** Code anchors open the file in this project; course anchors without code open the lesson. */
    private void jumpToSelected() {
        AnchorView anchor = anchors.getSelectedValue();
        if (anchor == null) return;
        if (!anchor.filePath().isBlank()) {
            openCode(anchor);
        } else if (!anchor.lessonId().isBlank()) {
            openLesson.accept(anchor.courseId(), anchor.lessonId());
        }
    }

    private void openCode(AnchorView anchor) {
        String base = project.getBasePath();
        if (locating != null) locating.cancel(true);
        locating = AppExecutorUtil.getAppExecutorService().submit(() -> {
            Path path = projectFile(base, anchor.filePath());
            VirtualFile file = path == null ? null : LocalFileSystem.getInstance().findFileByNioFile(path);
            later(() -> {
                if (anchor.equals(anchors.getSelectedValue())) openResolvedCode(anchor, file);
            });
        });
    }

    // Treat persisted paths as untrusted, including symlinks that have changed since the review.
    static Path projectFile(String base, String relative) {
        if (base == null || base.isBlank() || relative == null || relative.isBlank()) return null;
        try {
            Path path = Path.of(relative);
            if (path.getRoot() != null || path.normalize().startsWith("..")) return null;
            Path root = Path.of(base).toRealPath();
            Path file = root.resolve(path).toRealPath();
            return file.startsWith(root) && !file.equals(root) ? file : null;
        } catch (IOException | InvalidPathException | SecurityException unavailable) {
            return null;
        }
    }

    private void openResolvedCode(AnchorView anchor, VirtualFile file) {
        if (file == null || !file.isValid()) {
            if (!anchor.lessonId().isBlank()) {
                openLesson.accept(anchor.courseId(), anchor.lessonId());
                return;
            }
            Messages.showInfoMessage(project, "这个文件已不在本项目中。", "CodeMentor");
            return;
        }
        Editor editor = FileEditorManager.getInstance(project)
                .openTextEditor(new OpenFileDescriptor(project, file), true);
        if (editor == null || anchor.snippet().isBlank()) return;
        EvidenceLocator.Range range = EvidenceLocator.locate(editor.getDocument().getCharsSequence(), anchor.snippet(), 0);
        if (range != null) {
            editor.getCaretModel().moveToOffset(range.start());
            editor.getScrollingModel().scrollToCaret(ScrollType.CENTER);
        }
    }

    private void later(Runnable action) {
        ApplicationManager.getApplication().invokeLater(action, ModalityState.any(), ignored -> disposed || project.isDisposed());
    }

    void dispose() {
        disposed = true;
        if (listening) core.removeListener(listener);
        if (loading != null) loading.cancel(false);
        if (locating != null) locating.cancel(true);
        anchorsById = Map.of();
        model.removeAll();
        anchorModel.removeAll();
    }
}
