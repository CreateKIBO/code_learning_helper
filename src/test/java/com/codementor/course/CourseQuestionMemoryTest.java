package com.codementor.course;

import com.codementor.course.CourseData.CourseView;
import com.codementor.course.CourseTutor.Task;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CourseQuestionMemoryTest {
    private static final String VIDEO = CourseLibraryCoreTest.VIDEO;
    private static final String FOR_LOOP = "请问老师，for 循环为什么会越界？";

    @TempDir Path root;
    private final List<ExecutorService> executors = new ArrayList<>();
    private final List<Throwable> errors = new CopyOnWriteArrayList<>();
    private final AtomicLong clock = new AtomicLong(1_000);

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

    private static void ask(CourseLibraryCore core, int part, String question) throws Exception {
        core.appendExchange(VIDEO, VIDEO + ":" + part, question, "answer", "项目 A").get(5, TimeUnit.SECONDS)
                .durable().get(5, TimeUnit.SECONDS);
    }

    private Path memoryFile() {
        return root.resolve(CourseIds.courseKey(VIDEO)).resolve(CourseQuestionMemory.FILE);
    }

    @Test
    void sameQuestionInOtherWordsIsOneEntryButDifferentQuestionsStayApart() {
        assertEquals(CourseQuestionMemory.key("for循环为什么会越界"), CourseQuestionMemory.key(FOR_LOOP));
        assertTrue(CourseQuestionMemory.similarity(CourseQuestionMemory.key("为什么数组下标从0开始"),
                CourseQuestionMemory.key("数组下标为什么从 0 开始？")) >= CourseQuestionMemory.SAME);
        double other = CourseQuestionMemory.similarity(CourseQuestionMemory.key("for循环为什么会越界"),
                CourseQuestionMemory.key("数组为什么会越界"));
        assertTrue(other < CourseQuestionMemory.SAME && other >= CourseQuestionMemory.RELATED, "related, not the same: " + other);

        CourseQuestionMemory.Data data = new CourseQuestionMemory.Data();
        CourseQuestionMemory.record(data, VIDEO + ":1", FOR_LOOP, 1);
        CourseQuestionMemory.record(data, VIDEO + ":2", "for循环为什么会越界", 2);
        CourseQuestionMemory.record(data, VIDEO + ":2", "数组为什么会越界", 3);
        CourseQuestionMemory.record(data, VIDEO + ":3", "什么是接口", 4);
        CourseQuestionMemory.record(data, VIDEO + ":3", "  ？？  ", 5);
        var view = CourseQuestionMemory.view(VIDEO, data);
        assertEquals(3, view.entries().size());
        var repeated = view.entries().get(0);
        assertEquals(FOR_LOOP, repeated.question(), "first wording is kept; repeats come first");
        assertEquals(2, repeated.count());
        assertTrue(repeated.needsPractice());
        assertEquals(List.of(VIDEO + ":1", VIDEO + ":2"), repeated.lessonIds());
        assertEquals(1, view.practiceCount());
        assertEquals(4, view.askedCount());
        assertFalse(view.entries().get(1).needsPractice(), "asked once: not marked");
    }

    @Test
    void entriesAreCappedDroppingOldOneOffQuestionsFirst() {
        CourseQuestionMemory.Data data = new CourseQuestionMemory.Data();
        CourseQuestionMemory.record(data, VIDEO + ":1", FOR_LOOP, 0);
        CourseQuestionMemory.record(data, VIDEO + ":1", FOR_LOOP, 1);
        for (int i = 0; i < CourseQuestionMemory.MAX_ENTRIES + 10; i++) {
            String question = UUID.nameUUIDFromBytes(("q" + i).getBytes(StandardCharsets.UTF_8)).toString();
            CourseQuestionMemory.record(data, VIDEO + ":1", question, 10 + i);
        }
        assertEquals(CourseQuestionMemory.MAX_ENTRIES, data.entries.size());
        var view = CourseQuestionMemory.view(VIDEO, data);
        assertEquals(FOR_LOOP, view.entries().get(0).question(), "a repeated question outlives one-off ones");
        assertTrue(view.entries().stream().noneMatch(entry -> entry.firstAt() == 10), "the oldest one-off went first");
    }

    @Test
    void memoryFollowsTheCourseConversationsIsSavedWithTheCourseAndRebuildsFromThem() throws Exception {
        CourseLibraryCore core = open();
        core.importCourse(CourseLibraryCoreTest.parts(VIDEO, "Java", 3));
        ask(core, 1, FOR_LOOP);
        ask(core, 2, "for循环为什么会越界");
        ask(core, 3, "什么是接口");

        var memory = core.questionMemory(VIDEO).get(5, TimeUnit.SECONDS);
        assertEquals(2, memory.entries().size());
        assertEquals(2, memory.entries().get(0).count());
        assertEquals(List.of(VIDEO + ":1", VIDEO + ":2"), memory.entries().get(0).lessonIds());
        core.flush().get(5, TimeUnit.SECONDS);
        assertTrue(Files.isRegularFile(memoryFile()), "kept in the course directory of the shared library");

        assertEquals(memory, open().questionMemory(VIDEO).get(5, TimeUnit.SECONDS), "read back from the file");

        Files.delete(memoryFile());
        CourseLibraryCore rebuilt = open();
        assertEquals(memory, rebuilt.questionMemory(VIDEO).get(5, TimeUnit.SECONDS), "rebuilt from conversation.json");
        assertEquals(memory, rebuilt.rebuildQuestionMemory(VIDEO).get(5, TimeUnit.SECONDS));

        Files.writeString(memoryFile(), "{broken", StandardCharsets.UTF_8);
        assertEquals(memory, open().questionMemory(VIDEO).get(5, TimeUnit.SECONDS), "a damaged copy is rebuilt");
        assertTrue(errors.stream().allMatch(error -> error.getMessage().contains("Question memory")), errors.toString());
    }

    @Test
    void removingTheCourseRemovesItsMemoryWithoutLeavingAFile() throws Exception {
        CourseLibraryCore core = open();
        core.importCourse(CourseLibraryCoreTest.parts(VIDEO, "Java", 1));
        ask(core, 1, FOR_LOOP);
        assertNotNull(core.cachedQuestionMemory(VIDEO));
        assertTrue(core.remove(VIDEO));
        core.flush().get(5, TimeUnit.SECONDS);
        assertNull(core.cachedQuestionMemory(VIDEO));
        assertFalse(Files.exists(memoryFile()));
        assertFalse(Files.exists(root.resolve(CourseIds.courseKey(VIDEO))), "no orphan course directory");
        assertThrows(Exception.class, () -> core.questionMemory(VIDEO).get(5, TimeUnit.SECONDS));
        assertTrue(errors.isEmpty(), errors.toString());
    }

    @Test
    void questionsCarryOnlyTheFewRelatedEntriesOfTheirOwnCourse() {
        CourseQuestionMemory.Data data = new CourseQuestionMemory.Data();
        CourseQuestionMemory.record(data, VIDEO + ":1", FOR_LOOP, 1);
        CourseQuestionMemory.record(data, VIDEO + ":2", "for循环为什么会越界", 2);
        CourseQuestionMemory.record(data, VIDEO + ":2", "什么是接口", 3);
        CourseView course = CourseData.CourseView.of(CourseLibraryCoreTest.parts(VIDEO, "Java", 2));
        var hints = CourseQuestionMemory.hints(CourseQuestionMemory.view(VIDEO, data), course, "for 循环为什么会越界");
        assertEquals(1, hints.size(), "unrelated questions stay out of the request");
        assertTrue(hints.get(0).sameAsCurrent());
        assertTrue(hints.get(0).needsPractice());
        assertEquals(2, hints.get(0).timesAsked());
        assertEquals(List.of("第 2 集 P2", "第 1 集 P1"), hints.get(0).lessons());
        assertNull(CourseQuestionMemory.hints(null, course, "x"), "not read yet: nothing attached");

        List<LessonContent.ExchangeView> turns = new ArrayList<>();
        for (int i = 1; i <= 6; i++) turns.add(new LessonContent.ExchangeView("" + i, "问 " + i, "答 " + i, "项目 A", i));
        var request = CourseTutor.request(Task.QUESTION, new CourseTutor.Material("数组", "", "", turns, "", hints),
                null, "for 循环为什么会越界");
        JsonObject json = JsonParser.parseString(request.data()).getAsJsonObject();
        assertEquals(4, json.getAsJsonArray("recent_questions").size(), "the lesson's recent turns stay");
        JsonObject memory = json.getAsJsonObject("course_memory");
        assertTrue(memory.get("asked_before").getAsBoolean());
        JsonObject related = memory.getAsJsonArray("related").get(0).getAsJsonObject();
        assertEquals(2, related.get("times_asked").getAsInt());
        assertTrue(related.get("needs_practice").getAsBoolean());
        assertFalse(request.data().contains("什么是接口"));

        var withoutMemory = CourseTutor.request(Task.QUESTION, new CourseTutor.Material("数组", "", "", turns, ""), null, "x");
        assertFalse(withoutMemory.data().contains("course_memory"));
        var assessment = CourseTutor.request(Task.ASSESSMENT, new CourseTutor.Material("数组", "", "", turns, "", hints), null, "");
        assertFalse(assessment.data().contains("course_memory"), "only questions carry the memory");
    }
}
