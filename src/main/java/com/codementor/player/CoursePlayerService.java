package com.codementor.player;

import com.codementor.context.ProjectFilePath;
import com.codementor.course.BilibiliCourseSource;
import com.codementor.course.CourseData.CourseView;
import com.codementor.course.CourseData.LessonView;
import com.codementor.course.CourseLibraryCore;
import com.codementor.course.LessonContent;
import com.codementor.course.LocalCourseSource;
import com.codementor.course.SharedCourseLibrary;
import com.codementor.lang.SourceLanguage;
import com.codementor.lang.SourceLanguages;
import com.codementor.privacy.OutboundRequestGuard;
import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationActivationListener;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.wm.IdeFocusManager;
import com.intellij.openapi.wm.IdeFrame;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.ui.JBColor;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.Color;
import java.awt.Desktop;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * The one live playback session for the whole IDE. All projects share it and subscribe to its state;
 * no project owns it. Closing a project does not stop playback; closing the player flushes progress and
 * notes and releases its native resources.
 *
 * <p>Threading: every method runs on the EDT. Hosts report back through {@link CoursePlayerHost.Callbacks}
 * on the EDT. Nothing here blocks on the SWT thread or calls {@code Browser.evaluate}.
 */
@Service(Service.Level.APP)
public final class CoursePlayerService implements Disposable, CoursePlayerHost.Callbacks {
    enum Engine { WEBVIEW2, JCEF, EXTERNAL }
    private static final List<Engine> HOST_ORDER = List.of(Engine.WEBVIEW2, Engine.JCEF, Engine.EXTERNAL);
    private static final Logger LOG = Logger.getInstance(CoursePlayerService.class);
    private static final int MAX_CODE_CHARS = 8_000;

    public record State(String courseId, String lessonId, String lessonTitle, PlaybackTracker.Mode mode,
                        boolean open, String host, String message) {
        static final State CLOSED = new State("", "", "", PlaybackTracker.Mode.RESUME, false, "", "");
    }

    public interface Listener {
        void playerChanged(State state);
    }

    private final PlaybackTracker tracker = new PlaybackTracker();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Map<Long, CompletableFuture<Void>> flushWaiters = new HashMap<>();
    private final String bridgeName = "__codementor_" + randomToken();
    private final CourseLibraryCore library;
    private final CourseLibraryCore.Listener libraryListener;
    private CoursePlayerHost host;
    private int nextHostIndex;
    private CourseView course;
    private PlayerPreferences.Snapshot preferences;
    private CoursePlayerHost.OpenRequest lastRequest;
    private @Nullable Path activeLocalFile;
    private String message = "";
    private long flushTokens;
    private WeakReference<Project> lastProject = new WeakReference<>(null);
    private WeakReference<Editor> lastEditor = new WeakReference<>(null);
    private HostFactory hostFactory = this::createHost;
    /** Bumped by every play and close (EDT), so a slow local preparation can never open a stale lesson. */
    private long playRequests;
    private java.util.concurrent.Executor background = AppExecutorUtil.getAppExecutorService();
    private java.util.function.Supplier<LocalMediaServer> mediaServer = LocalMediaServer::getInstance;

    interface HostFactory {
        @Nullable CoursePlayerHost create(Engine engine);
    }

    public CoursePlayerService() {
        this(SharedCourseLibrary.getInstance(), true);
    }

    CoursePlayerService(CourseLibraryCore library, boolean subscribe) {
        this.library = library;
        libraryListener = new CourseLibraryCore.Listener() {
            @Override public void catalogChanged() { onCatalogChanged(); }

            @Override public void contentChanged(LessonContent.Snapshot snapshot) { onContentChanged(snapshot); }
        };
        library.addListener(libraryListener);
        if (subscribe) {
            ApplicationManager.getApplication().getMessageBus().connect(this).subscribe(ApplicationActivationListener.TOPIC,
                    new ApplicationActivationListener() {
                        @Override public void applicationActivated(@NotNull IdeFrame frame) {
                            rememberFrame(frame);
                            if (host != null) host.ideActivation(true);
                        }

                        @Override public void applicationDeactivated(@NotNull IdeFrame frame) {
                            rememberFrame(frame);
                            if (host != null) host.ideActivation(false);
                        }
                    });
        }
    }

    public static CoursePlayerService getInstance() {
        return ApplicationManager.getApplication().getService(CoursePlayerService.class);
    }

    // ------------------------------------------------------------------ public commands (EDT)

    public void addListener(Listener listener, Disposable parent) {
        listeners.add(listener);
        Disposer.register(parent, () -> listeners.remove(listener));
        listener.playerChanged(state());
    }

    public State state() {
        PlaybackTracker.Target target = tracker.target();
        if (host == null || target == null) return new State("", "", "", PlaybackTracker.Mode.RESUME, false, "", message);
        LessonView lesson = course == null ? null : course.lesson(target.lessonId());
        return new State(target.courseId(), target.lessonId(), lesson == null ? "" : lesson.title(), target.mode(),
                true, host.name(), message);
    }

    public boolean isOpen() { return host != null && tracker.target() != null; }

    public boolean supportsMediaControl() { return host != null && host.supportsMediaControl(); }

    public boolean supportsNotes() { return host != null && host.supportsNotes(); }

    /** Continue Learning: the shared resume point, never a temporary evidence position. */
    public void continueLearning(@Nullable Project origin, String courseId, @Nullable String lessonId) {
        CourseView view = library.course(courseId);
        if (view == null) return;
        LessonView lesson = lessonId == null ? view.resumeLesson() : view.lesson(lessonId);
        if (lesson == null) return;
        play(origin, courseId, lesson.id(), lesson.seconds(), PlaybackTracker.Mode.RESUME);
    }

    /** Evidence review: seek in place when the lesson is loaded; never moves the learner's resume point. */
    public void reviewEvidence(@Nullable Project origin, String courseId, String lessonId, int seconds) {
        play(origin, courseId, lessonId, seconds, PlaybackTracker.Mode.EVIDENCE);
    }

    void play(@Nullable Project origin, String courseId, String lessonId, int seconds, PlaybackTracker.Mode mode) {
        play(origin, courseId, lessonId, seconds, mode, false);
    }

    /**
     * Opens or retargets the player. Bilibili lessons start immediately. Local lessons first check their
     * files and start the loopback server on a background thread, because a course on a removable or
     * network drive can stall disk access for seconds; the EDT only continues with the result if no newer
     * play or close happened meanwhile.
     */
    private void play(@Nullable Project origin, String courseId, String lessonId, int seconds,
                      PlaybackTracker.Mode mode, boolean reload) {
        if (origin != null) rememberProject(origin);
        long request = ++playRequests;
        CourseView view = library.course(courseId);
        LessonView lesson = view == null ? null : view.lesson(lessonId);
        if (lesson == null) {
            setMessage("这一集已从课程库移除。");
            return;
        }
        if (!lesson.isLocal() || !reload && reusesLoadedLocalLesson(lesson)) {
            start(courseId, lessonId, seconds, mode, reload, null);
            return;
        }
        String videoPath = lesson.localPath();
        String subtitlePath = lesson.subtitlePath();
        setMessage("正在打开本地视频…");
        background.execute(() -> {
            LocalMedia media = null;
            String failure = null;
            try {
                media = prepareLocal(videoPath, subtitlePath);
            } catch (IOException | RuntimeException error) {
                failure = localFailure(error, videoPath);
            }
            LocalMedia prepared = media;
            String problem = failure;
            edt(() -> {
                // A newer play, a close, or the window closing makes this result stale.
                if (request != playRequests) return;
                if (prepared == null) setMessage(problem);
                else start(courseId, lessonId, seconds, mode, reload, prepared);
            });
        });
    }

    /** Files of one local lesson, checked off the EDT. */
    record LocalMedia(Path video, LocalMediaServer.Prepared prepared) {}

    private LocalMedia prepareLocal(String videoPath, @Nullable String subtitlePath) throws IOException {
        Path video = Path.of(videoPath);
        if (!Files.isRegularFile(video)) {
            throw new java.io.FileNotFoundException(video.toString());
        }
        Path subtitle = null;
        if (subtitlePath != null && !subtitlePath.isBlank()) {
            Path explicit = Path.of(subtitlePath);
            if (Files.isRegularFile(explicit)) subtitle = explicit;
        }
        if (subtitle == null) subtitle = LocalCourseSource.findSiblingSubtitle(video);
        return new LocalMedia(video, mediaServer.get().prepare(video, subtitle));
    }

    private static String localFailure(Throwable error, String videoPath) {
        if (error instanceof java.io.FileNotFoundException || error instanceof java.nio.file.InvalidPathException) {
            String name;
            try {
                Path file = Path.of(videoPath).getFileName();
                name = file == null ? videoPath : file.toString();
            } catch (RuntimeException invalid) {
                name = videoPath;
            }
            return "找不到本地视频文件（可能已移动或删除）：" + name;
        }
        return error.getMessage() == null || error.getMessage().isBlank() ? "无法打开本集视频。" : error.getMessage();
    }

    private boolean reusesLoadedLocalLesson(LessonView lesson) {
        PlaybackTracker.Target current = tracker.target();
        return host != null && current != null && current.video().equals(lesson.video())
                && current.part() == lesson.part() && host.supportsMediaControl()
                && lastRequest != null && lastRequest.local() && activeLocalFile != null;
    }

    /** Continues {@link #play} on the EDT; {@code media} is null for Bilibili lessons and for a reused local page. */
    private void start(String courseId, String lessonId, int seconds, PlaybackTracker.Mode mode, boolean reload,
                       @Nullable LocalMedia media) {
        CourseView view = library.course(courseId);
        LessonView lesson = view == null ? null : view.lesson(lessonId);
        if (lesson == null) {
            setMessage("这一集已从课程库移除。");
            return;
        }
        boolean isLocal = lesson.isLocal();
        URI watch = null;
        URI embed = null;
        if (!isLocal) {
            // Validate before touching the tracker, so a bad lesson never stops tracking what is playing.
            try {
                watch = BilibiliCourseSource.watchUrl(lesson.video(), lesson.part(), Math.max(0, seconds));
                embed = BilibiliCourseSource.playerUrl(lesson.video(), lesson.part(), lesson.cid(), Math.max(0, seconds));
            } catch (IllegalArgumentException invalid) {
                setMessage(invalid.getMessage() == null ? "无法打开本集视频。" : invalid.getMessage());
                return;
            }
        } else if (media == null && !reusesLoadedLocalLesson(lesson)) {
            setMessage("无法打开本集视频。");
            return;
        }
        persist(tracker.flush(now()));
        if (preferences == null) preferences = PlayerPreferences.load();
        PlaybackTracker.Target current = tracker.target();
        boolean sameLesson = !reload && host != null && current != null && current.video().equals(lesson.video())
                && current.part() == lesson.part() && host.supportsMediaControl();
        PlaybackTracker.Target target = new PlaybackTracker.Target(courseId, lessonId, lesson.video(), lesson.part(),
                mode, Math.max(0, seconds));
        // Continue Learning on the lesson that is already playing must not jump back to the last save.
        boolean sameCourse = current != null && current.courseId().equals(courseId);
        boolean keepPosition = sameLesson && sameCourse && current.mode() == PlaybackTracker.Mode.RESUME
                && mode == PlaybackTracker.Mode.RESUME && current.lessonId().equals(lessonId);
        long generation;
        if (keepPosition) {
            generation = tracker.generation();
        } else if (sameLesson && sameCourse) {
            tracker.retarget(target);
            generation = tracker.generation();
        } else {
            generation = tracker.begin(target, now());
        }
        course = view;
        int index = view.indexOf(lessonId);
        Path localVideoFile = null;
        if (isLocal) {
            if (media == null) {
                watch = lastRequest.watchUrl();
                localVideoFile = activeLocalFile;
            } else {
                try {
                    watch = mediaServer.get().register(media.prepared(), bridgeName, generation,
                            lesson.video(), lesson.part(), Math.max(0, seconds));
                } catch (IOException | IllegalArgumentException unavailable) {
                    if (!sameLesson) tracker.end();
                    setMessage(unavailable.getMessage() == null ? "无法打开本集视频。" : unavailable.getMessage());
                    return;
                }
                localVideoFile = media.video();
            }
            embed = watch;
        }
        activeLocalFile = localVideoFile;
        if (host == null) {
            nextHostIndex = 0;
            host = nextAvailableHost();
        }
        CoursePlayerHost active = host;
        if (active == null) {
            tracker.end();
            activeLocalFile = null;
            setMessage("没有可用的课程播放器。");
            return;
        }
        lastRequest = new CoursePlayerHost.OpenRequest(generation, courseId, lessonId, view.title(), lesson.title(),
                lesson.video(), lesson.part(), lesson.cid(), keepPosition ? -1 : Math.max(0, seconds), watch, embed,
                index > 0, index >= 0 && index + 1 < view.lessons().size(), sameLesson, preferences, theme(), isLocal);
        message = mode == PlaybackTracker.Mode.EVIDENCE ? "正在回看课程依据，不改变续学位置。" : "";
        if (!active.supportsMediaControl()) message = "已在" + active.name() + "打开本集；进度请用「记时间点」保存。";
        openHost(active, lastRequest);
        if (host == null) return;
        if (mode == PlaybackTracker.Mode.RESUME && !keepPosition) {
            try {
                library.recordResume(courseId, lessonId, Math.max(0, seconds));
            } catch (IllegalStateException removed) {
                LOG.debug(removed);
            }
        }
        if (host.supportsNotes()) loadNotes(courseId, lessonId);
        fire();
    }

    /**
     * After the learner typed a resume position for the lesson that is playing in resume mode, move the
     * player there. Otherwise its own progress saves would overwrite the typed position within seconds.
     * Returns false (and does nothing) when that lesson is not playing in resume mode with media control.
     */
    public boolean seekPlayingLesson(String courseId, String lessonId, int seconds) {
        PlaybackTracker.Target target = tracker.target();
        if (host == null || target == null || seconds < 0 || !host.supportsMediaControl()
                || target.mode() != PlaybackTracker.Mode.RESUME
                || !target.courseId().equals(courseId) || !target.lessonId().equals(lessonId)) {
            return false;
        }
        tracker.movedTo(seconds, now());
        host.seekTo(seconds);
        return true;
    }

    public void togglePlay() { command(CoursePlayerHost.Command.TOGGLE_PLAY); }

    public void seekBy(int seconds) {
        command(seconds < 0 ? CoursePlayerHost.Command.SEEK_BACK : CoursePlayerHost.Command.SEEK_FORWARD);
    }

    private void command(CoursePlayerHost.Command command) {
        if (host == null) {
            setMessage("课程播放器尚未打开。");
        } else if (!host.supportsMediaControl()) {
            setMessage("当前播放方式不支持快捷键控制，请在播放器中操作。");
        } else {
            host.command(command);
        }
    }

    public void toggleNotes() {
        if (host != null && host.supportsNotes()) host.toggleNotes();
        else setMessage("在跟课助手的「笔记」页编辑本集笔记。");
    }

    public void toggleVisible() {
        if (host != null) host.toggleVisible();
        else setMessage("课程播放器尚未打开。");
    }

    /** Saves progress now and detaches the host; the host then flushes notes and releases native resources. */
    public void close() {
        playRequests++;
        // Messages describe the session ("正在回看…", "正在打开本地视频…"); none of them is true once it is closed.
        message = "";
        if (host == null) {
            fire();
            return;
        }
        persist(tracker.flush(now()));
        tracker.end();
        CoursePlayerHost closing = host;
        host = null;
        lastRequest = null;
        activeLocalFile = null;
        closing.close();
        flushWaiters.values().forEach(future -> future.complete(null));
        flushWaiters.clear();
        fire();
    }

    /** Reloads the current local video in place (keeping position) after a subtitle file is updated. */
    public void reloadLocalIfPlaying(String courseId, String lessonId) {
        PlaybackTracker.Target target = tracker.target();
        if (host == null || target == null || lastRequest == null || !lastRequest.local()) return;
        if (!target.courseId().equals(courseId) || !target.lessonId().equals(lessonId)) return;
        int currentSec = Math.max(0, tracker.latestSeconds() >= 0 ? tracker.latestSeconds() : target.startSeconds());
        // The current page keeps reporting progress until the reloaded one replaces it.
        play(null, courseId, lessonId, currentSec, target.mode(), true);
    }

    /**
     * Completes on the EDT after the floating notes pane has handed over any text typed since the last
     * autosave, so a tutor request built afterwards sees the latest accepted notes.
     */
    public CompletableFuture<Void> flushNotes() {
        if (host == null || !host.supportsNotes()) return CompletableFuture.completedFuture(null);
        long token = ++flushTokens;
        CompletableFuture<Void> done = new CompletableFuture<>();
        flushWaiters.put(token, done);
        host.flushNotes(token);
        AppExecutorUtil.getAppScheduledExecutorService().schedule(() -> edt(() -> notesFlushed(token)),
                1_500, TimeUnit.MILLISECONDS);
        return done;
    }

    /** Called by editor actions so selected-code capture follows the project the learner is working in. */
    public void rememberEditor(@Nullable Project project, @Nullable Editor editor) {
        if (project == null || project.isDisposed()) return;
        lastProject = new WeakReference<>(project);
        if (editor != null) lastEditor = new WeakReference<>(editor);
    }

    // ------------------------------------------------------------------ host callbacks (EDT)

    @Override
    public void sample(long generation, String kind, double seconds, String video, int part) {
        sample(generation, kind, seconds, -1, video, part);
    }

    @Override
    public void sample(long generation, String kind, double seconds, double duration, String video, int part) {
        PlaybackTracker.Result result = tracker.accept(generation, kind, seconds, duration, video, part, now());
        switch (result.outcome()) {
            case ACCEPTED -> {
                persist(result.persist());
                markWatched(result.completed());
            }
            case OTHER_PART -> followPart(result.part());
            default -> { }
        }
    }

    /** Bilibili moved to another part of the same video (autoplay). Follow it if the course lists that part. */
    private void followPart(int part) {
        PlaybackTracker.Target target = tracker.target();
        if (target == null || course == null) return;
        persist(tracker.flush(now()));
        LessonView next = course.lessons().stream()
                .filter(item -> item.video().equals(target.video()) && item.part() == part).findFirst().orElse(null);
        if (next == null) {
            tracker.retarget(new PlaybackTracker.Target(target.courseId(), "", target.video(), part, PlaybackTracker.Mode.EVIDENCE, 0));
            setMessage("页面切换到了课程目录之外的分 P，暂不记录进度。");
            return;
        }
        tracker.retarget(new PlaybackTracker.Target(target.courseId(), next.id(), next.video(), next.part(), target.mode(), 0));
        if (target.mode() == PlaybackTracker.Mode.RESUME) {
            try {
                library.recordResume(target.courseId(), next.id(), 0);
            } catch (IllegalStateException removed) {
                LOG.debug(removed);
            }
        }
        if (lastRequest != null && host != null) {
            int index = course.indexOf(next.id());
            lastRequest = new CoursePlayerHost.OpenRequest(tracker.generation(), target.courseId(), next.id(), course.title(),
                    next.title(), next.video(), next.part(), next.cid(), -1, lastRequest.watchUrl(), lastRequest.embedUrl(),
                    index > 0, index + 1 < course.lessons().size(), true, preferences, lastRequest.theme());
            host.open(lastRequest);
            if (host.supportsNotes()) loadNotes(target.courseId(), next.id());
        }
        fire();
    }

    @Override
    public void mediaProblem(long generation, String kind) {
        PlaybackTracker.Target target = tracker.target();
        if (target == null || generation != tracker.generation() || activeLocalFile == null) return;
        // Keep the position reached before the file went away.
        persist(tracker.flush(now()));
        Path name = activeLocalFile.getFileName();
        String file = name == null ? activeLocalFile.toString() : name.toString();
        setMessage(switch (kind) {
            case "missing" -> "找不到本地视频文件（可能已移动、删除或磁盘已断开）：" + file;
            case "unreadable" -> "没有权限读取本地视频文件：" + file;
            default -> "内置播放器不支持这个视频的格式或编码，可在播放器「更多」中用系统播放器打开：" + file;
        });
    }

    @Override
    public void cleanState(long generation, String state) {
        if (generation != tracker.generation()) return;
        if ("clean-unavailable".equals(state)) setMessage("未识别到播放器区域，已保留完整页面。");
    }

    @Override
    public void navigate(int delta) {
        PlaybackTracker.Target target = tracker.target();
        if (target == null || course == null) return;
        course = library.course(target.courseId());
        if (course == null) return;
        int index = course.indexOf(target.lessonId()) + delta;
        if (index < 0 || index >= course.lessons().size()) return;
        LessonView lesson = course.lessons().get(index);
        play(null, course.id(), lesson.id(), lesson.seconds(), PlaybackTracker.Mode.RESUME);
    }

    @Override
    public void openInBrowser() {
        PlaybackTracker.Target target = tracker.target();
        if (target == null) return;
        if (activeLocalFile != null) {
            openLocalPath(activeLocalFile, "无法使用系统默认播放器打开本地视频。");
            return;
        }
        int seconds = Math.max(tracker.latestSeconds(), target.startSeconds());
        BrowserUtil.browse(BilibiliCourseSource.watchUrl(target.video(), target.part(), Math.max(0, seconds)));
    }

    @Override
    public void openLocalFolder() {
        if (activeLocalFile == null) return;
        Path parent = activeLocalFile.getParent();
        if (parent != null) openLocalPath(parent, "无法打开本地视频所在文件夹。");
    }

    /** {@code Desktop.open} and the existence check can block on slow drives; neither runs on the EDT. */
    private void openLocalPath(Path path, String failureMessage) {
        background.execute(() -> {
            String problem = null;
            try {
                if (!Files.exists(path)) {
                    problem = "目标文件或文件夹不存在。";
                } else if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                    Desktop.getDesktop().open(path.toFile());
                } else {
                    BrowserUtil.browse(path.toUri());
                }
            } catch (IOException | RuntimeException error) {
                LOG.warn("Unable to open local path " + path, error);
                problem = failureMessage;
            }
            String shown = problem;
            if (shown != null) edt(() -> setMessage(shown));
        });
    }

    @Override
    public void preferencesChanged(PlayerPreferences.Snapshot updated) {
        preferences = updated;
        PlayerPreferences.save(updated);
    }

    @Override
    public void closed(CoursePlayerHost source) {
        if (source != host) return;
        playRequests++;
        // The external browser closes right after opening; its hint about saving progress must stay visible.
        if (!(source instanceof ExternalBrowserHost)) message = "";
        persist(tracker.flush(now()));
        tracker.end();
        host = null;
        lastRequest = null;
        activeLocalFile = null;
        flushWaiters.values().forEach(future -> future.complete(null));
        flushWaiters.clear();
        fire();
    }

    @Override
    public void failed(CoursePlayerHost source, Throwable error) {
        if (source != host) return;
        LOG.warn("Course player failed; switching to a fallback", error);
        host = null;
        source.close();
        CoursePlayerHost.OpenRequest replay = lastRequest;
        if (replay == null) {
            tracker.end();
            activeLocalFile = null;
            fire();
            return;
        }
        host = nextAvailableHost();
        if (host == null) {
            tracker.end();
            lastRequest = null;
            activeLocalFile = null;
            setMessage("课程视频打开失败，请稍后重试。");
            return;
        }
        message = source.name() + "无法打开视频，已改用" + host.name() + "。";
        lastRequest = new CoursePlayerHost.OpenRequest(replay.generation(), replay.courseId(), replay.lessonId(),
                replay.courseTitle(), replay.lessonTitle(), replay.video(), replay.part(), replay.cid(),
                Math.max(0, replay.seconds()), replay.watchUrl(), replay.embedUrl(), replay.hasPrevious(), replay.hasNext(),
                false, replay.preferences(), replay.theme(), replay.local());
        openHost(host, lastRequest);
        fire();
    }

    /** Any thread: touches only the thread-safe library and reports back through {@link #edt}. */
    @Override
    public void notesEdited(String courseId, String lessonId, String text, long editRevision) {
        library.updateNotes(courseId, lessonId, text).whenComplete((accepted, error) -> {
            if (error != null) {
                edt(() -> notesSavedLater(courseId, lessonId, editRevision, failure(error)));
                return;
            }
            accepted.durable().whenComplete((snapshot, writeError) ->
                    edt(() -> notesSavedLater(courseId, lessonId, editRevision, writeError == null ? null : failure(writeError))));
        });
    }

    private void notesSavedLater(String courseId, String lessonId, long revision, String failure) {
        if (host != null && host.supportsNotes()) host.notesSaved(courseId, lessonId, revision, failure);
    }

    private static String failure(Throwable error) {
        Throwable cause = error instanceof java.util.concurrent.CompletionException && error.getCause() != null
                ? error.getCause() : error;
        return cause instanceof IllegalArgumentException || cause instanceof IllegalStateException
                ? cause.getMessage() : "笔记未能写入磁盘，请稍后重试。";
    }

    @Override
    public void notesFlushed(long token) {
        CompletableFuture<Void> waiter = flushWaiters.remove(token);
        if (waiter != null) waiter.complete(null);
    }

    @Override
    public void requestTimestamp(String courseId, String lessonId) {
        PlaybackTracker.Target target = tracker.target();
        if (host == null) return;
        if (target == null || !target.courseId().equals(courseId) || !target.lessonId().equals(lessonId)) {
            host.notesMessage(courseId, lessonId, "播放器当前不在这一集，未插入时间点。");
            return;
        }
        int seconds = tracker.currentSeconds(now());
        if (seconds < 0) {
            host.notesMessage(courseId, lessonId, "暂时读不到播放时间，未插入时间点。请先播放视频。");
            return;
        }
        host.insertIntoNotes(courseId, lessonId, Timestamps.format(seconds) + " ");
        if (preferences != null && preferences.pauseWhileNotes() && host.supportsMediaControl()) {
            host.command(CoursePlayerHost.Command.PAUSE);
        }
    }

    @Override
    public void requestSelectedCode(String courseId, String lessonId) {
        if (host == null) return;
        Project project = lastProject.get();
        Editor editor = lastEditor.get();
        if (project == null || project.isDisposed() || editor == null || editor.isDisposed()
                || editor.getProject() != project) {
            host.notesMessage(courseId, lessonId, "找不到最近使用的 IDEA 编辑器。请先在项目里打开代码并选中。");
            return;
        }
        String code = editor.getSelectionModel().getSelectedText();
        if (code == null || code.isBlank()) {
            host.notesMessage(courseId, lessonId, "最近使用的编辑器中没有选中代码。");
            return;
        }
        if (code.length() > MAX_CODE_CHARS) {
            host.notesMessage(courseId, lessonId, "选中的代码超过 " + MAX_CODE_CHARS + " 字，请缩小选区。");
            return;
        }
        SelectionNote note = ReadAction.compute(() -> selectionNote(project, editor, code));
        if (note.error() != null) {
            host.notesMessage(courseId, lessonId, note.error());
        } else {
            host.insertIntoNotes(courseId, lessonId, note.markdown());
        }
    }

    private static SelectionNote selectionNote(Project project, Editor editor, String code) {
        PsiFile file = PsiDocumentManager.getInstance(project).getPsiFile(editor.getDocument());
        if (file == null) {
            return new SelectionNote("\n" + MarkdownFence.block("", code, ""), null);
        }
        var decision = OutboundRequestGuard.getInstance(project).evaluateFile(ProjectFilePath.resolve(project, file));
        if (!decision.allowed()) return new SelectionNote(null, decision.reason());

        String label = file.getName();
        // Java in IntelliJ IDEA, Python, Go, C and C++ anywhere; other files get a fence without a language, as before.
        SourceLanguage source = SourceLanguages.of(file);
        String function = source == null ? null
                : source.functionAt(file, editor.getDocument(), editor.getSelectionModel().getSelectionStart());
        if (function != null) label += " · " + function + "()";
        String language = source == null ? "" : source.fence();
        return new SelectionNote("\n" + MarkdownFence.block(label, code, language), null);
    }

    private record SelectionNote(String markdown, String error) {
    }

    @Override
    public void openNotesInIde(String courseId, String lessonId, String lessonTitle, String text) {
        Project project = lastProject.get();
        if (project == null || project.isDisposed()) {
            IdeFrame frame = IdeFocusManager.getGlobalInstance().getLastFocusedFrame();
            project = frame == null ? null : frame.getProject();
        }
        if (project == null || project.isDisposed()) {
            if (host != null) host.notesMessage(courseId, lessonId, "没有打开的 IDEA 项目可显示笔记快照。");
            return;
        }
        String title = lessonTitle.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").strip();
        if (title.length() > 60) title = title.substring(0, 60);
        LightVirtualFile file = new LightVirtualFile("课程笔记快照 - " + title + ".md", text);
        file.setWritable(false);
        FileEditorManager.getInstance(project).openFile(file, true);
        if (host != null) {
            host.notesMessage(courseId, lessonId, "已在 IDEA 打开只读快照（" + project.getName() + "）；修改请继续在这里编辑。");
        }
    }

    @Override
    public void seekNotesTimestamp(String courseId, String lessonId, int seconds) {
        PlaybackTracker.Target target = tracker.target();
        if (host != null && target != null && target.courseId().equals(courseId) && target.lessonId().equals(lessonId)) {
            host.seekTo(seconds);
        } else {
            reviewEvidence(null, courseId, lessonId, seconds);
        }
    }

    @Override
    public void pauseForNotes() {
        if (host != null && preferences != null && preferences.pauseWhileNotes() && host.supportsMediaControl()) {
            host.command(CoursePlayerHost.Command.PAUSE);
        }
    }

    @Override
    public void adoptVersion(String courseId, String lessonId, LessonContent.AlternateView version) {
        library.adoptAlternate(courseId, lessonId, version.kind(), version.origin(), version.text());
    }

    @Override
    public void dismissVersion(String courseId, String lessonId, LessonContent.AlternateView version) {
        library.dismissAlternate(courseId, lessonId, version.kind(), version.origin(), version.text());
    }

    // ------------------------------------------------------------------ internals

    private void loadNotes(String courseId, String lessonId) {
        library.content(courseId, lessonId).whenComplete((snapshot, error) -> edt(() -> {
            PlaybackTracker.Target target = tracker.target();
            if (host == null || target == null || !target.lessonId().equals(lessonId) || !target.courseId().equals(courseId)) return;
            if (error != null) {
                host.notesMessage(courseId, lessonId, "本集笔记读取失败，请稍后重试。");
            } else {
                host.showLessonContent(snapshot);
            }
        }));
    }

    private void onContentChanged(LessonContent.Snapshot snapshot) {
        PlaybackTracker.Target target = tracker.target();
        if (host != null && target != null && target.courseId().equals(snapshot.courseId())
                && target.lessonId().equals(snapshot.lessonId())) {
            host.showLessonContent(snapshot);
        }
    }

    private void onCatalogChanged() {
        PlaybackTracker.Target target = tracker.target();
        if (target == null) return;
        CourseView updated = library.course(target.courseId());
        if (updated == null) {
            close();
            setMessage("课程已被移除，播放器已关闭。");
            return;
        }
        course = updated;
    }

    /** Played through to the end: marked like 「标记已看」, which updates the course progress and the lesson list. */
    private void markWatched(@Nullable PlaybackTracker.Completed completed) {
        if (completed == null) return;
        try {
            library.setWatched(completed.courseId(), completed.lessonId(), true);
        } catch (IllegalStateException removed) {
            LOG.debug(removed);
        }
    }

    private void persist(@Nullable PlaybackTracker.Persist persist) {
        if (persist == null) return;
        try {
            library.recordResume(persist.courseId(), persist.lessonId(), persist.seconds());
        } catch (IllegalStateException removed) {
            LOG.debug(removed);
        }
    }

    private void openHost(CoursePlayerHost player, CoursePlayerHost.OpenRequest request) {
        try {
            player.open(request);
        } catch (RuntimeException | LinkageError error) {
            failed(player, error);
        }
    }

    private @Nullable CoursePlayerHost nextAvailableHost() {
        while (nextHostIndex < HOST_ORDER.size()) {
            Engine engine = HOST_ORDER.get(nextHostIndex++);
            try {
                CoursePlayerHost candidate = hostFactory.create(engine);
                if (candidate != null) return candidate;
            } catch (RuntimeException | LinkageError unavailable) {
                LOG.warn("Cannot create course player " + engine, unavailable);
            }
        }
        return null;
    }

    private @Nullable CoursePlayerHost createHost(Engine engine) {
        return switch (engine) {
            case WEBVIEW2 -> WindowsFloatingPlayer.isSupported() ? new WindowsFloatingPlayer(
                    ApplicationManager.getApplication().getService(WindowsVideoRuntime.class), this, bridgeName) : null;
            case JCEF -> JcefPlayerHost.isSupported() ? new JcefPlayerHost(this) : null;
            case EXTERNAL -> new ExternalBrowserHost(this);
        };
    }

    void setBackgroundExecutorForTests(java.util.concurrent.Executor executor) {
        background = executor;
    }

    void setMediaServerForTests(@Nullable LocalMediaServer server) {
        mediaServer = server == null ? LocalMediaServer::getInstance : () -> server;
    }

    void setHostFactoryForTests(@Nullable HostFactory factory) {
        hostFactory = factory == null ? this::createHost : factory;
    }

    private void rememberFrame(IdeFrame frame) {
        Project project = frame == null ? null : frame.getProject();
        if (project == null || project.isDisposed()) return;
        Editor editor = FileEditorManager.getInstance(project).getSelectedTextEditor();
        rememberEditor(project, editor);
    }

    private void rememberProject(Project project) {
        if (project.isDisposed()) return;
        lastProject = new WeakReference<>(project);
        Editor editor = FileEditorManager.getInstance(project).getSelectedTextEditor();
        if (editor != null) lastEditor = new WeakReference<>(editor);
    }

    private void setMessage(String text) {
        message = text;
        fire();
    }

    private void fire() {
        State state = state();
        listeners.forEach(listener -> listener.playerChanged(state));
    }

    private static CoursePlayerHost.Theme theme() {
        return new CoursePlayerHost.Theme(rgb(UIUtil.getPanelBackground()), rgb(UIUtil.getLabelForeground()),
                rgb(UIUtil.getTextFieldBackground()), rgb(UIUtil.getTextFieldForeground()),
                rgb(JBUI.CurrentTheme.Link.Foreground.ENABLED), rgb(JBColor.GRAY));
    }

    private static int rgb(Color color) {
        return color == null ? 0x808080 : color.getRGB() & 0xFFFFFF;
    }

    private static long now() { return System.currentTimeMillis(); }

    static void edt(Runnable action) {
        ApplicationManager.getApplication().invokeLater(action, ModalityState.any());
    }

    private static String randomToken() {
        String alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
        SecureRandom random = new SecureRandom();
        StringBuilder token = new StringBuilder();
        for (int i = 0; i < 16; i++) token.append(alphabet.charAt(random.nextInt(alphabet.length())));
        return token.toString();
    }

    @Override
    public void dispose() {
        library.removeListener(libraryListener);
        if (host != null) {
            persist(tracker.flush(now()));
            CoursePlayerHost closing = host;
            host = null;
            closing.close();
        }
    }
}
