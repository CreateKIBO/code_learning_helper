package com.codementor.course;

import com.codementor.course.CourseData.CourseView;
import com.codementor.course.CourseHandoutPoints.State;
import com.codementor.course.handout.HandoutException;
import com.codementor.course.handout.HandoutImporter;
import com.codementor.course.handout.HandoutMemory;
import com.codementor.course.handout.HandoutModels.Binding;
import com.codementor.course.handout.HandoutPoints;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CourseHandoutPointsTest {
    @TempDir Path root;
    private final List<ExecutorService> executors = new ArrayList<>();
    private final List<Throwable> errors = new CopyOnWriteArrayList<>();
    private final AtomicLong clock = new AtomicLong(1_000);

    static final String HANDOUT = """
            # 第3章 数组

            ## 3.1 下标

            数组的下标从 0 开始，最后一个下标是 length - 1。访问不存在的下标会抛出异常，这是初学者最常见的错误之一，
            写循环条件时要特别小心边界，循环变量从 0 开始一直到 length - 1 为止。

            ## 3.2 找最大值

            求最大值时先假设第一个元素最大，把它存进变量 max，然后从第二个元素开始逐个比较，遇到更大的就更新 max。

            ```java
            int max = scores[0];
            for (int i = 1; i < scores.length; i++) {
                if (scores[i] > max) max = scores[i];
            }
            ```
            """;

    @AfterEach
    void stop() throws InterruptedException {
        executors.forEach(ExecutorService::shutdown);
        for (ExecutorService executor : executors) assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
    }

    private CourseLibraryCore open() throws Exception {
        ExecutorService io = Executors.newSingleThreadExecutor();
        executors.add(io);
        CourseLibraryCore core = new CourseLibraryCore(root, io, Runnable::run, clock::incrementAndGet, errors::add);
        core.load().get(5, TimeUnit.SECONDS);
        return core;
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }

    private static List<HandoutPoints.Point> points(HandoutPoints.Input input) {
        HandoutPoints.Selected first = input.sections().get(0);
        HandoutPoints.Selected last = input.sections().get(input.sections().size() - 1);
        return List.of(
                new HandoutPoints.Point("数组下标从 0 开始", first.docKey(), first.sectionId(), first.source(), "数组的下标从 0 开始", ""),
                new HandoutPoints.Point("小心循环边界", first.docKey(), first.sectionId(), first.source(), "写循环条件时要特别小心边界", ""),
                new HandoutPoints.Point("先假设第一个元素最大", last.docKey(), last.sectionId(), last.source(),
                        "先假设第一个元素最大", "int max = scores[0];"));
    }

    private record Setup(CourseLibraryCore core, CourseView view, String first, String second, String docKey) {}

    private Setup setup() throws Exception {
        CourseLibraryCore core = open();
        CourseView view = core.importCourse(CourseLibraryCoreTest.course(CourseLibraryCoreTest.VIDEO, "Java",
                CourseLibraryCoreTest.VIDEO, CourseLibraryCoreTest.OTHER));
        String first = view.lessons().get(0).id();
        String second = view.lessons().get(1).id();
        var doc = await(core.handouts().add(view.id(), HandoutImporter.paste("数组讲义", HANDOUT), Binding.lessons(List.of(first))));
        return new Setup(core, view, first, second, doc.docKey());
    }

    @Test
    void pointsAreStoredNextToTheCourseAndReadBackAsCurrent() throws Exception {
        Setup s = setup();
        assertEquals(State.NONE, await(s.core.handoutPoints().view(s.view.id(), s.first)).state());
        assertEquals(State.NO_HANDOUTS, await(s.core.handoutPoints().view(s.view.id(), s.second)).state());

        HandoutPoints.Input input = await(s.core.handoutPoints().prepare(s.view.id(), s.first, "", Runnable::run, () -> false));
        assertTrue(input.sendable(), input.problem());
        assertEquals(s.core.course(s.view.id()).lesson(s.first).handoutHash(), input.lessonHash());
        var saved = await(s.core.handoutPoints().save(s.view.id(), input, points(input)));
        assertEquals(State.READY, saved.state());
        assertEquals(3, saved.points().size());
        assertEquals("int max = scores[0];", saved.points().get(2).codeQuote());
        s.core.flush().get(5, TimeUnit.SECONDS);

        Path courseDir = root.resolve(CourseIds.courseKey(s.view.id()));
        Path file = courseDir.resolve(CourseHandoutPoints.FILE);
        assertTrue(Files.isRegularFile(file), "one level below the course directory");
        JsonObject json = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        JsonObject lesson = json.getAsJsonObject("lessons").getAsJsonObject(s.first);
        assertEquals(input.lessonHash(), lesson.get("lessonHash").getAsString());
        assertEquals(HandoutPoints.PROMPT_VERSION, lesson.get("promptVersion").getAsInt());
        try (Stream<Path> files = Files.walk(root)) {
            for (Path path : files.toList()) {
                String name = path.getFileName().toString();
                assertFalse(name.contains("learner"), "learning points never touch the learner memory: " + path);
                assertFalse(name.endsWith(".tmp"), "atomic replacement leaves no temporary file: " + path);
            }
        }
        // Generating lesson points does not write per-document AI memory hashes.
        String index = Files.readString(courseDir.resolve("handouts-index.json"));
        assertTrue(index.contains("\"pointsHash\": \"\""), index);

        CourseLibraryCore reopened = open();
        var read = await(reopened.handoutPoints().view(s.view.id(), s.first));
        assertEquals(State.READY, read.state());
        assertEquals(saved.points(), read.points());
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    void savingHandoutMemoryDoesNotStaleLessonPoints() throws Exception {
        Setup s = setup();
        HandoutPoints.Input input = await(s.core.handoutPoints().prepare(s.view.id(), s.first, "", Runnable::run, () -> false));
        await(s.core.handoutPoints().save(s.view.id(), input, points(input)));
        String hashBefore = s.core.course(s.view.id()).lesson(s.first).handoutHash();
        var doc = s.core.handouts().cachedIndex(s.view.id()).doc(s.docKey);
        var sections = await(s.core.handouts().sections(s.view.id(), s.docKey));
        String body = com.codementor.course.handout.HandoutRecall.clean(sections.get(0).rendered());
        String quote = body.substring(0, Math.min(24, body.length()));
        var notes = List.of(new HandoutMemory.Point(1, "下标", "从零开始", quote));
        var updated = await(s.core.handouts().saveMemory(s.view.id(), doc, notes));
        assertTrue(updated.hasMemory());
        assertEquals(hashBefore, s.core.course(s.view.id()).lesson(s.first).handoutHash());
        assertEquals(State.READY, await(s.core.handoutPoints().view(s.view.id(), s.first)).state());
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    void changedHandoutsOnlyMarkPointsAsOutdated() throws Exception {
        Setup s = setup();
        HandoutPoints.Input input = await(s.core.handoutPoints().prepare(s.view.id(), s.first, "", Runnable::run, () -> false));
        await(s.core.handoutPoints().save(s.view.id(), input, points(input)));
        Path file = root.resolve(CourseIds.courseKey(s.view.id())).resolve(CourseHandoutPoints.FILE);
        s.core.flush().get(5, TimeUnit.SECONDS);
        String before = Files.readString(file);

        // Refresh with new content: the old points stay, marked as outdated; nothing is generated or rewritten.
        await(s.core.handouts().replace(s.view.id(), s.docKey, HandoutImporter.paste("数组讲义", HANDOUT + "\n补充：越界会抛异常。\n")));
        var stale = await(s.core.handoutPoints().view(s.view.id(), s.first));
        assertEquals(State.STALE, stale.state());
        assertEquals(3, stale.points().size());
        s.core.flush().get(5, TimeUnit.SECONDS);
        assertEquals(before, Files.readString(file));

        // Bound elsewhere, then removed: the lesson has no handouts any more.
        await(s.core.handouts().rebind(s.view.id(), s.docKey, Binding.lessons(List.of(s.second))));
        assertEquals(State.NO_HANDOUTS, await(s.core.handoutPoints().view(s.view.id(), s.first)).state());
        assertEquals(State.NONE, await(s.core.handoutPoints().view(s.view.id(), s.second)).state());
        await(s.core.handouts().rebind(s.view.id(), s.docKey, Binding.course()));
        assertEquals(State.STALE, await(s.core.handoutPoints().view(s.view.id(), s.first)).state());
        await(s.core.handouts().remove(s.view.id(), s.docKey));
        assertEquals(State.NO_HANDOUTS, await(s.core.handoutPoints().view(s.view.id(), s.first)).state());
        s.core.flush().get(5, TimeUnit.SECONDS);
        assertEquals(before, Files.readString(file));
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    void cancelledOrRefusedGenerationWritesNothing() throws Exception {
        Setup s = setup();
        Path file = root.resolve(CourseIds.courseKey(s.view.id())).resolve(CourseHandoutPoints.FILE);
        ExecutionException cancelled = assertThrows(ExecutionException.class, () -> await(
                s.core.handoutPoints().prepare(s.view.id(), s.first, "", Runnable::run, () -> true)));
        assertInstanceOf(HandoutException.class, cancelled.getCause());
        HandoutPoints.Input input = await(s.core.handoutPoints().prepare(s.view.id(), s.first, "", Runnable::run, () -> false));
        ExecutionException tooFew = assertThrows(ExecutionException.class, () -> await(
                s.core.handoutPoints().save(s.view.id(), input, points(input).subList(0, 2))));
        assertEquals(HandoutPoints.UNVERIFIED, tooFew.getCause().getMessage());
        s.core.flush().get(5, TimeUnit.SECONDS);
        assertFalse(Files.exists(file), "nothing is cached until checked points are saved");

        // The course is removed while the model was answering: nothing is written, nothing is left.
        assertTrue(s.core.remove(s.view.id()));
        s.core.flush().get(5, TimeUnit.SECONDS);
        ExecutionException gone = assertThrows(ExecutionException.class, () -> await(
                s.core.handoutPoints().save(s.view.id(), input, points(input))));
        assertInstanceOf(IllegalStateException.class, gone.getCause());
        s.core.flush().get(5, TimeUnit.SECONDS);
        assertFalse(Files.exists(root.resolve(CourseIds.courseKey(s.view.id()))));
    }

    @Test
    void removingTheCourseDeletesItsPoints() throws Exception {
        Setup s = setup();
        HandoutPoints.Input input = await(s.core.handoutPoints().prepare(s.view.id(), s.first, "", Runnable::run, () -> false));
        await(s.core.handoutPoints().save(s.view.id(), input, points(input)));
        s.core.flush().get(5, TimeUnit.SECONDS);
        Path courseDir = root.resolve(CourseIds.courseKey(s.view.id()));
        assertTrue(Files.isRegularFile(courseDir.resolve(CourseHandoutPoints.FILE)));
        assertTrue(s.core.remove(s.view.id()));
        s.core.flush().get(5, TimeUnit.SECONDS);
        await(s.core.handouts().index("gone").exceptionally(error -> null));
        assertFalse(Files.exists(courseDir), "deleted with the course directory");
        assertEquals(null, s.core.handoutPoints().cachedView(s.view.id(), s.first));
    }
}
