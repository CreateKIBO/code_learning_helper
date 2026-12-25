package com.codementor.learning.export;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StructuredMemoryExportTest {
    @TempDir Path root;

    @Test
    void jsonKeepsSchemaFieldsAndMarkdownKeepsTimestamps() {
        StructuredExportSnapshot snapshot = sample(true);
        JsonObject json = JsonParser.parseString(StructuredMemoryExport.toJson(snapshot)).getAsJsonObject();
        assertEquals(1, json.get("schemaVersion").getAsInt());
        assertEquals("2026-12-25T06:16:00Z", json.get("exportedAt").getAsString());
        assertEquals("ALL_COURSES", json.get("scope").getAsString());
        JsonObject memory = json.getAsJsonArray("learnerMemory").get(0).getAsJsonObject();
        for (String field : List.of("memoryId", "knowledgePoint", "patternSummary", "status", "sources",
                "occurrences", "distinctSessions", "resolvedStreak", "priorAngles", "recentQuestions",
                "lastTriggeredAt", "courseId", "anchors")) {
            assertTrue(memory.has(field), field);
        }
        assertEquals("src/Main.java", memory.getAsJsonArray("anchors").get(0).getAsJsonObject()
                .get("filePath").getAsString());
        JsonObject course = json.getAsJsonArray("courses").get(0).getAsJsonObject();
        assertTrue(course.has("handoutMemory"));
        JsonObject lesson = course.getAsJsonArray("lessons").get(0).getAsJsonObject();
        assertTrue(lesson.get("notes").getAsString().contains("[01:05]"));
        assertTrue(lesson.get("notes").getAsString().contains("[01:02:03]"));
        assertTrue(lesson.has("handoutPoints"));
        assertTrue(json.getAsJsonObject("weakPoints").has("items"));

        String markdown = StructuredMemoryExport.toMarkdown(snapshot);
        assertTrue(markdown.startsWith("---\n"));
        assertTrue(markdown.contains("schemaVersion: 1"));
        assertTrue(markdown.contains("### 需要练习"));
        assertTrue(markdown.contains("[01:05] 下标从 0 开始"));
        assertTrue(markdown.contains("[01:02:03] 回看边界"));
        assertTrue(markdown.contains("**本集学习重点**"));
        assertTrue(markdown.contains("**讲义记忆**"));
        assertFalse(markdown.contains("localPath"));
    }

    @Test
    void emptySnapshotStillRendersStableDocuments() {
        StructuredExportSnapshot empty = new StructuredExportSnapshot(1, "2026-12-25T00:00:00Z", "MEMORY_ONLY",
                false, List.of(), List.of(),
                new StructuredExportSnapshot.WeakPoints(0, 0, 0, 0, 0, 0, 0, List.of()));
        JsonObject json = JsonParser.parseString(StructuredMemoryExport.toJson(empty)).getAsJsonObject();
        assertEquals(0, json.getAsJsonArray("learnerMemory").size());
        assertEquals(0, json.getAsJsonArray("courses").size());
        String markdown = StructuredMemoryExport.toMarkdown(empty);
        assertTrue(markdown.contains("暂时没有学习卡点。"));
        assertTrue(markdown.contains("暂时没有薄弱点统计。"));
    }

    @Test
    void sanitizerDropsAbsolutePathsAndMasksSecrets() {
        assertEquals("", StructuredExportSanitizer.relativePath("/home/me/Secret.java"));
        assertEquals("", StructuredExportSanitizer.relativePath("C:\\proj\\A.java"));
        assertEquals("", StructuredExportSanitizer.relativePath("../outside.java"));
        assertEquals("src/Main.java", StructuredExportSanitizer.relativePath("src/Main.java"));
        String masked = StructuredExportSanitizer.snippet("api_key = \"sk-secret-value-123456\"");
        assertFalse(masked.contains("sk-secret-value-123456"));
        String define = StructuredExportSanitizer.notes("#define API_KEY \"c-raw-api-key\"\nint ready = 1;");
        assertFalse(define.contains("c-raw-api-key"));
        assertTrue(define.contains("#define API_KEY \"***\""));
    }

    @Test
    void truncationDoesNotSplitASurrogatePair() {
        String emoji = "\uD83D\uDE00";
        String cut = StructuredExportSanitizer.text("ab" + emoji + "cd", 3);
        assertEquals("ab", cut);
        assertFalse(Character.isHighSurrogate(cut.charAt(cut.length() - 1)));
        assertEquals("ab" + emoji, StructuredExportSanitizer.text("ab" + emoji + "cd", 4));
    }

    @Test
    void masteredItemsUseCheckedObsidianTasks() {
        var mastered = new StructuredExportSnapshot.MemoryEntry(
                "m2", "循环边界", "已经改对", "MASTERED", List.of("REVIEW"),
                2, 2, 2, List.of(), List.of(),
                "2026-12-25T06:00:00Z", "course-1", List.of());
        var active = new StructuredExportSnapshot.MemoryEntry(
                "m3", "空指针", "还在练", "ACTIVE", List.of("QUESTION"),
                1, 1, 0, List.of(), List.of(),
                "2026-12-25T06:00:00Z", "course-1", List.of());
        StructuredExportSnapshot snapshot = new StructuredExportSnapshot(1, "2026-12-25T06:16:00Z", "MEMORY_ONLY",
                false, List.of(sample(false).learnerMemory().get(0), mastered, active), List.of(),
                new StructuredExportSnapshot.WeakPoints(0, 0, 0, 0, 0, 0, 0, List.of()));
        String markdown = StructuredMemoryExport.toMarkdown(snapshot);
        assertTrue(markdown.contains("- [ ] 数组下标"));
        assertTrue(markdown.contains("- [ ] 空指针"));
        assertTrue(markdown.contains("- [x] 循环边界"));
        assertFalse(markdown.contains("- [ ] 循环边界"));
    }

    @Test
    void atomicWriteUsesUtf8AndLeavesNoTempFile() throws Exception {
        Path target = root.resolve("out.json");
        Files.writeString(target, "old", StandardCharsets.UTF_8);
        StructuredMemoryExport.atomicWrite(target, "{\"ok\":true,\"note\":\"笔记\"}");
        assertEquals("{\"ok\":true,\"note\":\"笔记\"}", Files.readString(target, StandardCharsets.UTF_8));
        assertFalse(Files.exists(root.resolve("out.json.tmp")));

        StructuredExportSnapshot snapshot = sample(false);
        List<Path> written = StructuredMemoryExport.write(root.resolve("pack.json"),
                StructuredExportOptions.Format.BOTH, snapshot);
        assertEquals(2, written.size());
        assertTrue(Files.readString(root.resolve("pack.json")).contains("\"schemaVersion\": 1"));
        assertTrue(Files.readString(root.resolve("pack.md")).contains("# CodeMentor 学习导出"));
    }

    private static StructuredExportSnapshot sample(boolean anchors) {
        var anchor = new StructuredExportSnapshot.Anchor("src/Main.java", "main", "越界", "int i = 0;");
        var entry = new StructuredExportSnapshot.MemoryEntry(
                "m1", "数组下标", "循环条件写错", "NEEDS_PRACTICE", List.of("QUESTION"),
                3, 2, 0, List.of("用下标走一遍"), List.of("为什么会越界"),
                "2026-12-25T06:00:00Z", "course-1", anchors ? List.of(anchor) : List.of());
        var lesson = new StructuredExportSnapshot.Lesson(
                "BV:1", "第1课", true, 65,
                "[01:05] 下标从 0 开始\n[01:02:03] 回看边界",
                List.of(new StructuredExportSnapshot.HandoutPoint("下标从 0 开始", "数组讲义", "下标从 0 开始", "")));
        var course = new StructuredExportSnapshot.Course("course-1", "Java", List.of(lesson),
                List.of(new StructuredExportSnapshot.HandoutMemoryPoint("数组讲义", 1, "下标", "从 0 开始", "下标从 0 开始")));
        var weak = new StructuredExportSnapshot.WeakPoints(1, 1, 0, 0, 0, 0, 0,
                List.of(new StructuredExportSnapshot.WeakPoint("数组下标", 2)));
        return new StructuredExportSnapshot(1, "2026-12-25T06:16:00Z", "ALL_COURSES", anchors,
                List.of(entry), List.of(course), weak);
    }
}
