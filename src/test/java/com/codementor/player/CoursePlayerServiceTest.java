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
        media = new LocalMediaServer();
        service.setMediaServerForTests(media);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            Disposer.dispose(service);
            media.dispose();
            io.shutdown();
            io.awaitTermination(5, TimeUnit.SECONDS);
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

    // ---------------------------------------------------------------- local videos off the EDT

    private final List<Runnable> pending = new ArrayList<>();
    private LocalMediaServer media;

    private String localCourse(Path... videos) {
        Course course = new Course(com.codementor.course.CourseIds.localCourseId("test:" + root), "本地课");
        int index = 0;
        for (Path video : videos) {
            course.lessons.add(Lesson.local(com.codementor.course.CourseIds.localVideoId(video.toString()), 1,
                    "第" + (++index) + "集", video.toString(), ""));
        }
        return library.importCourse(course).id();
    }

    private void runBackground() {
        while (!pending.isEmpty()) {
            List<Runnable> batch = List.copyOf(pending);
            pending.clear();
            batch.forEach(Runnable::run);
        }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    }

    public void testLocalVideoIsPreparedOffTheEdtAndOnlyTheLatestRequestOpens() throws Exception {
        service.setBackgroundExecutorForTests(pending::add);
        Path first = Files.write(root.resolve("01 入门.mp4"), new byte[]{1, 2, 3});
        Path second = Files.write(root.resolve("02 数组.mp4"), new byte[]{4, 5, 6});
        Files.writeString(root.resolve("02 数组.srt"), "1\n00:00:01,000 --> 00:00:02,000\n字幕\n");
        String courseId = localCourse(first, second);
        var lessons = library.course(courseId).lessons();

        service.continueLearning(getProject(), courseId, lessons.get(0).id());
        assertEquals("file checks wait for the background thread", 1, pending.size());
        assertTrue(host.requests.isEmpty());
        assertEquals("正在打开本地视频…", service.state().message());

        // A second click before the first preparation finishes wins; the first result is dropped.
        service.continueLearning(getProject(), courseId, lessons.get(1).id());
        runBackground();
        assertEquals(1, host.requests.size());
        var opened = host.requests.get(0);
        assertEquals(lessons.get(1).id(), opened.lessonId());
        assertTrue(opened.local());
        assertTrue(opened.watchUrl().toString().startsWith("http://127.0.0.1:"));
        assertTrue(service.isOpen());

        // Seeking within the loaded local lesson reuses the page and needs no disk access.
        service.reviewEvidence(getProject(), courseId, lessons.get(1).id(), 30);
        assertTrue(pending.isEmpty());
        assertTrue(host.requests.get(1).seekInPlace());
        assertEquals(opened.watchUrl(), host.requests.get(1).watchUrl());
    }

    public void testMissingLocalFileKeepsTrackingTheLessonThatIsPlaying() throws Exception {
        service.setBackgroundExecutorForTests(pending::add);
        service.continueLearning(getProject(), VIDEO, null);
        long generation = host.requests.get(0).generation();
        service.sample(generation, "playing", 1_200, VIDEO, 2);

        String courseId = localCourse(root.resolve("已删除.mp4"));
        service.continueLearning(getProject(), courseId, null);
        runBackground();
        assertEquals("the playing lesson stays loaded", 1, host.requests.size());
        assertTrue(service.state().message(), service.state().message().contains("找不到本地视频文件"));
        assertEquals(VIDEO + ":2", service.state().lessonId());

        // The page that is still playing keeps saving progress.
        service.sample(generation, "paused", 1_250, VIDEO, 2);
        flush();
        assertEquals(1_250, library.course(VIDEO).lesson(VIDEO + ":2").seconds());
    }

    public void testClosingWhileALocalVideoIsPreparingOpensNothing() throws Exception {
        service.setBackgroundExecutorForTests(pending::add);
        Path video = Files.write(root.resolve("03.mp4"), new byte[]{7});
        String courseId = localCourse(video);
        service.continueLearning(getProject(), courseId, null);
        service.close();
        runBackground();
        assertTrue(host.requests.isEmpty());
        assertFalse(service.isOpen());
    }

    public void testNotesHandedOverFromAnotherThreadAreSavedWithoutTheEdt() throws Exception {
        service.continueLearning(getProject(), VIDEO, null);
        String lessonId = host.requests.get(0).lessonId();
        library.content(VIDEO, lessonId).get(5, TimeUnit.SECONDS);
        // The SWT thread hands notes over while the EDT is busy (for example shutting the IDE down).
        Thread swt = new Thread(() -> service.notesEdited(VIDEO, lessonId, "退出前最后一句", 7), "fake SWT");
        swt.start();
        swt.join(5_000);
        library.flush().get(5, TimeUnit.SECONDS);
        assertEquals("accepted and written without running any EDT event", "退出前最后一句",
                Files.readString(root.resolve(com.codementor.course.CourseIds.courseKey(VIDEO))
                        .resolve(com.codementor.course.CourseIds.lessonKey(lessonId)).resolve("notes.md")));
        assertTrue(host.savedRevisions.isEmpty());
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals("the saved confirmation still arrives on the EDT", List.of(7L), host.savedRevisions);
    }

    public void testAMissingLocalFileDuringPlaybackIsExplainedAndKeepsTheReachedPosition() throws Exception {
        service.setBackgroundExecutorForTests(pending::add);
        Path video = Files.write(root.resolve("04 事务.mp4"), new byte[]{9});
        String courseId = localCourse(video);
        String lessonId = library.course(courseId).lessons().get(0).id();
        service.continueLearning(getProject(), courseId, lessonId);
        runBackground();
        var opened = host.requests.get(0);
        service.sample(opened.generation(), "playing", 95, opened.video(), 1);

        service.mediaProblem(opened.generation() - 1, "missing");
        assertEquals("a report from an older page is ignored", "", service.state().message());

        service.mediaProblem(opened.generation(), "missing");
        assertTrue(service.state().message(), service.state().message().contains("找不到本地视频文件"));
        assertTrue(service.state().message().endsWith("04 事务.mp4"));
        flush();
        assertEquals(95, library.course(courseId).lesson(lessonId).seconds());

        service.mediaProblem(opened.generation(), "unsupported");
        assertTrue(service.state().message().contains("系统播放器"));
    }

    public void testMediaProblemsAreIgnoredForBilibiliPages() throws Exception {
        service.continueLearning(getProject(), VIDEO, null);
        service.mediaProblem(host.requests.get(0).generation(), "missing");
        assertEquals("", service.state().message());
    }

    public void testClosingClearsSessionMessagesButKeepsTheOnesThatExplainTheClose() throws Exception {
        service.reviewEvidence(getProject(), VIDEO, VIDEO + ":2", 35);
        assertEquals("正在回看课程依据，不改变续学位置。", service.state().message());
        service.close();
        assertFalse(service.state().open());
        assertEquals("nothing is being reviewed after closing", "", service.state().message());

        service.reviewEvidence(getProject(), VIDEO, VIDEO + ":2", 35);
        service.closed(host);
        assertEquals("closing the window clears it too", "", service.state().message());

        // A pending local preparation dropped by closing must not leave "正在打开本地视频…" behind.
        service.setBackgroundExecutorForTests(pending::add);
        String courseId = localCourse(Files.write(root.resolve("05.mp4"), new byte[]{1}));
        service.continueLearning(getProject(), courseId, null);
        assertEquals("正在打开本地视频…", service.state().message());
        service.close();
        runBackground();
        assertEquals("", service.state().message());

        // The reason for an automatic close stays.
        service.continueLearning(getProject(), VIDEO, null);
        library.remove(VIDEO);
        assertEquals("课程已被移除，播放器已关闭。", service.state().message());
    }

    public void testTheExternalBrowserHintSurvivesItsImmediateClose() throws Exception {
        service.setBackgroundExecutorForTests(pending::add);
        service.setHostFactoryForTests(engine -> new ExternalBrowserHost(service));
        String courseId = localCourse(Files.write(root.resolve("06.mp4"), new byte[]{1}));
        service.continueLearning(getProject(), courseId, null);
        // Prepare the local files, then let the host open and close (its system-player task stays queued).
        List<Runnable> prepare = List.copyOf(pending);
        pending.clear();
        prepare.forEach(Runnable::run);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertFalse(service.state().open());
        assertTrue(service.state().message(), service.state().message().contains("进度请用「记时间点」保存"));
        pending.clear();
    }

    public void testATypedResumePositionMovesThePlayingLessonAndIsNotOverwritten() throws Exception {
        service.continueLearning(getProject(), VIDEO, null);
        var opened = host.requests.get(0);
        service.sample(opened.generation(), "playing", 1_500, VIDEO, 2);

        // "记时间点": the panel saves 10:00, then asks the player to follow.
        library.recordResume(VIDEO, VIDEO + ":2", 600);
        assertTrue(service.seekPlayingLesson(VIDEO, VIDEO + ":2", 600));
        assertEquals(List.of(600), host.seeks);
        service.close();
        flush();
        assertEquals("closing must not write back the old playing position", 600,
                library.course(VIDEO).lesson(VIDEO + ":2").seconds());

        // Not playing that lesson in resume mode: nothing moves.
        service.continueLearning(getProject(), VIDEO, null);
        assertFalse(service.seekPlayingLesson(VIDEO, VIDEO + ":1", 30));
        service.reviewEvidence(getProject(), VIDEO, VIDEO + ":2", 35);
        assertFalse("evidence review is left alone", service.seekPlayingLesson(VIDEO, VIDEO + ":2", 30));
        assertEquals(List.of(600), host.seeks);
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
        final List<Integer> seeks = new ArrayList<>();
        boolean closed;

        @Override public String name() { return "测试播放器"; }
        @Override public boolean supportsMediaControl() { return true; }
        @Override public boolean supportsNotes() { return true; }
        @Override public void open(OpenRequest request) { requests.add(request); }
        @Override public void command(Command command) { commands.add(command); }
        @Override public void seekTo(int seconds) { seeks.add(seconds); }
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
