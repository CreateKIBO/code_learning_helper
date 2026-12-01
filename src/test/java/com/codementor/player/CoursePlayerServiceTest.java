package com.codementor.player;

import com.codementor.course.CourseData.Course;
import com.codementor.course.CourseData.Lesson;
import com.codementor.course.CourseLibraryCore;
import com.codementor.course.LessonContent;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** The global session with a fake host: no native window, but the real library and EDT callbacks. */
public class CoursePlayerServiceTest extends LightPlatformTestCase {
    private static final String VIDEO = "BV12J41137hu";
    private ExecutorService io;
    private CourseLibraryCore library;
    private CoursePlayerService service;
    private FakeHost host;
    private Path root;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        root = Files.createTempDirectory("codementor-player");
        io = Executors.newSingleThreadExecutor();
        library = new CourseLibraryCore(root, io, Runnable::run, System::currentTimeMillis, error -> {});
        library.load().get(5, TimeUnit.SECONDS);
        Course course = new Course(VIDEO, "JavaWeb");
        for (int part = 1; part <= 3; part++) course.lessons.add(new Lesson(VIDEO, part, part, "P" + part));
        library.importCourse(course);
        library.recordResume(VIDEO, VIDEO + ":2", 1_120);
        service = new CoursePlayerService(library, false);
        host = new FakeHost();
        service.setHostFactoryForTests(failed -> host);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            Disposer.dispose(service);
            io.shutdownNow();
        } finally {
            super.tearDown();
        }
    }

    public void testEvidenceReviewSeeksInPlaceAndContinueLearningReturnsToTheResumePoint() throws Exception {
        service.continueLearning(getProject(), VIDEO, null);
        var opened = host.requests.get(0);
        assertEquals(VIDEO + ":2", opened.lessonId());
        assertEquals(1_120, opened.seconds());
        assertFalse(opened.seekInPlace());
        assertTrue(opened.watchUrl().toString().endsWith("/video/" + VIDEO + "/?p=2&t=1120"));

        service.sample(opened.generation(), "playing", 1_150, VIDEO, 2);
        service.sample(opened.generation(), "paused", 1_160, VIDEO, 2);
        flush();
        assertEquals(1_160, library.course(VIDEO).lesson(VIDEO + ":2").seconds());

        service.reviewEvidence(getProject(), VIDEO, VIDEO + ":2", 35);
        var evidence = host.requests.get(1);
        assertTrue("same lesson is sought in place", evidence.seekInPlace());
        assertEquals(35, evidence.seconds());
        service.sample(evidence.generation(), "playing", 40, VIDEO, 2);
        service.sample(evidence.generation(), "paused", 50, VIDEO, 2);
        flush();
        assertEquals("evidence review keeps the resume point", 1_160, library.course(VIDEO).lesson(VIDEO + ":2").seconds());

        service.continueLearning(getProject(), VIDEO, null);
        var resumed = host.requests.get(2);
        assertTrue(resumed.seekInPlace());
        assertEquals(1_160, resumed.seconds());
    }

    public void testEvidenceForAnotherLessonLoadsItsUrlAndOldPageCallbacksAreIgnored() throws Exception {
        service.continueLearning(getProject(), VIDEO, null);
        long oldGeneration = host.requests.get(0).generation();
        service.reviewEvidence(getProject(), VIDEO, VIDEO + ":3", 222);
        var evidence = host.requests.get(1);
        assertFalse(evidence.seekInPlace());
        assertTrue(evidence.watchUrl().toString().endsWith("?p=3&t=222"));
        service.sample(oldGeneration, "paused", 9_999, VIDEO, 2);
        flush();
        assertEquals(1_120, library.course(VIDEO).lesson(VIDEO + ":2").seconds());
        assertEquals(0, library.course(VIDEO).lesson(VIDEO + ":3").seconds());
        assertEquals(VIDEO + ":2", library.course(VIDEO).resumeLessonId());
    }

    public void testSwitchingAndClosingFlushTheLatestValidPosition() throws Exception {
        service.continueLearning(getProject(), VIDEO, null);
        long generation = host.requests.get(0).generation();
        service.sample(generation, "playing", 1_200, VIDEO, 2);
        service.navigate(1);
        flush();
        assertEquals(1_200, library.course(VIDEO).lesson(VIDEO + ":2").seconds());
        assertEquals(VIDEO + ":3", library.course(VIDEO).resumeLessonId());
        long third = host.requests.get(1).generation();
        service.sample(third, "playing", 75, VIDEO, 3);
        service.close();
        flush();
        assertEquals(75, library.course(VIDEO).lesson(VIDEO + ":3").seconds());
        assertTrue(host.closed);
        assertFalse(service.isOpen());
        service.closed(host);
        assertFalse(service.isOpen());
    }

    public void testTimestampNeedsAFreshReadingAndNotesFlushBeforeRequests() throws Exception {
        service.continueLearning(getProject(), VIDEO, null);
        var request = host.requests.get(0);
        service.requestTimestamp(VIDEO, request.lessonId());
        assertEquals("暂时读不到播放时间，未插入时间点。请先播放视频。", host.messages.get(0));
        assertTrue(host.inserted.isEmpty());
        service.sample(request.generation(), "playing", 3_725, VIDEO, 2);
        service.requestTimestamp(VIDEO, request.lessonId());
        assertEquals("[1:02:05] ", host.inserted.get(0));

        var flushed = service.flushNotes();
        assertTrue(host.flushTokens.size() == 1);
        service.notesEdited(VIDEO, request.lessonId(), "最新笔记", 3);
        service.notesFlushed(host.flushTokens.get(0));
        assertTrue(flushed.isDone());
        library.flush().get(5, TimeUnit.SECONDS);
        assertEquals("最新笔记", library.cachedContent(VIDEO, request.lessonId()).notes());
        library.flush().get(5, TimeUnit.SECONDS);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals(Long.valueOf(3), host.savedRevisions.get(0));
    }

    public void testAutoplayToTheNextPartFollowsTheCourse() throws Exception {
        service.continueLearning(getProject(), VIDEO, null);
        long generation = host.requests.get(0).generation();
        service.sample(generation, "playing", 1_300, VIDEO, 2);
        service.sample(generation, "playing", 3, VIDEO, 3);
        flush();
        assertEquals(1_300, library.course(VIDEO).lesson(VIDEO + ":2").seconds());
        assertEquals(VIDEO + ":3", service.state().lessonId());
        assertEquals(VIDEO + ":3", library.course(VIDEO).resumeLessonId());
    }

    public void testCoursesSharingAVideoKeepSeparateResumeAndNotesTargets() throws Exception {
        String lesson = VIDEO + ":2";
        Course review = new Course("review", "Servlet 复习");
        review.lessons.add(new Lesson(VIDEO, 2, 2, "P2"));
        library.importCourse(review);
        library.recordResume(review.id, lesson, 40);
        service.continueLearning(getProject(), VIDEO, lesson);
        long first = host.requests.get(0).generation();
        service.sample(first, "playing", 1180, VIDEO, 2);

        service.continueLearning(getProject(), review.id, lesson);
        var second = host.requests.get(1);
        assertEquals(review.id, service.state().courseId());
        assertEquals(40, second.seconds());
        assertTrue(second.seekInPlace());
        assertTrue(first != second.generation());
        service.sample(second.generation(), "playing", 50, VIDEO, 2);
        service.sample(first, "paused", 1190, VIDEO, 2);
        service.requestTimestamp(review.id, lesson);
        assertEquals(List.of("[00:50] "), host.inserted);
        service.close();
        flush();
        assertEquals(1180, library.course(VIDEO).lesson(lesson).seconds());
        assertEquals(50, library.course(review.id).lesson(lesson).seconds());
    }

    public void testJcefOpenFailureFallsBackOnceAndRetainsTheLesson() {
        List<CoursePlayerService.Engine> attempted = new ArrayList<>();
        FakeHost jcef = new FakeHost() {
            @Override public void open(OpenRequest request) {
                service.failed(this, new IllegalStateException("JCEF creation failed"));
            }
        };
        service.setHostFactoryForTests(engine -> {
            attempted.add(engine);
            return switch (engine) {
                case WEBVIEW2 -> null;
                case JCEF -> jcef;
                case EXTERNAL -> host;
            };
        });
        service.continueLearning(getProject(), VIDEO, null);
        assertEquals(List.of(CoursePlayerService.Engine.WEBVIEW2, CoursePlayerService.Engine.JCEF,
                CoursePlayerService.Engine.EXTERNAL), attempted);
        assertTrue(jcef.closed);
        assertEquals(1, host.requests.size());
        assertEquals(1120, host.requests.get(0).seconds());
        service.failed(host, new IllegalStateException("external launch failed"));
        assertEquals(3, attempted.size());
        assertFalse(service.isOpen());
    }

    public void testRemovingTheCourseClosesThePlayer() throws Exception {
        service.continueLearning(getProject(), VIDEO, null);
        library.remove(VIDEO);
        assertTrue(host.closed);
        assertFalse(service.isOpen());
    }

    private void flush() throws Exception {
        library.flush().get(5, TimeUnit.SECONDS);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    }

    static class FakeHost implements CoursePlayerHost {
        final List<OpenRequest> requests = new ArrayList<>();
        final List<String> messages = new ArrayList<>();
        final List<String> inserted = new ArrayList<>();
        final List<Long> flushTokens = new ArrayList<>();
        final List<Long> savedRevisions = new ArrayList<>();
        final List<Command> commands = new ArrayList<>();
        boolean closed;

        @Override public String name() { return "测试播放器"; }
        @Override public boolean supportsMediaControl() { return true; }
        @Override public boolean supportsNotes() { return true; }
        @Override public void open(OpenRequest request) { requests.add(request); }
        @Override public void command(Command command) { commands.add(command); }
        @Override public void seekTo(int seconds) {}
        @Override public void toggleVisible() {}
        @Override public void toggleNotes() {}
        @Override public void ideActivation(boolean active) {}
        @Override public void showLessonContent(LessonContent.Snapshot snapshot) {}
        @Override public void notesSaved(String courseId, String lessonId, long editRevision, String failure) {
            if (failure == null) savedRevisions.add(editRevision);
        }
        @Override public void insertIntoNotes(String courseId, String lessonId, String text) { inserted.add(text); }
        @Override public void notesMessage(String courseId, String lessonId, String message) { messages.add(message); }
        @Override public void flushNotes(long token) { flushTokens.add(token); }
        @Override public void close() { closed = true; }
    }
}
