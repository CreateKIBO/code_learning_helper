package com.codementor.learning.export;

import com.codementor.course.CourseData.Course;
import com.codementor.course.CourseData.CourseView;
import com.codementor.course.CourseData.Lesson;
import com.codementor.course.CourseIds;
import com.codementor.course.CourseLibraryCore;
import com.codementor.course.handout.HandoutImporter;
import com.codementor.course.handout.HandoutMemory;
import com.codementor.course.handout.HandoutModels.Binding;
import com.codementor.history.LearningEvent;
import com.codementor.history.LearningEventStore;
import com.codementor.learning.memory.LearnerMemoryCore;
import com.codementor.learning.memory.LearnerMemoryModels.Source;
import com.codementor.learning.memory.LearnerSignal;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StructuredExportCollectorTest {
    @TempDir Path root;
    private final List<ExecutorService> executors = new ArrayList<>();
    private final List<Throwable> errors = new CopyOnWriteArrayList<>();
    private final AtomicLong clock = new AtomicLong(1_700_000_000_000L);

    @AfterEach
    void stop() throws InterruptedException {
        executors.forEach(ExecutorService::shutdown);
        for (ExecutorService executor : executors) assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
    }

    @Test
    void emptyStoresExportStableEmptyDocuments() throws Exception {
        CourseLibraryCore library = openLibrary();
        LearnerMemoryCore memory = openMemory();
        StructuredExportSnapshot snapshot = StructuredExportCollector.collect(library, memory, null, "/projects/a",
                new StructuredExportOptions(StructuredExportOptions.Format.BOTH,
                        StructuredExportOptions.Scope.ALL_COURSES, "", false),
                Instant.parse("2026-12-25T06:16:00Z"));
        JsonObject json = JsonParser.parseString(StructuredMemoryExport.toJson(snapshot)).getAsJsonObject();
        assertEquals(1, json.get("schemaVersion").getAsInt());
        assertEquals(0, json.getAsJsonArray("courses").size());
        assertEquals(0, json.getAsJsonArray("learnerMemory").size());
        assertTrue(StructuredMemoryExport.toMarkdown(snapshot).contains("暂时没有学习卡点。"));
    }

    @Test
    void collectsNotesMemoryAndWeakPointsWithoutLeakingLocalPaths() throws Exception {
        CourseLibraryCore library = openLibrary();
        String localRoot = root.resolve("secret-videos").toAbsolutePath().toString();
        String localVideo = localRoot + "/clip.mp4";
        String localSubtitle = localRoot + "/clip.srt";
        Course local = new Course(CourseIds.localCourseId("privacy"), "本地课");
        local.sourceRoot = localRoot;
        local.lessons.add(Lesson.local(CourseIds.localVideoId("clip"), 1, "第一集", localVideo, localSubtitle));
        CourseView imported = library.importCourse(local);
        String lessonId = imported.lessons().get(0).id();
        library.updateNotes(imported.id(), lessonId, "[01:05] 先看下标\n[01:02:03] 再看边界")
                .get().durable().get(5, TimeUnit.SECONDS);
        var doc = library.handouts().add(imported.id(),
                HandoutImporter.paste("数组讲义", "数组下标从零开始。"),
                Binding.lessons(List.of(lessonId))).get(5, TimeUnit.SECONDS);
        library.handouts().saveMemory(imported.id(), doc,
                List.of(new HandoutMemory.Point(1, "下标", "从零开始", "数组下标从零开始")))
                .get(5, TimeUnit.SECONDS);

        LearnerMemoryCore memory = openMemory();
        String snippet = "int secretAnchor = 1;";
        memory.record(LearnerSignal.negative("n1", Source.QUESTION, "s1", "数组下标越界",
                "循环条件写错", "用下标走一遍", "为什么会越界", imported.id(), List.of(),
                new LearnerSignal.AnchorDraft(imported.id(), lessonId, "src/Main.java", "main",
                        "com.example.Main#main", "越界", snippet)), "/projects/current")
                .get(5, TimeUnit.SECONDS);
        Path other = memory.projectFile("/projects/other");
        Files.createDirectories(other.getParent());
        Files.writeString(other, "{\"anchors\":[{\"snippet\":\"OTHER_PROJECT_SECRET\",\"filePath\":\"/abs/Other.java\"}]}",
                StandardCharsets.UTF_8);

        LearningEventStore history = new LearningEventStore(root.resolve("learning-events.jsonl"));
        history.append(new LearningEvent("r1", LearningEvent.Type.REVIEWED, "demo", "src/Main.java", "main",
                "s1", "数组下标越界", "关闭资源", "", "CERTAIN"));

        StructuredExportOptions hidden = new StructuredExportOptions(StructuredExportOptions.Format.BOTH,
                StructuredExportOptions.Scope.ALL_COURSES, imported.id(), false);
        StructuredExportSnapshot withoutAnchors = StructuredExportCollector.collect(
                library, memory, history.summarize(), "/projects/current", hidden,
                Instant.parse("2026-12-25T06:16:00Z"));
        String hiddenJson = StructuredMemoryExport.toJson(withoutAnchors);
        String hiddenMd = StructuredMemoryExport.toMarkdown(withoutAnchors);
        assertTrue(hiddenJson.contains("[01:05] 先看下标"));
        assertTrue(hiddenMd.contains("[01:02:03] 再看边界"));
        assertTrue(hiddenJson.contains("从零开始"));
        assertTrue(hiddenJson.contains("数组下标越界"));
        assertNoLeak(hiddenJson + hiddenMd, localRoot, localVideo, localSubtitle, "/projects/current",
                snippet, "OTHER_PROJECT_SECRET", "/abs/Other.java");
        assertFalse(hiddenJson.contains("\"anchors\""));

        StructuredExportOptions shown = new StructuredExportOptions(StructuredExportOptions.Format.JSON,
                StructuredExportOptions.Scope.CURRENT_COURSE, imported.id(), true);
        String shownJson = StructuredMemoryExport.toJson(StructuredExportCollector.collect(
                library, memory, history.summarize(), "/projects/current", shown,
                Instant.parse("2026-12-25T06:16:00Z")));
        assertTrue(shownJson.contains("src/Main.java"));
        assertTrue(shownJson.contains(snippet));
        assertNoLeak(shownJson, localRoot, localVideo, localSubtitle, "/projects/current",
                "OTHER_PROJECT_SECRET", "/abs/Other.java", "com.example.Main#main");

        StructuredExportSnapshot memoryOnly = StructuredExportCollector.collect(
                library, memory, history.summarize(), "/projects/current",
                new StructuredExportOptions(StructuredExportOptions.Format.JSON,
                        StructuredExportOptions.Scope.MEMORY_ONLY, imported.id(), false),
                Instant.parse("2026-12-25T06:16:00Z"));
        assertTrue(memoryOnly.courses().isEmpty());
        assertFalse(memoryOnly.learnerMemory().isEmpty());
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    void oneUnreadableHandoutDoesNotDropTheRestOfTheCourseMemory() throws Exception {
        CourseLibraryCore library = openLibrary();
        Course course = new Course("BV12J41137hu", "Java");
        course.lessons.add(new Lesson("BV12J41137hu", 0, 1, "第1课"));
        CourseView imported = library.importCourse(course);
        String lessonId = imported.lessons().get(0).id();
        var broken = library.handouts().add(imported.id(),
                HandoutImporter.paste("损坏讲义", "数组下标从零开始。"),
                Binding.lessons(List.of(lessonId))).get(5, TimeUnit.SECONDS);
        library.handouts().saveMemory(imported.id(), broken,
                List.of(new HandoutMemory.Point(1, "损坏点", "不应出现", "数组下标从零开始")))
                .get(5, TimeUnit.SECONDS);
        var kept = library.handouts().add(imported.id(),
                HandoutImporter.paste("完好讲义", "循环条件要覆盖边界。"),
                Binding.lessons(List.of(lessonId))).get(5, TimeUnit.SECONDS);
        library.handouts().saveMemory(imported.id(), kept,
                List.of(new HandoutMemory.Point(1, "完好点", "边界要核对", "循环条件要覆盖边界")))
                .get(5, TimeUnit.SECONDS);
        library.flush().get(5, TimeUnit.SECONDS);

        Path brokenFile = root.resolve("courses").resolve(CourseIds.courseKey(imported.id()))
                .resolve("handouts").resolve(broken.docKey() + ".json");
        Files.writeString(brokenFile, "{not-json", StandardCharsets.UTF_8);

        CourseLibraryCore reopened = openLibrary();
        LearnerMemoryCore memory = openMemory();
        StructuredExportSnapshot snapshot = StructuredExportCollector.collect(
                reopened, memory, null, "/projects/a",
                new StructuredExportOptions(StructuredExportOptions.Format.JSON,
                        StructuredExportOptions.Scope.ALL_COURSES, imported.id(), false),
                Instant.parse("2026-12-25T06:16:00Z"));
        String json = StructuredMemoryExport.toJson(snapshot);
        assertTrue(json.contains("完好点"));
        assertTrue(json.contains("边界要核对"));
        assertFalse(json.contains("损坏点"));
        assertFalse(json.contains("不应出现"));
    }

    private CourseLibraryCore openLibrary() throws Exception {
        ExecutorService io = Executors.newSingleThreadExecutor();
        executors.add(io);
        CourseLibraryCore core = new CourseLibraryCore(root.resolve("courses"), io, Runnable::run,
                clock::incrementAndGet, errors::add);
        core.load().get(5, TimeUnit.SECONDS);
        return core;
    }

    private LearnerMemoryCore openMemory() throws Exception {
        LearnerMemoryCore core = new LearnerMemoryCore(root.resolve("config/learner-memory.json"),
                root.resolve("system/project-memory"), Runnable::run, Runnable::run,
                clock::incrementAndGet, errors::add);
        core.ready().get(5, TimeUnit.SECONDS);
        return core;
    }

    private static void assertNoLeak(String text, String... forbidden) {
        for (String item : forbidden) {
            assertFalse(text.contains(item), "leaked: " + item);
        }
        assertFalse(text.contains("localPath"));
        assertFalse(text.contains("subtitlePath"));
        assertFalse(text.contains("sourceRoot"));
        assertFalse(text.contains("sourcePath"));
    }
}
