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
import org.eclipse.swt.custom.CLabel;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.layout.RowData;
import org.eclipse.swt.layout.RowLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.Monitor;
import org.eclipse.swt.widgets.Scale;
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
    private static final Set<String> KINDS = Set.of("playing", "paused", "clean-on", "clean-off", "clean-unavailable",
            "missing", "unreadable", "unsupported");
    /** Reported by the local player page when the video cannot be played. */
    private static final Set<String> MEDIA_PROBLEMS = Set.of("missing", "unreadable", "unsupported");
    private static final int FADE_STEP_MS = 24;
    private static final int MAX_POPUPS = 3;

    private final WindowsVideoRuntime runtime;
    private final Callbacks callbacks;
    private final String bridgeName;
    private volatile boolean closed;

    // ---- SWT thread only ----
    private Display display;
    private Shell shell;
    private Composite toolbar;
    private Composite toolbarDivider;
    private CLabel title;
    private Composite commands;
    private final List<ToolbarChip> chips = new ArrayList<>();
    private final List<Composite> separators = new ArrayList<>();
    private ToolbarChip previous;
    private ToolbarChip next;
    private ToolbarChip playPause;
    private ToolbarChip pinToggle;
    private ToolbarChip cleanToggle;
    private ToolbarChip notesToggle;
    private ToolbarChip moreChip;
    private SashForm sash;
    private Browser browser;
    private BrowserFunction bridge;
    private SwtNotesPane notes;
    private OpenRequest request;
    private long generation;
    private PlayerPreferences.Snapshot preferences;
    private PlayerPreferences.PinMode lastActivePin = PlayerPreferences.PinMode.FOLLOW_IDE;
    private boolean ideActive = true;
    private int lastSampleSeconds = -1;
    private long lastReturnAt;
    private PlayerGeometry.Rect beforeNotes;
    private PlayerGeometry.Rect afterNotes;
    private int videoWidthBeforeNotes;
    private final List<Shell> popups = new ArrayList<>();
    private final List<Color> themeColors = new ArrayList<>();
    private Color themeBg;
    private Color themeFg;
    private Color themeMuted;
    private Color themeDivider;
    private Color themeHoverBg;
    private Color themeActiveBg;
    private Color themeActiveBorder;
    private Theme appliedTheme;
    private Shell opacityPopover;
    private int currentAlpha = 255;
    private int targetAlpha = 255;
    private final Runnable topmostCheck = this::applyTopmost;
    private final Runnable boundsSave = this::saveBounds;
    private final Runnable opacityPoll = this::pollOpacity;
    private final Runnable fadeStep = this::stepFade;
    private final Runnable opacitySave = this::savePreferences;
    private final Runnable resizeNudge = this::nudgePageResize;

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
                closeOpacityPopover();
                display.timerExec(-1, opacityPoll);
                display.timerExec(-1, fadeStep);
                notes.flushPending();
                shell.setVisible(false);
            } else {
                WindowsWin32.showWithoutActivating(shell);
                applyTopmost();
                if (preferences.translucent() && display.getActiveShell() != shell) {
                    display.timerExec(180, opacityPoll);
                }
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
        if (preferences.pin() != PlayerPreferences.PinMode.NEVER) lastActivePin = preferences.pin();
        boolean dark = isDark(first.theme().background());
        display.setData("org.eclipse.swt.internal.win32.useDarkModeExplorerTheme", dark);
        display.setData("org.eclipse.swt.internal.win32.useShellTitleColoring", dark);
        shell = new Shell(display, SWT.SHELL_TRIM);
        try {
            shell.setText("CodeMentor 课程播放器");
            shell.setMinimumSize(420, 260);
            GridLayout layout = new GridLayout(1, false);
            layout.marginWidth = 0;
            layout.marginHeight = 0;
            layout.verticalSpacing = 0;
            shell.setLayout(layout);
            buildToolbar();
            toolbarDivider = new Composite(shell, SWT.NONE);
            GridData dividerData = new GridData(SWT.FILL, SWT.TOP, true, false);
            dividerData.heightHint = 1;
            toolbarDivider.setLayoutData(dividerData);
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
            syncToolbarToggles();
            boolean hadSavedBounds = preferences.bounds() != null;
            PlayerGeometry.Rect initialBounds = restoredBounds();
            shell.setBounds(toRectangle(initialBounds));
            if (preferences.notesOpen() && hadSavedBounds) {
                PlayerGeometry.Chrome chrome = chrome();
                int maxNotes = Math.max(220, initialBounds.width() - chrome.trimWidth() - PlayerGeometry.MIN_VIDEO_WIDTH - chrome.sashWidth());
                int notesWidth = Math.min(preferences.notesWidth(), maxNotes);
                int videoWidth = Math.max(PlayerGeometry.MIN_VIDEO_WIDTH,
                        initialBounds.width() - chrome.trimWidth() - notesWidth - chrome.sashWidth());
                sash.setMaximizedControl(null);
                sash.setWeights(videoWidth, notesWidth);
                videoWidthBeforeNotes = videoWidth;
                notesToggle.setSelection(true);
            }
            shell.layout(true, true);
            shell.open();
            if (preferences.notesOpen() && !hadSavedBounds) setNotesOpen(true);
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
        GridLayout layout = new GridLayout(2, false);
        layout.marginWidth = 8;
        layout.marginHeight = 4;
        layout.horizontalSpacing = 6;
        toolbar.setLayout(layout);
        title = new CLabel(toolbar, SWT.NONE);
        title.setLeftMargin(2);
        GridData titleData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        titleData.widthHint = 0;
        title.setLayoutData(titleData);

        commands = new Composite(toolbar, SWT.NONE);
        RowLayout row = new RowLayout(SWT.HORIZONTAL);
        row.marginLeft = 0;
        row.marginRight = 0;
        row.marginTop = 0;
        row.marginBottom = 0;
        row.spacing = 4;
        row.center = true;
        row.wrap = false;
        commands.setLayout(row);
        previous = chip("‹", false, "播放上一集", () -> edt(() -> callbacks.navigate(-1)));
        next = chip("›", false, "播放下一集", () -> edt(() -> callbacks.navigate(1)));
        toolbarSeparator();
        chip("-5s", false, "快退 5 秒", () -> {
            if (ready()) browser.execute(BilibiliPageScripts.seekBy(-5));
        });
        playPause = chip("播放", false, "播放或暂停视频", () -> {
            if (ready()) browser.execute(BilibiliPageScripts.togglePlay());
        });
        toolbarSeparator();
        pinToggle = chip("置顶", true, "切换置顶状态（更多菜单可选跟随 IDEA 或始终置顶）", () -> {
            if (pinToggle.getSelection()) setPinMode(lastActivePin);
            else setPinMode(PlayerPreferences.PinMode.NEVER);
        });
        cleanToggle = chip("纯净", true, "切换纯净视频 / 完整页面（登录或查看弹幕可关闭）",
                () -> setCleanMode(cleanToggle.getSelection()));
        notesToggle = chip("笔记", true, "展开或收起课程笔记与字幕侧栏",
                () -> setNotesOpen(notesToggle.getSelection()));
        moreChip = chip("更多 ▾", false, "置顶方式、视频尺寸、失焦透明度、系统浏览器", () -> showMenu(moreChip));
    }

    private void syncToolbarToggles() {
        if (pinToggle != null && !pinToggle.isDisposed()) {
            boolean pinned = preferences.pin() != PlayerPreferences.PinMode.NEVER;
            pinToggle.setSelection(pinned);
            pinToggle.setToolTipText("当前：" + preferences.pin().label + "（点击快速开关）");
        }
        if (cleanToggle != null && !cleanToggle.isDisposed()) {
            boolean local = request != null && request.local();
            cleanToggle.setEnabled(!local);
            cleanToggle.setSelection(local || preferences.cleanMode());
            cleanToggle.setToolTipText(local
                    ? "本地视频默认纯净播放"
                    : "切换纯净视频 / 完整页面（登录或查看弹幕可关闭）");
        }
        if (notesToggle != null && !notesToggle.isDisposed()) {
            notesToggle.setSelection(sash != null && sash.getMaximizedControl() == null);
        }
    }

    private ToolbarChip chip(String text, boolean toggle, String tooltip, Runnable action) {
        ToolbarChip item = new ToolbarChip(commands, text, toggle, tooltip, action);
        chips.add(item);
        return item;
    }

    private void toolbarSeparator() {
        Composite sep = new Composite(commands, SWT.NONE);
        sep.setLayoutData(new RowData(1, 14));
        separators.add(sep);
    }

    private void showMenu(Control anchor) {
        Menu menu = new Menu(shell, SWT.POP_UP);
        fillOverflowMenu(menu);
        Point size = anchor.getSize();
        Point location = anchor.toDisplay(0, size.y + 2);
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

    private void fillOpacityMenu(Menu menu) {
        int current = preferences.inactiveOpacityPercent();
        for (int preset : PlayerPreferences.OPACITY_PRESETS) {
            MenuItem item = new MenuItem(menu, SWT.RADIO);
            item.setText(preset + "% 不透明" + (preset == PlayerPreferences.DEFAULT_INACTIVE_OPACITY_PERCENT ? "（默认）" : ""));
            item.setSelection(preferences.translucent() && current == preset);
            item.addListener(SWT.Selection, event -> {
                if (item.getSelection()) setInactiveOpacity(preset, true);
            });
        }
        new MenuItem(menu, SWT.SEPARATOR);
        MenuItem custom = new MenuItem(menu, SWT.PUSH);
        custom.setText("滑块微调与实时预览…");
        custom.addListener(SWT.Selection, event -> display.asyncExec(() -> showOpacityPopover(moreChip)));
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
        new MenuItem(menu, SWT.SEPARATOR);
        MenuItem translucent = new MenuItem(menu, SWT.CHECK);
        translucent.setText("失去焦点时半透明（" + preferences.inactiveOpacityPercent() + "%）");
        translucent.setSelection(preferences.translucent());
        translucent.addListener(SWT.Selection, event -> setTranslucent(translucent.getSelection()));
        MenuItem opacityItem = new MenuItem(menu, SWT.CASCADE);
        opacityItem.setText("失焦透明度");
        Menu opacityMenu = new Menu(menu);
        opacityItem.setMenu(opacityMenu);
        fillOpacityMenu(opacityMenu);
        MenuItem adjustOpacity = new MenuItem(menu, SWT.PUSH);
        adjustOpacity.setText("手动调节透明度滑块…");
        adjustOpacity.addListener(SWT.Selection, event -> display.asyncExec(() -> showOpacityPopover(moreChip)));
        boolean local = request != null && request.local();
        if (!local) {
            MenuItem cleanItem = new MenuItem(menu, SWT.CHECK);
            cleanItem.setText("简洁模式（关闭为完整页面）");
            cleanItem.setSelection(preferences.cleanMode());
            cleanItem.addListener(SWT.Selection, event -> setCleanMode(cleanItem.getSelection()));
        }
        new MenuItem(menu, SWT.SEPARATOR);
        MenuItem open = new MenuItem(menu, SWT.PUSH);
        open.setText(local ? "用系统默认播放器打开" : "在系统浏览器打开");
        open.addListener(SWT.Selection, event -> edt(callbacks::openInBrowser));
        if (local) {
            MenuItem reveal = new MenuItem(menu, SWT.PUSH);
            reveal.setText("打开视频所在文件夹");
            reveal.addListener(SWT.Selection, event -> edt(callbacks::openLocalFolder));
        }
    }

    /** Theme-aware floating popover with a live-preview opacity slider and quick presets. */
    private void showOpacityPopover(Control anchor) {
        if (!ready()) return;
        if (opacityPopover != null && !opacityPopover.isDisposed()) {
            closeOpacityPopover();
            return;
        }
        display.timerExec(-1, opacityPoll);
        display.timerExec(-1, fadeStep);

        Shell popover = new Shell(shell, SWT.NO_TRIM | SWT.ON_TOP);
        opacityPopover = popover;
        FillLayout outerLayout = new FillLayout();
        outerLayout.marginWidth = 1;
        outerLayout.marginHeight = 1;
        popover.setLayout(outerLayout);
        if (themeDivider != null) popover.setBackground(themeDivider);

        Composite card = new Composite(popover, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 12;
        layout.marginHeight = 10;
        layout.verticalSpacing = 8;
        card.setLayout(layout);
        if (themeBg != null) card.setBackground(themeBg);
        if (themeFg != null) card.setForeground(themeFg);

        Composite header = new Composite(card, SWT.NONE);
        header.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        GridLayout headerLayout = new GridLayout(2, false);
        headerLayout.marginWidth = 0;
        headerLayout.marginHeight = 0;
        header.setLayout(headerLayout);
        if (themeBg != null) header.setBackground(themeBg);

        Label heading = new Label(header, SWT.NONE);
        heading.setText("失去焦点时的不透明度");
        if (themeBg != null) heading.setBackground(themeBg);
        if (themeFg != null) heading.setForeground(themeFg);

        Label valueLabel = new Label(header, SWT.RIGHT);
        valueLabel.setLayoutData(new GridData(SWT.END, SWT.CENTER, true, false));
        valueLabel.setText(preferences.inactiveOpacityPercent() + "%");
        if (themeBg != null) valueLabel.setBackground(themeBg);
        if (themeFg != null) valueLabel.setForeground(themeFg);

        Scale scale = new Scale(card, SWT.HORIZONTAL);
        GridData scaleData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        scaleData.widthHint = 224;
        scale.setLayoutData(scaleData);
        scale.setMinimum(PlayerPreferences.MIN_OPACITY_PERCENT);
        scale.setMaximum(PlayerPreferences.MAX_OPACITY_PERCENT);
        scale.setIncrement(5);
        scale.setPageIncrement(10);
        scale.setSelection(preferences.inactiveOpacityPercent());
        if (themeBg != null) scale.setBackground(themeBg);
        if (themeFg != null) scale.setForeground(themeFg);

        Button enabledCheck = new Button(card, SWT.CHECK);
        enabledCheck.setText("启用失焦半透明（鼠标移入自动恢复清晰）");
        enabledCheck.setSelection(preferences.translucent());
        if (themeBg != null) enabledCheck.setBackground(themeBg);
        if (themeFg != null) enabledCheck.setForeground(themeFg);

        Composite presets = new Composite(card, SWT.NONE);
        presets.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        RowLayout presetRow = new RowLayout(SWT.HORIZONTAL);
        presetRow.marginLeft = 0;
        presetRow.marginRight = 0;
        presetRow.marginTop = 0;
        presetRow.marginBottom = 0;
        presetRow.spacing = 4;
        presets.setLayout(presetRow);
        if (themeBg != null) presets.setBackground(themeBg);

        List<ToolbarChip> presetChips = new ArrayList<>();
        Runnable syncPresetSelection = () -> {
            int current = preferences.inactiveOpacityPercent();
            for (ToolbarChip chip : presetChips) {
                chip.setSelection(preferences.translucent() && (current + "%").equals(chip.getText()));
            }
        };
        for (int preset : new int[]{35, 50, 65, 75, 90}) {
            ToolbarChip chip = new ToolbarChip(presets, preset + "%", false, "设为 " + preset + "% 不透明", () -> {
                preferences = preferences.withTranslucent(true).withInactiveOpacityPercent(preset);
                enabledCheck.setSelection(true);
                scale.setSelection(preset);
                valueLabel.setText(preset + "%");
                syncPresetSelection.run();
                setShellAlphaImmediate(preferences.inactiveAlpha());
                display.timerExec(250, opacitySave);
            });
            chip.applyTheme(themeBg, themeFg, themeMuted, themeHoverBg, themeActiveBg, themeActiveBorder);
            presetChips.add(chip);
        }
        syncPresetSelection.run();

        Label hint = new Label(card, SWT.NONE);
        hint.setText("拖动滑块即可实时预览窗口透明效果 · Esc 关闭");
        if (themeBg != null) hint.setBackground(themeBg);
        if (themeMuted != null) hint.setForeground(themeMuted);

        scale.addListener(SWT.Selection, event -> {
            int percent = PlayerPreferences.clampOpacityPercent(scale.getSelection());
            preferences = preferences.withTranslucent(true).withInactiveOpacityPercent(percent);
            enabledCheck.setSelection(true);
            valueLabel.setText(percent + "%");
            syncPresetSelection.run();
            setShellAlphaImmediate(preferences.inactiveAlpha());
            display.timerExec(250, opacitySave);
        });
        enabledCheck.addListener(SWT.Selection, event -> {
            boolean enabled = enabledCheck.getSelection();
            preferences = preferences.withTranslucent(enabled);
            syncPresetSelection.run();
            setShellAlphaImmediate(enabled ? preferences.inactiveAlpha() : 255);
            display.timerExec(250, opacitySave);
        });

        popover.addListener(SWT.Traverse, event -> {
            if (event.detail == SWT.TRAVERSE_ESCAPE || event.detail == SWT.TRAVERSE_RETURN) {
                event.doit = false;
                closeOpacityPopover();
            }
        });
        popover.addListener(SWT.Deactivate, event -> display.asyncExec(this::closeOpacityPopover));
        popover.addListener(SWT.Dispose, event -> {
            if (opacityPopover == popover) opacityPopover = null;
            if (display != null && !display.isDisposed()) {
                display.timerExec(-1, opacitySave);
                savePreferences();
                display.asyncExec(() -> {
                    if (!ready()) return;
                    applyTopmost();
                    if (!preferences.translucent() || display.getActiveShell() == shell) {
                        setTargetAlpha(255);
                    } else if (shell.isVisible() && !shell.getMinimized()) {
                        display.timerExec(120, opacityPoll);
                    }
                });
            }
        });

        popover.pack();
        Point popSize = popover.getSize();
        Point anchorPos = anchor != null && !anchor.isDisposed()
                ? anchor.toDisplay(anchor.getSize().x - popSize.x, anchor.getSize().y + 4)
                : new Point(shell.getBounds().x + shell.getBounds().width - popSize.x - 12, shell.getBounds().y + 40);
        Rectangle monitorArea = (shell.getMonitor() == null ? display.getPrimaryMonitor() : shell.getMonitor()).getClientArea();
        int x = Math.max(monitorArea.x + 4, Math.min(anchorPos.x, monitorArea.x + monitorArea.width - popSize.x - 4));
        int y = Math.max(monitorArea.y + 4, Math.min(anchorPos.y, monitorArea.y + monitorArea.height - popSize.y - 4));
        popover.setLocation(x, y);
        if (preferences.translucent()) setShellAlphaImmediate(preferences.inactiveAlpha());
        popover.open();
        scale.setFocus();
    }

    private void closeOpacityPopover() {
        if (opacityPopover != null && !opacityPopover.isDisposed()) {
            opacityPopover.dispose();
        }
        opacityPopover = null;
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
            if (request.local()) {
                if (!PlayerNavigationPolicy.isLocalPlayerUrl(event.location, request.watchUrl())) {
                    event.doit = false;
                }
                return;
            }
            switch (PlayerNavigationPolicy.mainFrame(request.video(), event.location)) {
                case ALLOW -> { }
                case DENY -> event.doit = false;
                case RETURN_TO_COURSE -> {
                    event.doit = false;
                    // Only reload the course when returning from a login page; if we are already on the watch
                    // page, cancelling the unwanted navigation keeps playback intact without reloading.
                    String currentUrl = browser.getUrl();
                    PlayerNavigationPolicy.WatchPage current = currentUrl == null ? null : PlayerNavigationPolicy.watchPage(currentUrl);
                    if (current == null || !current.video().equals(request.video())) {
                        display.asyncExec(this::returnToCourse);
                    }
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
        long now = System.currentTimeMillis();
        if (now - lastReturnAt < 3_000) return;
        lastReturnAt = now;
        int seconds = Math.max(lastSampleSeconds, Math.max(0, request.seconds()));
        browser.setUrl(BilibiliCourseSource.watchUrl(request.video(), request.part(), seconds).toASCIIString());
    }

    private void injectPageScripts() {
        if (!ready() || request == null || request.local()) return;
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
        if (MEDIA_PROBLEMS.contains(kind)) {
            if (request != null && request.local()) edt(() -> callbacks.mediaProblem(sampleGeneration, kind));
            return;
        }
        if (kind.startsWith("clean-")) {
            if ("clean-unavailable".equals(kind)) edt(() -> callbacks.cleanState(sampleGeneration, kind));
            return;
        }
        double seconds = time.doubleValue();
        if (Double.isNaN(seconds) || seconds < 0 || seconds > PlaybackTracker.MAX_MEDIA_SECONDS) return;
        if (!video.isEmpty() && !PlayerNavigationPolicy.isVideo(video)) return;
        int part = (int) Math.max(0, Math.min(9_999, partNumber.doubleValue()));
        double duration = arguments[3] instanceof Number length ? length.doubleValue() : -1;
        if (Double.isNaN(duration) || Double.isInfinite(duration) || duration > PlaybackTracker.MAX_MEDIA_SECONDS) duration = -1;
        double mediaDuration = duration;
        if (seconds >= 1) lastSampleSeconds = (int) seconds;
        updatePlayPauseLabel("playing".equals(kind));
        edt(() -> callbacks.sample(sampleGeneration, kind, seconds, mediaDuration, video, part));
    }

    private void updatePlayPauseLabel(boolean playing) {
        if (playPause == null || playPause.isDisposed()) return;
        String expected = playing ? "暂停" : "播放";
        if (!expected.equals(playPause.getText())) {
            playPause.setText(expected);
            toolbar.layout(true, false);
        }
    }

    private void apply(OpenRequest next) {
        String previousLessonId = request == null ? null : request.lessonId();
        request = next;
        if (next.theme() != null && !next.theme().equals(appliedTheme)) {
            applyTheme(next.theme());
        }
        syncToolbarToggles();
        title.setText(escapeMnemonic(next.lessonTitle()));
        title.setToolTipText(next.courseTitle() + " · " + next.lessonTitle());
        shell.setText(next.lessonTitle() + " - CodeMentor 课程播放器");
        previous.setEnabled(next.hasPrevious());
        this.next.setEnabled(next.hasNext());
        notes.showLesson(next.courseId(), next.lessonId(), next.lessonTitle());
        boolean newSession = generation != next.generation();
        boolean lessonChanged = !next.lessonId().equals(previousLessonId);
        generation = next.generation();
        if (next.seekInPlace()) {
            if (newSession) lastSampleSeconds = -1;
            if (next.seconds() >= 0) browser.execute(BilibiliPageScripts.seekTo(next.seconds()));
            if (newSession || lessonChanged) injectPageScripts();
        } else {
            lastSampleSeconds = -1;
            updatePlayPauseLabel(false);
            if (!browser.setUrl(next.watchUrl().toASCIIString())) {
                throw new IllegalStateException("WebView2 could not load the course page");
            }
        }
        if (shell.getMinimized()) shell.setMinimized(false);
        if (!shell.isVisible()) shell.setVisible(true);
        shell.moveAbove(null);
        applyTopmost();
    }

    private void installShellListeners() {
        shell.addListener(SWT.Close, event -> {
            closeOpacityPopover();
            if (notes != null) notes.flushPending();
            for (Shell popup : List.copyOf(popups)) if (!popup.isDisposed()) popup.dispose();
            saveBounds();
        });
        shell.addListener(SWT.Dispose, event -> finishClose());
        shell.addListener(SWT.Activate, event -> {
            display.timerExec(-1, opacityPoll);
            if (opacityPopover == null || opacityPopover.isDisposed()) {
                setTargetAlpha(255);
            }
            applyTopmost();
        });
        shell.addListener(SWT.Deactivate, event -> {
            display.timerExec(300, topmostCheck);
            if (opacityPopover != null && !opacityPopover.isDisposed()) return;
            if (preferences.translucent() && shell.isVisible() && !shell.getMinimized()) {
                display.timerExec(180, opacityPoll);
            }
        });
        shell.addListener(SWT.Iconify, event -> {
            closeOpacityPopover();
            display.timerExec(-1, opacityPoll);
            display.timerExec(-1, fadeStep);
        });
        shell.addListener(SWT.Deiconify, event -> {
            if (preferences.translucent() && display.getActiveShell() != shell) {
                display.timerExec(180, opacityPoll);
            }
        });
        shell.addListener(SWT.Move, event -> {
            closeOpacityPopover();
            display.timerExec(600, boundsSave);
        });
        shell.addListener(SWT.Resize, event -> {
            closeOpacityPopover();
            display.timerExec(600, boundsSave);
            display.timerExec(120, resizeNudge);
        });
    }

    private void finishClose() {
        if (closed) return;
        closed = true;
        closeOpacityPopover();
        if (display != null && !display.isDisposed()) {
            display.timerExec(-1, topmostCheck);
            display.timerExec(-1, boundsSave);
            display.timerExec(-1, opacityPoll);
            display.timerExec(-1, fadeStep);
            display.timerExec(-1, opacitySave);
            display.timerExec(-1, resizeNudge);
        }
        if (bridge != null && !bridge.isDisposed()) bridge.dispose();
        for (Color allocated : themeColors) if (!allocated.isDisposed()) allocated.dispose();
        themeColors.clear();
        themeBg = null;
        themeFg = null;
        themeMuted = null;
        themeDivider = null;
        themeHoverBg = null;
        themeActiveBg = null;
        themeActiveBorder = null;
        chips.clear();
        separators.clear();
        popups.clear();
        appliedTheme = null;
        request = null;
        notes = null;
        sash = null;
        toolbar = null;
        toolbarDivider = null;
        title = null;
        commands = null;
        moreChip = null;
        browser = null;
        edt(() -> callbacks.closed(this));
    }

    private void nudgePageResize() {
        if (ready()) browser.execute(BilibiliPageScripts.notifyResize());
    }

    // ---- pinning and opacity ----

    private void setPinMode(PlayerPreferences.PinMode mode) {
        if (mode != PlayerPreferences.PinMode.NEVER) lastActivePin = mode;
        preferences = preferences.withPin(mode);
        syncToolbarToggles();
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
    }

    private void setTranslucent(boolean value) {
        preferences = preferences.withTranslucent(value);
        savePreferences();
        if (!value) {
            display.timerExec(-1, opacityPoll);
            setTargetAlpha(255);
        } else if (shell.isVisible() && !shell.getMinimized()) {
            display.timerExec(180, opacityPoll);
        }
    }

    private void setInactiveOpacity(int percent, boolean enableTranslucent) {
        int clamped = PlayerPreferences.clampOpacityPercent(percent);
        preferences = preferences.withInactiveOpacityPercent(clamped);
        if (enableTranslucent) preferences = preferences.withTranslucent(true);
        savePreferences();
        if (preferences.translucent() && ready() && shell.isVisible() && !shell.getMinimized()) {
            if (display.getActiveShell() != shell) {
                display.timerExec(80, opacityPoll);
            }
        }
    }

    private void setShellAlphaImmediate(int alpha) {
        if (!ready()) return;
        int clamped = Math.max(0, Math.min(255, alpha));
        if (display != null && !display.isDisposed()) display.timerExec(-1, fadeStep);
        targetAlpha = clamped;
        if (currentAlpha == clamped) return;
        currentAlpha = clamped;
        shell.setAlpha(clamped);
    }

    private void setTargetAlpha(int alpha) {
        if (!ready()) return;
        targetAlpha = Math.max(0, Math.min(255, alpha));
        if (currentAlpha == targetAlpha) {
            if (display != null && !display.isDisposed()) display.timerExec(-1, fadeStep);
            return;
        }
        display.timerExec(FADE_STEP_MS, fadeStep);
    }

    private void stepFade() {
        if (!ready() || currentAlpha == targetAlpha) return;
        int diff = targetAlpha - currentAlpha;
        int step = Math.abs(diff) <= 14 ? diff : (int) Math.signum(diff) * Math.max(14, Math.abs(diff) / 3);
        currentAlpha += step;
        shell.setAlpha(currentAlpha);
        if (currentAlpha != targetAlpha) display.timerExec(FADE_STEP_MS, fadeStep);
    }

    /** Full opacity while focused or under the pointer; user-configured opacity otherwise. WebView2 hides mouse events, so poll. */
    private void pollOpacity() {
        if (!ready() || !shell.isVisible() || shell.getMinimized()) return;
        if (opacityPopover != null && !opacityPopover.isDisposed()) return;
        if (!preferences.translucent() || display.getActiveShell() == shell) {
            setTargetAlpha(255);
            return;
        }
        boolean hovered = shell.getBounds().contains(display.getCursorLocation());
        setTargetAlpha(hovered ? 255 : preferences.inactiveAlpha());
        display.timerExec(180, opacityPoll);
    }

    // ---- clean mode ----

    private void setCleanMode(boolean value) {
        preferences = preferences.withCleanMode(value);
        syncToolbarToggles();
        savePreferences();
        if (!ready()) return;
        // Reversible without a reload; a missing player container leaves the full page untouched.
        browser.execute(value ? BilibiliPageScripts.applyClean(bridgeName, generation)
                : BilibiliPageScripts.removeClean(bridgeName, generation));
    }

    private void setPauseWhileNotes(boolean value) {
        preferences = preferences.withPauseWhileNotes(value);
        savePreferences();
    }

    // ---- geometry ----

    private PlayerGeometry.Chrome chrome() {
        Rectangle trim = shell.computeTrim(0, 0, 0, 0);
        int toolbarHeight = toolbar.computeSize(SWT.DEFAULT, SWT.DEFAULT).y + 1;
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
        display.timerExec(120, resizeNudge);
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
        PlayerGeometry.Rect updatedBounds = shell.getMinimized() || shell.getMaximized()
                ? preferences.bounds() : rect(shell.getBounds());
        preferences = preferences.withNotesOpen(updatedBounds, open);
        savePreferences();
        display.timerExec(120, resizeNudge);
    }

    private void preferencesNotesWidth(int width) {
        preferences = preferences.withNotesWidth(width);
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
        List<Color> previousColors = themeColors.isEmpty() ? List.of() : List.copyOf(themeColors);
        themeColors.clear();
        appliedTheme = theme;
        Color background = color(theme.background());
        Color foreground = color(theme.foreground());
        Color muted = color(theme.muted());
        Color divider = color(blend(theme.background(), theme.muted(), 0.30));
        Color hoverBg = color(blend(theme.background(), theme.foreground(), 0.12));
        Color activeBg = color(blend(theme.background(), theme.link(), 0.24));
        Color activeBorder = color(blend(theme.background(), theme.link(), 0.62));
        themeBg = background;
        themeFg = foreground;
        themeMuted = muted;
        themeDivider = divider;
        themeHoverBg = hoverBg;
        themeActiveBg = activeBg;
        themeActiveBorder = activeBorder;
        for (Control control : new Control[]{shell, toolbar, title, commands}) {
            control.setBackground(background);
            control.setForeground(foreground);
        }
        for (ToolbarChip chip : chips) {
            chip.applyTheme(background, foreground, muted, hoverBg, activeBg, activeBorder);
        }
        for (Composite sep : separators) sep.setBackground(divider);
        toolbarDivider.setBackground(divider);
        sash.setBackground(divider);
        notes.applyTheme(background, foreground, color(theme.editorBackground()), color(theme.editorForeground()),
                color(theme.link()), muted, divider);
        for (Color old : previousColors) if (!old.isDisposed()) old.dispose();
    }

    private Color color(int rgb) {
        Color created = new Color(display, rgb >> 16 & 0xFF, rgb >> 8 & 0xFF, rgb & 0xFF);
        themeColors.add(created);
        return created;
    }

    private static String escapeMnemonic(String text) {
        return text == null ? "" : text.replace("&", "&&");
    }

    private static boolean isDark(int rgb) {
        int r = rgb >> 16 & 0xFF;
        int g = rgb >> 8 & 0xFF;
        int b = rgb & 0xFF;
        return (r * 299 + g * 587 + b * 114) / 1000 < 128;
    }

    private static int blend(int baseRgb, int mixRgb, double ratio) {
        int r = (int) Math.round((baseRgb >> 16 & 0xFF) * (1 - ratio) + (mixRgb >> 16 & 0xFF) * ratio);
        int g = (int) Math.round((baseRgb >> 8 & 0xFF) * (1 - ratio) + (mixRgb >> 8 & 0xFF) * ratio);
        int b = (int) Math.round((baseRgb & 0xFF) * (1 - ratio) + (mixRgb & 0xFF) * ratio);
        return (Math.max(0, Math.min(255, r)) << 16) | (Math.max(0, Math.min(255, g)) << 8) | Math.max(0, Math.min(255, b));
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

    /**
     * Theme-aware rounded toolbar button. Replaces native Win32 ToolBar items, which draw an unreadable
     * light halftone checkerboard on checked buttons under dark themes.
     */
    private static final class ToolbarChip extends Canvas {
        private static final int PAD_X = 9;
        private static final int PAD_Y = 4;

        private String text;
        private final boolean toggle;
        private final Runnable onClick;
        private boolean selected;
        private boolean hovered;
        private boolean pressed;
        private String measuredText;
        private org.eclipse.swt.graphics.Font measuredFont;
        private Point measuredExtent;
        private Color bg;
        private Color fg;
        private Color muted;
        private Color hoverBg;
        private Color activeBg;
        private Color activeBorder;

        ToolbarChip(Composite parent, String text, boolean toggle, String tooltip, Runnable onClick) {
            super(parent, SWT.DOUBLE_BUFFERED);
            this.text = text;
            this.toggle = toggle;
            this.onClick = onClick;
            setToolTipText(tooltip);
            addListener(SWT.Paint, event -> paint(event.gc));
            addListener(SWT.MouseEnter, event -> {
                hovered = true;
                updateCursor();
                redraw();
            });
            addListener(SWT.MouseExit, event -> {
                hovered = false;
                pressed = false;
                redraw();
            });
            addListener(SWT.MouseDown, event -> {
                if (event.button == 1 && isEnabled()) {
                    pressed = true;
                    redraw();
                }
            });
            addListener(SWT.MouseUp, event -> {
                if (event.button == 1 && pressed) {
                    pressed = false;
                    boolean inside = getClientArea().contains(event.x, event.y);
                    if (inside && isEnabled()) activate();
                    else redraw();
                }
            });
            addListener(SWT.KeyDown, event -> {
                if (isEnabled() && (event.character == ' ' || event.keyCode == SWT.CR || event.keyCode == SWT.KEYPAD_CR)) {
                    activate();
                }
            });
        }

        void applyTheme(Color background, Color foreground, Color mutedColor,
                        Color hoverBackground, Color activeBackground, Color activeBorderColor) {
            this.bg = background;
            this.fg = foreground;
            this.muted = mutedColor;
            this.hoverBg = hoverBackground;
            this.activeBg = activeBackground;
            this.activeBorder = activeBorderColor;
            setBackground(background);
            setForeground(foreground);
            redraw();
        }

        String getText() { return text; }

        void setText(String value) {
            if (value == null || value.equals(text)) return;
            text = value;
            if (!getParent().isDisposed()) getParent().layout(true);
            redraw();
        }

        boolean getSelection() { return selected; }

        void setSelection(boolean value) {
            if (selected == value) return;
            selected = value;
            redraw();
        }

        @Override
        public void setEnabled(boolean enabled) {
            super.setEnabled(enabled);
            if (!enabled) {
                hovered = false;
                pressed = false;
            }
            updateCursor();
            redraw();
        }

        @Override
        public Point computeSize(int wHint, int hHint, boolean changed) {
            org.eclipse.swt.graphics.Font font = getFont();
            if (changed || measuredExtent == null || !text.equals(measuredText) || font != measuredFont) {
                GC gc = new GC(this);
                try {
                    measuredExtent = gc.textExtent(text);
                    measuredText = text;
                    measuredFont = font;
                } finally {
                    gc.dispose();
                }
            }
            int width = wHint == SWT.DEFAULT ? measuredExtent.x + PAD_X * 2 : wHint;
            int height = hHint == SWT.DEFAULT ? measuredExtent.y + PAD_Y * 2 : hHint;
            return new Point(width, height);
        }

        private void activate() {
            if (toggle) selected = !selected;
            redraw();
            onClick.run();
        }

        private void updateCursor() {
            setCursor(isEnabled() ? getDisplay().getSystemCursor(SWT.CURSOR_HAND) : null);
        }

        private void paint(GC gc) {
            gc.setAntialias(SWT.ON);
            gc.setTextAntialias(SWT.ON);
            Rectangle area = getClientArea();
            if (bg != null) {
                gc.setBackground(bg);
                gc.fillRectangle(area);
            }
            if (isEnabled() && area.width > 2 && area.height > 2) {
                if (selected && activeBg != null) {
                    gc.setBackground(activeBg);
                    gc.fillRoundRectangle(0, 0, area.width - 1, area.height - 1, 6, 6);
                    if (activeBorder != null) {
                        gc.setForeground(activeBorder);
                        gc.drawRoundRectangle(0, 0, area.width - 1, area.height - 1, 6, 6);
                    }
                } else if ((hovered || pressed) && hoverBg != null) {
                    gc.setBackground(hoverBg);
                    gc.fillRoundRectangle(0, 0, area.width - 1, area.height - 1, 6, 6);
                }
            }
            Color textColor = isEnabled() ? fg : muted;
            if (textColor != null) gc.setForeground(textColor);
            Point extent = gc.textExtent(text);
            int x = Math.max(0, (area.width - extent.x) / 2);
            int y = Math.max(0, (area.height - extent.y) / 2);
            gc.drawText(text, x, y, true);
        }
    }
}
