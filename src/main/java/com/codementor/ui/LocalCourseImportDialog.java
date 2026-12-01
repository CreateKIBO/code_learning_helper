package com.codementor.ui;

import com.codementor.course.LocalCourseSource;
import com.codementor.course.LocalCourseSource.ScanResult;
import com.codementor.course.LocalCourseSource.ScannedLesson;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextField;
import com.intellij.ui.table.JBTable;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.Nullable;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Preview and confirmation dialog for importing local course videos or folders.
 * Allows editing the course title, toggling recursive subfolder scanning live, choosing whether to
 * auto-import sibling {@code .srt}/{@code .vtt} subtitles, and unchecking unwanted clips.
 */
final class LocalCourseImportDialog extends DialogWrapper {
    record Result(String title, String sourceRoot, boolean recursive, boolean importSubtitles,
                  List<ScannedLesson> selected) {}

    private final List<Path> selections;
    private final JBTextField titleField = new JBTextField();
    private final JBCheckBox recursiveBox = new JBCheckBox("递归扫描子文件夹", true);
    private final JBCheckBox autoSubtitlesBox = new JBCheckBox("自动导入同目录同名 .srt / .vtt 字幕", true);
    private final JBLabel summary = new JBLabel();
    private final LessonTableModel model = new LessonTableModel();
    private final JBTable table = new JBTable(model);

    private ScanResult currentScan;
    private boolean titleEditedByUser;
    private long scanGeneration;
    private boolean scanning;

    LocalCourseImportDialog(Project project, List<Path> selections, ScanResult initial) {
        super(project, true);
        this.selections = List.copyOf(selections);
        this.currentScan = initial;
        setTitle("导入本地视频课程");
        setOKButtonText("导入课程");
        setCancelButtonText("取消");

        titleField.setText(initial.suggestedTitle());
        titleField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { titleEditedByUser = true; }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { titleEditedByUser = true; }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) {}
        });

        boolean hasDirectory = selections.stream().anyMatch(Files::isDirectory);
        recursiveBox.setSelected(initial.recursive());
        recursiveBox.setEnabled(hasDirectory);
        recursiveBox.setToolTipText(hasDirectory
                ? "开启后扫描所有章节子文件夹，并按「章节 + 集数」自然数排序"
                : "仅选中了单个或多个视频文件，无需递归扫描");
        recursiveBox.addActionListener(event -> rescan());

        applyScan(initial);
        init();
    }

    @Override
    protected JComponent createCenterPanel() {
        JPanel root = new JPanel(new BorderLayout(0, 8));
        root.setPreferredSize(new Dimension(680, 440));

        JPanel top = new JPanel(new GridLayout(0, 1, 0, 6));
        JPanel titleRow = new JPanel(new BorderLayout(8, 0));
        titleRow.add(new JBLabel("课程名称"), BorderLayout.WEST);
        titleRow.add(titleField, BorderLayout.CENTER);
        top.add(titleRow);

        JPanel optionsRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        optionsRow.add(recursiveBox);
        autoSubtitlesBox.setBorder(JBUI.Borders.emptyLeft(16));
        optionsRow.add(autoSubtitlesBox);
        top.add(optionsRow);
        root.add(top, BorderLayout.NORTH);

        table.setRowSelectionAllowed(false);
        table.setFillsViewportHeight(true);
        table.getTableHeader().setReorderingAllowed(false);
        table.getColumnModel().getColumn(0).setMaxWidth(52);
        table.getColumnModel().getColumn(0).setPreferredWidth(48);
        table.getColumnModel().getColumn(1).setMaxWidth(84);
        table.getColumnModel().getColumn(1).setPreferredWidth(72);
        table.getColumnModel().getColumn(3).setMaxWidth(80);
        table.getColumnModel().getColumn(3).setPreferredWidth(68);
        model.addTableModelListener(event -> updateSummary());
        root.add(new JBScrollPane(table), BorderLayout.CENTER);

        JPanel bottom = new JPanel(new BorderLayout(8, 0));
        JPanel selectButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        JButton selectAll = new JButton("全选");
        selectAll.addActionListener(event -> model.setAllSelected(true));
        JButton selectNone = new JButton("全不选");
        selectNone.addActionListener(event -> model.setAllSelected(false));
        selectButtons.add(selectAll);
        selectButtons.add(selectNone);
        bottom.add(selectButtons, BorderLayout.WEST);
        bottom.add(summary, BorderLayout.CENTER);
        root.add(bottom, BorderLayout.SOUTH);
        return root;
    }

    @Override
    protected @Nullable ValidationInfo doValidate() {
        if (scanning) return new ValidationInfo("正在重新扫描视频目录，请稍候…");
        String title = titleField.getText().strip();
        if (title.isEmpty() || title.length() > 150) {
            return new ValidationInfo("请输入 1 至 150 字的课程名称。", titleField);
        }
        if (model.selectedLessons().isEmpty()) {
            return new ValidationInfo("请至少勾选 1 个要导入的视频文件。");
        }
        return null;
    }

    Result result() {
        return new Result(titleField.getText().strip(), currentScan.sourceRoot(),
                recursiveBox.isSelected(), autoSubtitlesBox.isSelected(), model.selectedLessons());
    }

    private void rescan() {
        long gen = ++scanGeneration;
        boolean recursive = recursiveBox.isSelected();
        scanning = true;
        summary.setText("正在扫描视频文件…");
        setOKActionEnabled(false);
        AppExecutorUtil.getAppExecutorService().submit(() -> {
            try {
                ScanResult rescanned = LocalCourseSource.scan(selections, recursive);
                ApplicationManager.getApplication().invokeLater(() -> {
                    if (gen != scanGeneration || isDisposed()) return;
                    scanning = false;
                    applyScan(rescanned);
                    setOKActionEnabled(true);
                }, ModalityState.any());
            } catch (Exception error) {
                ApplicationManager.getApplication().invokeLater(() -> {
                    if (gen != scanGeneration || isDisposed()) return;
                    scanning = false;
                    model.setLessons(List.of());
                    summary.setText(error.getMessage() == null ? "当前目录未找到视频文件。" : error.getMessage());
                    setOKActionEnabled(false);
                }, ModalityState.any());
            }
        });
    }

    private void applyScan(ScanResult scan) {
        currentScan = scan;
        if (!titleEditedByUser && !scan.suggestedTitle().isBlank()) {
            titleField.setText(scan.suggestedTitle());
            titleEditedByUser = false;
        }
        model.setLessons(scan.lessons());
        updateSummary();
    }

    private void updateSummary() {
        List<ScannedLesson> chosen = model.selectedLessons();
        long subs = chosen.stream().filter(item -> item.subtitlePath() != null).count();
        String text = "已选 " + chosen.size() + " / " + model.getRowCount() + " 集"
                + (subs > 0 ? " · 自动识别 " + subs + " 个字幕文件" : "")
                + (currentScan.truncated() ? "（最多导入 " + LocalCourseSource.MAX_LESSONS + " 集）" : "");
        summary.setText(text);
    }

    private static final class LessonTableModel extends AbstractTableModel {
        private final List<ScannedLesson> rows = new ArrayList<>();
        private final List<Boolean> checked = new ArrayList<>();

        void setLessons(List<ScannedLesson> lessons) {
            rows.clear();
            checked.clear();
            rows.addAll(lessons);
            for (int i = 0; i < lessons.size(); i++) checked.add(Boolean.TRUE);
            fireTableDataChanged();
        }

        void setAllSelected(boolean value) {
            for (int i = 0; i < checked.size(); i++) checked.set(i, value);
            fireTableDataChanged();
        }

        List<ScannedLesson> selectedLessons() {
            List<ScannedLesson> result = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                if (Boolean.TRUE.equals(checked.get(i))) result.add(rows.get(i));
            }
            return result;
        }

        @Override public int getRowCount() { return rows.size(); }

        @Override public int getColumnCount() { return 4; }

        @Override
        public String getColumnName(int column) {
            return switch (column) {
                case 0 -> "导入";
                case 1 -> "序号";
                case 2 -> "识别集数标题";
                case 3 -> "字幕";
                default -> "";
            };
        }

        @Override
        public Class<?> getColumnClass(int columnIndex) {
            return columnIndex == 0 ? Boolean.class : String.class;
        }

        @Override
        public boolean isCellEditable(int rowIndex, int columnIndex) {
            return columnIndex == 0;
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            ScannedLesson item = rows.get(rowIndex);
            return switch (columnIndex) {
                case 0 -> checked.get(rowIndex);
                case 1 -> "第 " + (rowIndex + 1) + " 集";
                case 2 -> item.title();
                case 3 -> item.subtitlePath() != null ? "已匹配" : "—";
                default -> "";
            };
        }

        @Override
        public void setValueAt(Object value, int rowIndex, int columnIndex) {
            if (columnIndex == 0 && value instanceof Boolean flag) {
                checked.set(rowIndex, flag);
                fireTableCellUpdated(rowIndex, columnIndex);
            }
        }
    }
}
