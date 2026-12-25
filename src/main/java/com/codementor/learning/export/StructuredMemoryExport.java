package com.codementor.learning.export;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/** Renders schema v1 JSON and Obsidian-friendly Markdown, then writes them atomically as UTF-8. */
public final class StructuredMemoryExport {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private StructuredMemoryExport() {}

    public static String toJson(StructuredExportSnapshot snapshot) {
        JsonObject root = new JsonObject();
        root.addProperty("schemaVersion", snapshot.schemaVersion());
        root.addProperty("exportedAt", snapshot.exportedAt());
        root.addProperty("scope", snapshot.scope());
        root.addProperty("includeProjectAnchors", snapshot.includeProjectAnchors());
        root.add("learnerMemory", memoryJson(snapshot.learnerMemory()));
        root.add("courses", coursesJson(snapshot.courses()));
        root.add("weakPoints", weakJson(snapshot.weakPoints()));
        String json = GSON.toJson(root);
        if (json.length() > StructuredExportSanitizer.MAX_EXPORT_CHARS) {
            throw new IllegalStateException("导出内容超过体积上限");
        }
        return json;
    }

    public static String toMarkdown(StructuredExportSnapshot snapshot) {
        StringBuilder out = new StringBuilder();
        out.append("---\n");
        out.append("schemaVersion: ").append(snapshot.schemaVersion()).append('\n');
        out.append("exportedAt: ").append(snapshot.exportedAt()).append('\n');
        out.append("scope: ").append(snapshot.scope()).append('\n');
        out.append("includeProjectAnchors: ").append(snapshot.includeProjectAnchors()).append('\n');
        out.append("---\n\n");
        out.append("# CodeMentor 学习导出\n\n");
        out.append("> 本机导出，不含 API Key、模型地址、Cookie 或本机绝对路径。\n\n");
        appendMemory(out, snapshot.learnerMemory(), snapshot.includeProjectAnchors());
        appendWeakPoints(out, snapshot.weakPoints());
        appendCourses(out, snapshot.courses());
        if (out.length() > StructuredExportSanitizer.MAX_EXPORT_CHARS) {
            throw new IllegalStateException("导出内容超过体积上限");
        }
        return out.toString();
    }

    public static List<Path> write(Path target, StructuredExportOptions.Format format, StructuredExportSnapshot snapshot)
            throws IOException {
        List<Path> written = new ArrayList<>();
        if (format == StructuredExportOptions.Format.JSON || format == StructuredExportOptions.Format.BOTH) {
            Path json = format == StructuredExportOptions.Format.BOTH ? withExtension(target, ".json") : target;
            atomicWrite(json, toJson(snapshot));
            written.add(json);
        }
        if (format == StructuredExportOptions.Format.MARKDOWN || format == StructuredExportOptions.Format.BOTH) {
            Path markdown = format == StructuredExportOptions.Format.BOTH ? withExtension(target, ".md") : target;
            atomicWrite(markdown, toMarkdown(snapshot));
            written.add(markdown);
        }
        return List.copyOf(written);
    }

    public static void atomicWrite(Path target, String content) throws IOException {
        Path parent = target.getParent();
        if (parent != null) Files.createDirectories(parent);
        Path temp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(temp, content, StandardCharsets.UTF_8);
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    static Path withExtension(Path target, String extension) {
        String name = target.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        return target.resolveSibling(base + extension);
    }

    private static JsonArray memoryJson(List<StructuredExportSnapshot.MemoryEntry> entries) {
        JsonArray array = new JsonArray();
        for (StructuredExportSnapshot.MemoryEntry entry : entries) {
            JsonObject item = new JsonObject();
            item.addProperty("memoryId", entry.memoryId());
            item.addProperty("knowledgePoint", entry.knowledgePoint());
            item.addProperty("patternSummary", entry.patternSummary());
            item.addProperty("status", entry.status());
            item.add("sources", strings(entry.sources()));
            item.addProperty("occurrences", entry.occurrences());
            item.addProperty("distinctSessions", entry.distinctSessions());
            item.addProperty("resolvedStreak", entry.resolvedStreak());
            item.add("priorAngles", strings(entry.priorAngles()));
            item.add("recentQuestions", strings(entry.recentQuestions()));
            item.addProperty("lastTriggeredAt", entry.lastTriggeredAt());
            item.addProperty("courseId", entry.courseId());
            if (entry.anchors() != null && !entry.anchors().isEmpty()) {
                JsonArray anchors = new JsonArray();
                for (StructuredExportSnapshot.Anchor anchor : entry.anchors()) {
                    JsonObject row = new JsonObject();
                    row.addProperty("filePath", anchor.filePath());
                    row.addProperty("targetName", anchor.targetName());
                    row.addProperty("issueSummary", anchor.issueSummary());
                    row.addProperty("snippet", anchor.snippet());
                    anchors.add(row);
                }
                item.add("anchors", anchors);
            }
            array.add(item);
        }
        return array;
    }

    private static JsonArray coursesJson(List<StructuredExportSnapshot.Course> courses) {
        JsonArray array = new JsonArray();
        for (StructuredExportSnapshot.Course course : courses) {
            JsonObject item = new JsonObject();
            item.addProperty("courseId", course.courseId());
            item.addProperty("title", course.title());
            JsonArray lessons = new JsonArray();
            for (StructuredExportSnapshot.Lesson lesson : course.lessons()) {
                JsonObject row = new JsonObject();
                row.addProperty("lessonId", lesson.lessonId());
                row.addProperty("title", lesson.title());
                row.addProperty("watched", lesson.watched());
                row.addProperty("seconds", lesson.seconds());
                row.addProperty("notes", lesson.notes());
                JsonArray points = new JsonArray();
                for (StructuredExportSnapshot.HandoutPoint point : lesson.handoutPoints()) {
                    JsonObject p = new JsonObject();
                    p.addProperty("text", point.text());
                    p.addProperty("source", point.source());
                    p.addProperty("sourceQuote", point.sourceQuote());
                    p.addProperty("codeQuote", point.codeQuote());
                    points.add(p);
                }
                row.add("handoutPoints", points);
                lessons.add(row);
            }
            item.add("lessons", lessons);
            JsonArray memory = new JsonArray();
            for (StructuredExportSnapshot.HandoutMemoryPoint point : course.handoutMemory()) {
                JsonObject p = new JsonObject();
                p.addProperty("docTitle", point.docTitle());
                p.addProperty("section", point.section());
                p.addProperty("concept", point.concept());
                p.addProperty("note", point.note());
                p.addProperty("quote", point.quote());
                memory.add(p);
            }
            item.add("handoutMemory", memory);
            array.add(item);
        }
        return array;
    }

    private static JsonObject weakJson(StructuredExportSnapshot.WeakPoints weak) {
        JsonObject item = new JsonObject();
        if (weak == null) {
            item.addProperty("reviewedSuggestions", 0);
            item.add("items", new JsonArray());
            return item;
        }
        item.addProperty("reviewedSuggestions", weak.reviewedSuggestions());
        item.addProperty("explanationViews", weak.explanationViews());
        item.addProperty("completedVerifications", weak.completedVerifications());
        item.addProperty("resolvedVerifications", weak.resolvedVerifications());
        item.addProperty("helpfulFeedback", weak.helpfulFeedback());
        item.addProperty("notHelpfulFeedback", weak.notHelpfulFeedback());
        item.addProperty("falsePositiveFeedback", weak.falsePositiveFeedback());
        JsonArray items = new JsonArray();
        for (StructuredExportSnapshot.WeakPoint point : weak.items()) {
            JsonObject row = new JsonObject();
            row.addProperty("knowledgePoint", point.knowledgePoint());
            row.addProperty("occurrences", point.occurrences());
            items.add(row);
        }
        item.add("items", items);
        return item;
    }

    private static JsonArray strings(List<String> values) {
        JsonArray array = new JsonArray();
        if (values != null) for (String value : values) array.add(value);
        return array;
    }

    private static void appendMemory(StringBuilder out, List<StructuredExportSnapshot.MemoryEntry> entries,
                                     boolean anchors) {
        out.append("## 卡点复习清单\n\n");
        if (entries.isEmpty()) {
            out.append("暂时没有学习卡点。\n\n");
            return;
        }
        appendStatus(out, "需要练习", "NEEDS_PRACTICE", entries, anchors);
        appendStatus(out, "进行中", "ACTIVE", entries, anchors);
        appendStatus(out, "已掌握", "MASTERED", entries, anchors);
    }

    private static void appendStatus(StringBuilder out, String heading, String status,
                                     List<StructuredExportSnapshot.MemoryEntry> entries, boolean anchors) {
        List<StructuredExportSnapshot.MemoryEntry> group = entries.stream()
                .filter(entry -> status.equals(entry.status())).toList();
        if (group.isEmpty()) return;
        out.append("### ").append(heading).append("\n\n");
        String box = "MASTERED".equals(status) ? "- [x] " : "- [ ] ";
        for (StructuredExportSnapshot.MemoryEntry entry : group) {
            out.append(box).append(escape(entry.knowledgePoint()));
            if (!entry.patternSummary().isBlank()) out.append(" — ").append(escape(entry.patternSummary()));
            out.append('\n');
            if (!entry.recentQuestions().isEmpty()) {
                out.append("  - 最近提问：").append(escape(String.join("；", entry.recentQuestions()))).append('\n');
            }
            if (anchors) {
                for (StructuredExportSnapshot.Anchor anchor : entry.anchors()) {
                    out.append("  - 位置：`").append(anchor.filePath()).append('`');
                    if (!anchor.targetName().isBlank()) out.append(" · ").append(escape(anchor.targetName()));
                    out.append('\n');
                }
            }
        }
        out.append('\n');
    }

    private static void appendWeakPoints(StringBuilder out, StructuredExportSnapshot.WeakPoints weak) {
        out.append("## 薄弱点\n\n");
        if (weak == null || weak.items().isEmpty()) {
            out.append("暂时没有薄弱点统计。\n\n");
            return;
        }
        for (StructuredExportSnapshot.WeakPoint point : weak.items()) {
            out.append("- ").append(escape(point.knowledgePoint()))
                    .append("（").append(point.occurrences()).append(" 次）\n");
        }
        out.append('\n');
    }

    private static void appendCourses(StringBuilder out, List<StructuredExportSnapshot.Course> courses) {
        if (courses.isEmpty()) return;
        out.append("## 课程\n\n");
        for (StructuredExportSnapshot.Course course : courses) {
            out.append("### ").append(escape(course.title())).append("\n\n");
            for (StructuredExportSnapshot.Lesson lesson : course.lessons()) {
                out.append("#### ").append(escape(lesson.title()));
                out.append(lesson.watched() ? "（已看）" : "（未看）");
                out.append(" · ").append(lesson.seconds()).append(" 秒\n\n");
                if (!lesson.notes().isBlank()) {
                    out.append(lesson.notes()).append("\n\n");
                }
                if (!lesson.handoutPoints().isEmpty()) {
                    out.append("**本集学习重点**\n\n");
                    for (StructuredExportSnapshot.HandoutPoint point : lesson.handoutPoints()) {
                        out.append("- ").append(escape(point.text()));
                        if (!point.source().isBlank()) out.append("（").append(escape(point.source())).append('）');
                        out.append('\n');
                    }
                    out.append('\n');
                }
            }
            if (!course.handoutMemory().isEmpty()) {
                out.append("**讲义记忆**\n\n");
                for (StructuredExportSnapshot.HandoutMemoryPoint point : course.handoutMemory()) {
                    out.append("- ").append(escape(point.concept())).append("：")
                            .append(escape(point.note())).append('\n');
                }
                out.append('\n');
            }
        }
    }

    private static String escape(String value) {
        return value == null ? "" : value.replace("\r", "");
    }
}
