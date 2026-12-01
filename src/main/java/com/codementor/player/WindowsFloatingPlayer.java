package com.codementor.player;

import com.codementor.course.BilibiliCourseSource;
import com.codementor.course.LessonContent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.SystemInfo;
import org.eclipse.swt.SWT;
import org.eclipse.swt.SWTError;
import org.eclipse.swt.browser.Browser;
import org.eclipse.swt.browser.BrowserFunction;
import org.eclipse.swt.browser.LocationListener;
import org.eclipse.swt.browser.ProgressListener;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.Monitor;
import org.eclipse.swt.widgets.Shell;

import java.awt.GraphicsEnvironment;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Windows x64 player: an independent top-level SWT Shell with {@code Browser(SWT.EDGE)} and a notes
 * pane in a SashForm. It is not embedded in any IDE component, so switching tool-window tabs, hiding the
 * tool window, focusing an editor or closing the project that started playback does not interrupt it.
 *
 * <p>Threading: public methods are called on the EDT and only post to the {@link WindowsVideoRuntime}
 * thread. Every field below the constructor is touched only on that SWT thread. Results go back to the
 * EDT with {@code invokeLater}; nothing waits for the other thread.
 */
final class WindowsFloatingPlayer implements CoursePlayerHost {
    private static final Logger LOG = Logger.getInstance(WindowsFloatingPlayer.class);
    private static final Set<String> KINDS = Set.of("playing", "paused", "clean-on", "clean-off", "clean-unavailable");
    private static final int TRANSLUCENT_ALPHA = 209; // about 82%
    private static final int NARROW_TOOLBAR = 620;
    private static final int MAX_POPUPS = 3;

    private final WindowsVideoRuntime runtime;
    private final Callbacks callbacks;
    private final String bridgeName;
    private volatile boolean closed;

    // ---- SWT thread only ----
    private Display display;
    private Shell shell;
    private Composite toolbar;
    private Label title;
    private Button previous;
    private Button next;
    private Button pin;
    private Button size;
    private Button opacity;
    private Button notesToggle;
    private Button clean;
    private Button external;
    private Button overflow;
    private SashForm sash;
    private Browser browser;
    private BrowserFunction bridge;
    private SwtNotesPane notes;
    private OpenRequest request;
    private long generation;
    private PlayerPreferences.Snapshot preferences;
    private boolean ideActive = true;
    private boolean cleanActive;
    private int lastSampleSeconds = -1;
    private PlayerGeometry.Rect beforeNotes;
    private PlayerGeometry.Rect afterNotes;
    private int videoWidthBeforeNotes;
    private final List<Shell> popups = new ArrayList<>();
    private final Runnable topmostCheck = this::applyTopmost;
    private final Runnable boundsSave = this::saveBounds;
    private final Runnable opacityPoll = this::pollOpacity;

    WindowsFloatingPlayer(WindowsVideoRuntime runtime, Callbacks callbacks, String bridgeName) {
        if (!BilibiliPageScripts.isBridgeName(bridgeName)) throw new IllegalArgumentException("bridge name");
        this.runtime = runtime;
        this.callbacks = callbacks;
        this.bridgeName = bridgeName;
    }

    static boolean isSupported() {
        return !GraphicsEnvironment.isHeadless() && SystemInfo.isWindows
                && "amd64".equalsIgnoreCase(System.getProperty("os.arch"));
    }

    @Override public String name() { return "浮动播放器"; }

    @Override public boolean supportsMediaControl() { return true; }

    @Override public boolean supportsNotes() { return true; }

    // ------------------------------------------------------------------ EDT-facing API

    @Override
    public void open(OpenRequest next) {
        swt(() -> {
            if (shell == null || shell.isDisposed()) create(next);
            apply(next);
        });
    }

    @Override
    public void command(Command command) {
        swt(() -> {
            if (!ready()) return;
            String script = switch (command) {
                case TOGGLE_PLAY -> BilibiliPageScripts.togglePlay();
                case PAUSE -> BilibiliPageScripts.pause();
                case SEEK_BACK -> BilibiliPageScripts.seekBy(-5);
                case SEEK_FORWARD -> BilibiliPageScripts.seekBy(5);
            };
            browser.execute(script);
        });
    }

    @Override
    public void seekTo(int seconds) {
        swt(() -> {
            if (ready() && seconds >= 0) browser.execute(BilibiliPageScripts.seekTo(seconds));
        });
    }

    @Override
    public void toggleVisible() {
        swt(() -> {
            if (!ready()) return;
            if (shell.isVisible()) {
                notes.flushPending();
                shell.setVisible(false);
            } else {
                WindowsWin32.showWithoutActivating(shell);
                applyTopmost();
            }
        });
    }

    @Override
    public void toggleNotes() {
        swt(() -> {
            if (ready()) setNotesOpen(sash.getMaximizedControl() != null);
        });
    }

    @Override
    public void ideActivation(boolean active) {
        swt(() -> {
            ideActive = active;
            if (!ready()) return;
            // Deactivation is debounced and rechecked against the real foreground window.
            if (active) applyTopmost();
            else display.timerExec(300, topmostCheck);
        });
    }

    @Override
    public void showLessonContent(LessonContent.Snapshot snapshot) {
        swt(() -> {
            if (ready()) notes.applyContent(snapshot);
        });
    }

    @Override
    public void notesSaved(String courseId, String lessonId, long editRevision, String failure) {
        swt(() -> {
            if (ready()) notes.saved(courseId, lessonId, editRevision, failure);
        });
    }

    @Override
    public void insertIntoNotes(String courseId, String lessonId, String text) {
        swt(() -> {
            if (!ready()) return;
            if (sash.getMaximizedControl() != null) setNotesOpen(true);
            notes.insert(courseId, lessonId, text);
        });
    }

    @Override
    public void notesMessage(String courseId, String lessonId, String message) {
        swt(() -> {
            if (ready()) notes.message(courseId, lessonId, message);
        });
    }

    @Override
    public void flushNotes(long token) {
        runtime.post(display -> {
            if (ready()) notes.flushPending();
            edt(() -> callbacks.notesFlushed(token));
        }, error -> edt(() -> callbacks.notesFlushed(token)));
    }

    @Override
    public void close() {
        runtime.post(display -> {
            if (shell != null && !shell.isDisposed()) shell.close();
            else finishClose();
        }, error -> finishClose());
    }

    // ------------------------------------------------------------------ SWT thread

    private void swt(Runnable action) {
        if (closed) return;
        runtime.post(display -> {
            this.display = display;
            action.run();
        }, this::fail);
    }

    private void fail(Throwable error) {
        LOG.warn("Floating player error", error);
        if (shell != null && !shell.isDisposed() && browser == null) shell.dispose();
        if (!closed) edt(() -> callbacks.failed(this, error));
    }

    private boolean ready() {
        return shell != null && !shell.isDisposed() && browser != null && !browser.isDisposed();
    }

    private void create(OpenRequest first) {
        preferences = first.preferences();
        shell = new Shell(display, SWT.SHELL_TRIM);
        try {
            shell.setText("CodeMentor 课程播放器");
            GridLayout layout = new GridLayout(1, false);
            layout.marginWidth = 0;
            layout.marginHeight = 0;
            layout.verticalSpacing = 0;
            shell.setLayout(layout);
            buildToolbar();
            sash = new SashForm(shell, SWT.HORIZONTAL | SWT.SMOOTH);
            sash.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
            sash.setSashWidth(5);
            Browser created = new Browser(sash, SWT.EDGE);
            notes = new SwtNotesPane(sash, callbacks, WindowsFloatingPlayer::edt, this::setPauseWhileNotes,
                    preferences.pauseWhileNotes());
            browser = created;
            sash.setWeights(3, 1);
            sash.setMaximizedControl(browser);
            installBrowser();
            installShellListeners();
            applyTheme(first.theme());
            shell.setBounds(toRectangle(restoredBounds()));
            shell.layout(true, true);
            shell.open();
            if (preferences.notesOpen()) setNotesOpen(true);
            applyTopmost();
        } catch (RuntimeException | SWTError | LinkageError error) {
            browser = null;
            if (!shell.isDisposed()) shell.dispose();
            throw error;
        }
    }

    private void buildToolbar() {
        toolbar = new Composite(shell, SWT.NONE);
        toolbar.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        GridLayout layout = new GridLayout(11, false);
        layout.marginWidth = 6;
        layout.marginHeight = 3;
        layout.horizontalSpacing = 3;
        toolbar.setLayout(layout);
        title = new Label(toolbar, SWT.NONE);
        GridData titleData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        titleData.widthHint = 0;
        title.setLayoutData(titleData);
        previous = button("◀", "上一集", SWT.PUSH, () -> edt(() -> callbacks.navigate(-1)));
        next = button("▶", "下一集", SWT.PUSH, () -> edt(() -> callbacks.navigate(1)));
        notesToggle = button("笔记", "显示或隐藏本集笔记", SWT.TOGGLE, () -> setNotesOpen(notesToggle.getSelection()));
        pin = button("置顶", "置顶方式", SWT.PUSH, () -> showMenu(pin, this::fillPinMenu));
        size = button("尺寸", "视频区域尺寸", SWT.PUSH, () -> showMenu(size, this::fillSizeMenu));
        opacity = button("半透明", "失去焦点时半透明", SWT.TOGGLE, () -> setTranslucent(opacity.getSelection()));
        clean = button("简洁", "只显示播放器；关闭后显示完整页面", SWT.TOGGLE, () -> setCleanMode(clean.getSelection()));
        external = button("浏览器", "在系统浏览器打开本集", SWT.PUSH, () -> edt(callbacks::openInBrowser));
        overflow = button("⋯", "更多", SWT.PUSH, () -> showMenu(overflow, this::fillOverflowMenu));
        new Label(toolbar, SWT.NONE).setLayoutData(new GridData(0, 0));
        toolbar.addListener(SWT.Resize, event -> layoutToolbar());
    }

    private Button button(String text, String tooltip, int style, Runnable action) {
        Button button = new Button(toolbar, style | SWT.FLAT);
        button.setText(text);
        button.setToolTipText(tooltip);
        button.setLayoutData(new GridData(SWT.CENTER, SWT.CENTER, false, false));
        button.addListener(SWT.Selection, event -> action.run());
        return button;
    }

    /** Low-frequency commands move into the overflow menu when the window is narrow. */
    private void layoutToolbar() {
        if (toolbar.isDisposed()) return;
        boolean narrow = toolbar.getClientArea().width < NARROW_TOOLBAR;
        for (Button item : new Button[]{pin, size, opacity, clean, external}) {
            ((GridData) item.getLayoutData()).exclude = narrow;
            item.setVisible(!narrow);
        }
        ((GridData) overflow.getLayoutData()).exclude = !narrow;
        overflow.setVisible(narrow);
        toolbar.layout(true);
    }

    private void showMenu(Control anchor, java.util.function.Consumer<Menu> fill) {
        Menu menu = new Menu(shell, SWT.POP_UP);
        fill.accept(menu);
        Rectangle bounds = anchor.getBounds();
        Point location = anchor.getParent().toDisplay(bounds.x, bounds.y + bounds.height);
        menu.setLocation(location);
        menu.setVisible(true);
        menu.addListener(SWT.Hide, event -> display.asyncExec(menu::dispose));
    }

    private void fillPinMenu(Menu menu) {
        for (PlayerPreferences.PinMode mode : PlayerPreferences.PinMode.values()) {
            MenuItem item = new MenuItem(menu, SWT.RADIO);
            item.setText(mode.label);
            item.setSelection(preferences.pin() == mode);
            item.addListener(SWT.Selection, event -> {
                if (item.getSelection()) setPinMode(mode);
            });
        }
    }

    private void fillSizeMenu(Menu menu) {
        for (PlayerGeometry.Size preset : PlayerGeometry.PRESETS) {
            MenuItem item = new MenuItem(menu, SWT.PUSH);
            item.setText("视频 " + preset.width() + " × " + preset.height());
            item.addListener(SWT.Selection, event -> setViewport(preset));
        }
    }

    private void fillOverflowMenu(Menu menu) {
        MenuItem pinItem = new MenuItem(menu, SWT.CASCADE);
        pinItem.setText("置顶方式");
        Menu pinMenu = new Menu(menu);
        pinItem.setMenu(pinMenu);
        fillPinMenu(pinMenu);
        MenuItem sizeItem = new MenuItem(menu, SWT.CASCADE);
        sizeItem.setText("视频尺寸");
        Menu sizeMenu = new Menu(menu);
        sizeItem.setMenu(sizeMenu);
        fillSizeMenu(sizeMenu);
        MenuItem translucent = new MenuItem(menu, SWT.CHECK);
        translucent.setText("失去焦点时半透明");
        translucent.setSelection(preferences.translucent());
        translucent.addListener(SWT.Selection, event -> setTranslucent(translucent.getSelection()));
        MenuItem cleanItem = new MenuItem(menu, SWT.CHECK);
        cleanItem.setText("简洁模式（关闭为完整页面）");
        cleanItem.setSelection(preferences.cleanMode());
        cleanItem.addListener(SWT.Selection, event -> setCleanMode(cleanItem.getSelection()));
        MenuItem open = new MenuItem(menu, SWT.PUSH);
        open.setText("在系统浏览器打开");
        open.addListener(SWT.Selection, event -> edt(callbacks::openInBrowser));
    }

    private void installBrowser() {
        // Top frame only, never in login popups. Accepts bounded numbers and fixed strings, returns nothing.
        bridge = new BrowserFunction(browser, bridgeName, true, null) {
            @Override
            public Object function(Object[] arguments) {
                onBridge(arguments);
                return null;
            }
        };
        browser.addLocationListener(LocationListener.changingAdapter(event -> {
            if (!event.top || request == null) return;
            switch (PlayerNavigationPolicy.mainFrame(request.video(), event.location)) {
                case ALLOW -> { }
                case DENY -> event.doit = false;
                case RETURN_TO_COURSE -> {
                    event.doit = false;
                    display.asyncExec(this::returnToCourse);
                }
            }
        }));
        browser.addLocationListener(LocationListener.changedAdapter(event -> {
            if (event.top) injectPageScripts();
        }));
        browser.addProgressListener(ProgressListener.completedAdapter(event -> injectPageScripts()));
        browser.addOpenWindowListener(event -> {
            event.required = true;
            if (popups.size() >= MAX_POPUPS) return; // no browser: the popup is blocked
            event.browser = createPopup();
        });
    }

    private Browser createPopup() {
        Shell popup = new Shell(shell, SWT.DIALOG_TRIM | SWT.RESIZE);
        popup.setText("Bilibili 登录");
        popup.setLayout(new FillLayout());
        Browser child = new Browser(popup, SWT.EDGE);
        popups.add(popup);
        popup.addListener(SWT.Dispose, event -> popups.remove(popup));
        child.addLocationListener(LocationListener.changingAdapter(event -> {
            if (!event.top) return;
            switch (PlayerNavigationPolicy.popup(event.location)) {
                case ALLOW -> {
                    if (!popup.isVisible()) {
                        Rectangle owner = shell.getBounds();
                        popup.setBounds(owner.x + 40, owner.y + 40, 520, 640);
                        popup.open();
                    }
                }
                case DENY -> {
                    event.doit = false;
                    display.asyncExec(popup::dispose);
                }
                case RETURN_TO_COURSE -> {
                    event.doit = false;
                    display.asyncExec(() -> {
                        popup.dispose();
                        returnToCourse();
                    });
                }
            }
        }));
        child.addCloseWindowListener(event -> display.asyncExec(() -> {
            if (!popup.isDisposed()) popup.dispose();
        }));
        return child;
    }

    /** After login or an unexpected in-site navigation, load the intended lesson again at the last time. */
    private void returnToCourse() {
        if (!ready() || request == null) return;
        int seconds = Math.max(lastSampleSeconds, Math.max(0, request.seconds()));
        browser.setUrl(BilibiliCourseSource.watchUrl(request.video(), request.part(), seconds).toASCIIString());
    }

    private void injectPageScripts() {
        if (!ready() || request == null) return;
        String url = browser.getUrl();
        PlayerNavigationPolicy.WatchPage page = url == null ? null : PlayerNavigationPolicy.watchPage(url);
        if (page == null || !page.video().equals(request.video())) return;
        browser.execute(BilibiliPageScripts.progressReporter(bridgeName, generation));
        if (preferences.cleanMode()) browser.execute(BilibiliPageScripts.applyClean(bridgeName, generation));
    }

    private void onBridge(Object[] arguments) {
        if (arguments == null || arguments.length != 6 || !ready()) return;
        if (!(arguments[0] instanceof Number gen) || !(arguments[1] instanceof String kind)
                || !(arguments[2] instanceof Number time) || !(arguments[4] instanceof String video)
                || !(arguments[5] instanceof Number partNumber)) return;
        if (gen.longValue() != generation || !KINDS.contains(kind)) return;
        long sampleGeneration = gen.longValue();
        if (kind.startsWith("clean-")) {
            cleanActive = "clean-on".equals(kind);
            clean.setSelection(preferences.cleanMode() && cleanActive);
            if ("clean-unavailable".equals(kind)) edt(() -> callbacks.cleanState(sampleGeneration, kind));
            return;
        }
        double seconds = time.doubleValue();
        if (Double.isNaN(seconds) || seconds < 0 || seconds > PlaybackTracker.MAX_MEDIA_SECONDS) return;
        if (!video.isEmpty() && !PlayerNavigationPolicy.isVideo(video)) return;
        int part = (int) Math.max(0, Math.min(9_999, partNumber.doubleValue()));
        if (seconds >= 1) lastSampleSeconds = (int) seconds;
        edt(() -> callbacks.sample(sampleGeneration, kind, seconds, video, part));
    }

    private void apply(OpenRequest next) {
        request = next;
        title.setText(next.lessonTitle());
        title.setToolTipText(next.courseTitle() + " · " + next.lessonTitle());
        shell.setText(next.lessonTitle() + " - CodeMentor 课程播放器");
        previous.setEnabled(next.hasPrevious());
        this.next.setEnabled(next.hasNext());
        notes.showLesson(next.courseId(), next.lessonId(), next.lessonTitle());
        generation = next.generation();
        if (next.seekInPlace()) {
            if (next.seconds() >= 0) browser.execute(BilibiliPageScripts.seekTo(next.seconds()));
        } else {
            cleanActive = false;
            lastSampleSeconds = -1;
            if (!browser.setUrl(next.watchUrl().toASCIIString())) {
                throw new IllegalStateException("WebView2 could not load the course page");
            }
        }
        if (!shell.isVisible()) shell.setVisible(true);
        if (shell.getMinimized()) shell.setMinimized(false);
    }

    private void installShellListeners() {
        shell.addListener(SWT.Close, event -> {
            if (notes != null) notes.flushPending();
            for (Shell popup : List.copyOf(popups)) if (!popup.isDisposed()) popup.dispose();
            saveBounds();
        });
        shell.addListener(SWT.Dispose, event -> finishClose());
        shell.addListener(SWT.Activate, event -> {
            shell.setAlpha(255);
            applyTopmost();
        });
        shell.addListener(SWT.Deactivate, event -> {
            display.timerExec(300, topmostCheck);
            if (preferences.translucent()) display.timerExec(250, opacityPoll);
        });
        shell.addListener(SWT.Move, event -> display.timerExec(600, boundsSave));
        shell.addListener(SWT.Resize, event -> display.timerExec(600, boundsSave));
    }

    private void finishClose() {
        if (closed) return;
        closed = true;
        if (bridge != null && !bridge.isDisposed()) bridge.dispose();
        browser = null;
        edt(() -> callbacks.closed(this));
    }

    // ---- pinning and opacity ----

    private void setPinMode(PlayerPreferences.PinMode mode) {
        preferences = new PlayerPreferences.Snapshot(preferences.bounds(), mode, preferences.notesWidth(),
                preferences.notesOpen(), preferences.translucent(), preferences.cleanMode(), preferences.pauseWhileNotes());
        savePreferences();
        applyTopmost();
    }

    /** Recomputes the topmost band; called directly on activation and debounced on deactivation. */
    private void applyTopmost() {
        if (!ready()) return;
        boolean topmost = switch (preferences.pin()) {
            case ALWAYS -> true;
            case NEVER -> false;
            // The IDE, this player, its WebView2 host and owned login popups count as one experience.
            case FOLLOW_IDE -> ideActive || display.getActiveShell() != null || WindowsWin32.foregroundBelongsTo(shell)
                    || WindowsWin32.foregroundInThisProcess();
        };
        WindowsWin32.setTopmost(shell, topmost);
        pin.setText(preferences.pin() == PlayerPreferences.PinMode.FOLLOW_IDE ? "置顶·跟随"
                : preferences.pin() == PlayerPreferences.PinMode.ALWAYS ? "置顶·始终" : "置顶·关");
    }

    private void setTranslucent(boolean value) {
        preferences = new PlayerPreferences.Snapshot(preferences.bounds(), preferences.pin(), preferences.notesWidth(),
                preferences.notesOpen(), value, preferences.cleanMode(), preferences.pauseWhileNotes());
        opacity.setSelection(value);
        savePreferences();
        if (!value) shell.setAlpha(255);
        else display.timerExec(250, opacityPoll);
    }

    /** Full opacity while focused or under the pointer; about 82% otherwise. WebView2 hides mouse events, so poll. */
    private void pollOpacity() {
        if (!ready()) return;
        if (!preferences.translucent() || display.getActiveShell() == shell) {
            shell.setAlpha(255);
            return;
        }
        boolean hovered = shell.getBounds().contains(display.getCursorLocation());
        shell.setAlpha(hovered ? 255 : TRANSLUCENT_ALPHA);
        display.timerExec(250, opacityPoll);
    }

    // ---- clean mode ----

    private void setCleanMode(boolean value) {
        preferences = new PlayerPreferences.Snapshot(preferences.bounds(), preferences.pin(), preferences.notesWidth(),
                preferences.notesOpen(), preferences.translucent(), value, preferences.pauseWhileNotes());
        clean.setSelection(value);
        savePreferences();
        if (!ready()) return;
        // Reversible without a reload; a missing player container leaves the full page untouched.
        browser.execute(value ? BilibiliPageScripts.applyClean(bridgeName, generation)
                : BilibiliPageScripts.removeClean(bridgeName, generation));
    }

    private void setPauseWhileNotes(boolean value) {
        preferences = new PlayerPreferences.Snapshot(preferences.bounds(), preferences.pin(), preferences.notesWidth(),
                preferences.notesOpen(), preferences.translucent(), preferences.cleanMode(), value);
        savePreferences();
    }

    // ---- geometry ----

    private PlayerGeometry.Chrome chrome() {
        Rectangle trim = shell.computeTrim(0, 0, 0, 0);
        int toolbarHeight = toolbar.computeSize(SWT.DEFAULT, SWT.DEFAULT).y;
        return new PlayerGeometry.Chrome(trim.width, trim.height, toolbarHeight, sash.getSashWidth());
    }

    private PlayerGeometry.Rect workArea() {
        Monitor monitor = shell.getMonitor();
        return rect(monitor == null ? display.getPrimaryMonitor().getClientArea() : monitor.getClientArea());
    }

    private PlayerGeometry.Rect restoredBounds() {
        List<PlayerGeometry.Rect> areas = new ArrayList<>();
        for (Monitor monitor : display.getMonitors()) areas.add(rect(monitor.getClientArea()));
        PlayerGeometry.Rect primary = rect(display.getPrimaryMonitor().getClientArea());
        PlayerGeometry.Rect saved = preferences.bounds();
        if (saved == null) return PlayerGeometry.initial(primary, chrome());
        // Saved bounds include the notes pane only if it was open; it reopens via setNotesOpen.
        return PlayerGeometry.restore(saved, areas, primary);
    }

    private void setViewport(PlayerGeometry.Size viewport) {
        boolean notesOpen = sash.getMaximizedControl() == null;
        int notesWidth = notesOpen ? notes.control().getSize().x : preferences.notesWidth();
        PlayerGeometry.Rect target = PlayerGeometry.forViewport(rect(shell.getBounds()), viewport, chrome(), notesOpen,
                notesWidth, workArea());
        shell.setBounds(toRectangle(target));
        if (notesOpen) sash.setWeights(Math.max(1, target.width() - chrome().trimWidth() - notesWidth - chrome().sashWidth()), notesWidth);
        beforeNotes = null;
    }

    private void setNotesOpen(boolean open) {
        PlayerGeometry.Chrome chrome = chrome();
        PlayerGeometry.Rect work = workArea();
        boolean isOpen = sash.getMaximizedControl() == null;
        if (open && !isOpen) {
            beforeNotes = rect(shell.getBounds());
            videoWidthBeforeNotes = browser.getSize().x;
            PlayerGeometry.Rect after = PlayerGeometry.openNotes(beforeNotes, preferences.notesWidth(), chrome, work);
            sash.setMaximizedControl(null);
            shell.setBounds(toRectangle(after));
            int video = Math.max(1, after.width() - chrome.trimWidth() - preferences.notesWidth() - chrome.sashWidth());
            sash.setWeights(video, preferences.notesWidth());
            afterNotes = rect(shell.getBounds());
            // A shortcut from the editor keeps editor focus; focus moves only if the player is already active.
            if (display.getActiveShell() == shell) notes.focusNotes();
        } else if (!open && isOpen) {
            notes.flushPending();
            int notesWidth = notes.control().getSize().x;
            if (notesWidth >= 200) preferencesNotesWidth(notesWidth);
            int priorVideo = videoWidthBeforeNotes > 0 ? videoWidthBeforeNotes : browser.getSize().x;
            sash.setMaximizedControl(browser);
            shell.setBounds(toRectangle(PlayerGeometry.closeNotes(rect(shell.getBounds()), afterNotes, beforeNotes,
                    priorVideo, chrome, work)));
            beforeNotes = null;
            afterNotes = null;
        }
        notesToggle.setSelection(open);
        preferences = new PlayerPreferences.Snapshot(preferences.bounds(), preferences.pin(), preferences.notesWidth(),
                open, preferences.translucent(), preferences.cleanMode(), preferences.pauseWhileNotes());
        savePreferences();
    }

    private void preferencesNotesWidth(int width) {
        preferences = new PlayerPreferences.Snapshot(preferences.bounds(), preferences.pin(), Math.min(900, width),
                preferences.notesOpen(), preferences.translucent(), preferences.cleanMode(), preferences.pauseWhileNotes());
    }

    private void saveBounds() {
        if (!ready() || shell.getMinimized() || shell.getMaximized()) return;
        if (sash.getMaximizedControl() == null) {
            int width = notes.control().getSize().x;
            if (width >= 200) preferencesNotesWidth(width);
        }
        preferences = preferences.withBounds(rect(shell.getBounds()));
        savePreferences();
    }

    private void savePreferences() {
        PlayerPreferences.Snapshot snapshot = preferences;
        edt(() -> callbacks.preferencesChanged(snapshot));
    }

    private void applyTheme(Theme theme) {
        Color background = color(theme.background());
        Color foreground = color(theme.foreground());
        for (Control control : new Control[]{shell, toolbar, title, sash}) {
            control.setBackground(background);
            control.setForeground(foreground);
        }
        notes.applyTheme(background, foreground, color(theme.editorBackground()), color(theme.editorForeground()),
                color(theme.link()));
        opacity.setSelection(preferences.translucent());
        clean.setSelection(preferences.cleanMode());
        layoutToolbar();
    }

    private Color color(int rgb) {
        return new Color(display, rgb >> 16 & 0xFF, rgb >> 8 & 0xFF, rgb & 0xFF);
    }

    private static PlayerGeometry.Rect rect(Rectangle rectangle) {
        return new PlayerGeometry.Rect(rectangle.x, rectangle.y, rectangle.width, rectangle.height);
    }

    private static Rectangle toRectangle(PlayerGeometry.Rect rect) {
        return new Rectangle(rect.x(), rect.y(), rect.width(), rect.height());
    }

    /** Test hook for the opt-in native test; runs on the SWT thread with the live shell (or null). */
    void inspectForTest(java.util.function.Consumer<Shell> inspector, java.util.function.Consumer<Throwable> failed) {
        runtime.post(display -> inspector.accept(shell == null || shell.isDisposed() ? null : shell), failed);
    }

    private static void edt(Runnable action) {
        ApplicationManager.getApplication().invokeLater(action, ModalityState.any());
    }
}
