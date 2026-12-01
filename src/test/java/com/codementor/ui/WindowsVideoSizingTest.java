package com.codementor.ui;

import org.eclipse.swt.internal.win32.OS;
import org.eclipse.swt.internal.win32.RECT;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import java.awt.Dimension;
import java.net.URI;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Desktop integration test. Requires Windows x64, WebView2 and a graphical test JVM. */
@EnabledIfEnvironmentVariable(named = "CODEMENTOR_TEST_WEBVIEW2", matches = "1")
class WindowsVideoSizingTest {
    private JFrame frame;
    private WindowsVideoCanvas canvas;

    @Test
    void browserFillsTheNativeCanvasAfterResizing() throws Exception {
        var runtime = new WindowsVideoRuntime();
        var failed = new CompletableFuture<Void>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                frame = new JFrame();
                frame.setUndecorated(true);
                canvas = new WindowsVideoCanvas(URI.create("about:blank"), failed::completeExceptionally, () -> runtime);
                frame.add(canvas);
                frame.setBounds(-6000, 40, 484, 306);
                frame.setVisible(true);
            });
            for (var size : new Dimension[]{new Dimension(484, 306), new Dimension(680, 400), new Dimension(390, 225)}) {
                SwingUtilities.invokeAndWait(() -> frame.setSize(size));
                var measured = new CompletableFuture<Void>();
                runtime.post(display -> {
                    var shell = display.getShells()[0];
                    // Native WM_SIZE and the AWT resize notification arrive on separate queues.
                    var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                    display.timerExec(50, new Runnable() {
                        @Override public void run() {
                            if (shell.isDisposed()) return;
                            var parent = clientSize(OS.GetParent(shell.handle));
                            var child = clientSize(shell.getChildren()[0].handle);
                            double scale = canvas.getGraphicsConfiguration().getDefaultTransform().getScaleX();
                            boolean resized = Math.abs(parent.width - size.width * scale) <= 1
                                    && Math.abs(parent.height - size.height * scale) <= 1;
                            if (resized && parent.equals(child)) measured.complete(null);
                            else if (System.nanoTime() < deadline) display.timerExec(50, this);
                            else measured.completeExceptionally(new AssertionError(
                                    "Requested " + size + ", native parent " + parent + ", browser " + child));
                        }
                    });
                }, measured::completeExceptionally);
                CompletableFuture.anyOf(failed, measured).get(20, TimeUnit.SECONDS);
            }
        } finally {
            SwingUtilities.invokeAndWait(() -> {
                if (canvas != null) canvas.stop();
                if (frame != null) frame.dispose();
            });
            runtime.dispose();
        }
    }

    private static Dimension clientSize(long handle) {
        RECT bounds = new RECT();
        if (!OS.GetClientRect(handle, bounds)) throw new IllegalStateException("Missing native window");
        return new Dimension(bounds.right, bounds.bottom);
    }
}
