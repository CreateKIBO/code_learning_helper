package com.codementor.player;

import com.codementor.course.LessonContent;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.layout.RowLayout;
import org.eclipse.swt.internal.win32.OS;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Shell;

import java.net.URI;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Opt-in desktop test: Windows x64 with WebView2 and a graphical session.
 * Run with {@code CODEMENTOR_TEST_WEBVIEW2=1}. It loads {@code about:blank}, not Bilibili, so it proves the
 * native window mechanics only, never course playback.
 */
public class WindowsFloatingPlayerNativeTest extends LightPlatformTestCase {
    private static boolean enabled() {
        return "1".equals(System.getenv("CODEMENTOR_TEST_WEBVIEW2")) && WindowsFloatingPlayer.isSupported();
    }

    public void testTopmostChangesKeepTheSameShellAndNotesResizeTheWindow() throws Exception {
        if (!enabled()) return;
        var runtime = new WindowsVideoRuntime();
        var closed = new CompletableFuture<Void>();
        var callbacks = new Recording(closed);
        var player = new WindowsFloatingPlayer(runtime, callbacks, "__codementor_NativeTest0001");
        try {
            var preferences = new PlayerPreferences.Snapshot(null, PlayerPreferences.PinMode.FOLLOW_IDE, 340,
                    false, false, false, false);
            player.open(new CoursePlayerHost.OpenRequest(1, "c", "BV12J41137hu:1", "课程", "第 1 集", "BV12J41137hu", 1, 0,
                    0, URI.create("about:blank"), URI.create("about:blank"), false, true, false, preferences,
                    new CoursePlayerHost.Theme(0x2B2B2B, 0xDDDDDD, 0x1E1E1E, 0xEEEEEE, 0x589DF6, 0x888888)));
            player.showLessonContent(new LessonContent.Snapshot("c", "BV12J41137hu:1", "启动时的笔记", "", "",
                    List.of(), List.of(), 1));
            assertTrue(onSwt(player, shell -> hasNotes(shell, "启动时的笔记")));
            long handle = onSwt(player, shell -> shell.handle);
            int width = onSwt(player, shell -> shell.getBounds().width);
            onSwt(player, shell -> WindowsWin32.setTopmost(shell, true));
            assertTrue(onSwt(player, shell -> (OS.GetWindowLong(shell.handle, OS.GWL_EXSTYLE) & OS.WS_EX_TOPMOST) != 0));
            onSwt(player, shell -> WindowsWin32.setTopmost(shell, false));
            assertFalse(onSwt(player, shell -> (OS.GetWindowLong(shell.handle, OS.GWL_EXSTYLE) & OS.WS_EX_TOPMOST) != 0));
            assertEquals(handle, (long) onSwt(player, shell -> shell.handle));
            player.toggleNotes();
            int wider = onSwt(player, shell -> shell.getBounds().width);
            assertTrue("notes widen the window: " + width + " -> " + wider, wider > width);
            assertEquals(3, (int) onSwt(player, shell -> {
                for (var child : shell.getChildren()) {
                    if (child instanceof SashForm split) {
                        split.setWeights(4, 1);
                        shell.layout(true, true);
                        return countVisibleActions(split);
                    }
                }
                return 0;
            }));
            player.toggleNotes();
            assertEquals(width, (int) onSwt(player, shell -> shell.getBounds().width));
            player.close();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (!closed.isDone() && System.nanoTime() < deadline) {
                PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
                Thread.sleep(20);
            }
            closed.get(1, TimeUnit.SECONDS);
        } finally {
            runtime.dispose();
        }
    }

    private static int countVisibleActions(Composite parent) {
        int count = 0;
        for (var child : parent.getChildren()) {
            if (parent.getLayout() instanceof RowLayout && child instanceof Button && child.isVisible()) {
                var rect = child.getBounds();
                if (parent.getClientArea().contains(rect.x + rect.width - 1, rect.y + rect.height - 1)) count++;
            } else if (child instanceof Composite composite) {
                count += countVisibleActions(composite);
            }
        }
        return count;
    }

    private static boolean hasNotes(Composite parent, String expected) {
        for (var child : parent.getChildren()) {
            if (child instanceof StyledText text && text.getText().equals(expected)) return true;
            if (child instanceof Composite composite && hasNotes(composite, expected)) return true;
        }
        return false;
    }

    private static <T> T onSwt(WindowsFloatingPlayer player, java.util.function.Function<Shell, T> action) throws Exception {
        var result = new CompletableFuture<T>();
        player.inspectForTest(shell -> {
            if (shell == null) result.completeExceptionally(new AssertionError("player shell missing"));
            else result.complete(action.apply(shell));
        }, result::completeExceptionally);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!result.isDone() && System.nanoTime() < deadline) {
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
            Thread.sleep(20);
        }
        return result.get(1, TimeUnit.SECONDS);
    }

    private record Recording(CompletableFuture<Void> closed) implements CoursePlayerHost.Callbacks {
        @Override public void sample(long generation, String kind, double seconds, String video, int part) {}
        @Override public void cleanState(long generation, String state) {}
        @Override public void mediaProblem(long generation, String kind) {}
        @Override public void navigate(int delta) {}
        @Override public void openInBrowser() {}
        @Override public void preferencesChanged(PlayerPreferences.Snapshot preferences) {}
        @Override public void closed(CoursePlayerHost source) { closed.complete(null); }
        @Override public void failed(CoursePlayerHost source, Throwable error) { closed.completeExceptionally(error); }
        @Override public void notesEdited(String courseId, String lessonId, String text, long editRevision) {}
        @Override public void notesFlushed(long token) {}
        @Override public void requestTimestamp(String courseId, String lessonId) {}
        @Override public void requestSelectedCode(String courseId, String lessonId) {}
        @Override public void openNotesInIde(String courseId, String lessonId, String lessonTitle, String text) {}
        @Override public void seekNotesTimestamp(String courseId, String lessonId, int seconds) {}
        @Override public void pauseForNotes() {}
        @Override public void adoptVersion(String courseId, String lessonId, LessonContent.AlternateView version) {}
        @Override public void dismissVersion(String courseId, String lessonId, LessonContent.AlternateView version) {}
    }
}
