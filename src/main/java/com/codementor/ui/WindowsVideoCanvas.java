package com.codementor.ui;

import com.intellij.openapi.diagnostic.Logger;
import org.eclipse.swt.SWT;
import org.eclipse.swt.awt.SWT_AWT;
import org.eclipse.swt.browser.Browser;
import org.eclipse.swt.browser.LocationListener;
import org.eclipse.swt.internal.win32.OS;
import org.eclipse.swt.internal.win32.RECT;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Shell;

import java.awt.Canvas;
import java.awt.Color;
import java.awt.EventQueue;
import java.awt.event.ComponentEvent;
import java.net.URI;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** SWT attaches a WebView2 child to this AWT canvas once it has a native window handle. */
final class WindowsVideoCanvas extends Canvas {
    private static final Logger LOG = Logger.getInstance(WindowsVideoCanvas.class);
    private final Supplier<WindowsVideoRuntime> runtimeProvider;
    private WindowsVideoRuntime runtime;
    private final Consumer<Throwable> onFailure;
    private volatile URI destination;
    private volatile boolean closed;
    // Accessed only on the SWT thread.
    private Shell shell;
    private Browser player;

    WindowsVideoCanvas(URI destination, Consumer<Throwable> onFailure, Supplier<WindowsVideoRuntime> runtimeProvider) {
        this.runtimeProvider = runtimeProvider;
        this.destination = destination;
        this.onFailure = onFailure;
        setBackground(Color.BLACK);
        addPropertyChangeListener("graphicsConfiguration", event -> scheduleResize());
    }

    @Override
    public void addNotify() {
        super.addNotify();
        if (closed || runtime != null) return;
        runtime = runtimeProvider.get();
        runtime.post(display -> {
            if (closed || !isDisplayable()) return;
            shell = SWT_AWT.new_Shell(display, this);
            shell.setLayout(new FillLayout());
            player = new Browser(shell, SWT.EDGE);
            player.addOpenWindowListener(event -> event.required = true);
            player.addLocationListener(LocationListener.changingAdapter(event -> {
                if (event.top) event.doit = sameCoursePage(destination, event.location);
            }));
            fitNativeParent();
            shell.layout();
            navigate();
        }, this::failed);
    }

    @Override
    protected void processComponentEvent(ComponentEvent event) {
        super.processComponentEvent(event);
        // The SWT/AWT resize listener has now applied its logical size.
        if (event.getID() == ComponentEvent.COMPONENT_RESIZED) scheduleResize();
    }

    private void scheduleResize() {
        if (!closed && runtime != null) runtime.post(display -> fitNativeParent(), this::failed);
    }

    private void fitNativeParent() {
        if (closed || shell == null || shell.isDisposed()) return;
        // Both rectangles use Win32 pixels, even when AWT and SWT disagree on the monitor scale.
        RECT bounds = new RECT();
        long parent = OS.GetParent(shell.handle);
        if (parent != 0 && OS.GetClientRect(parent, bounds)) {
            OS.SetWindowPos(shell.handle, 0, 0, 0, bounds.right, bounds.bottom,
                    OS.SWP_NOACTIVATE | OS.SWP_NOZORDER);
        }
    }

    void load(URI target) {
        destination = target;
        if (runtime == null) return;
        runtime.post(display -> {
            if (!closed && player != null && !player.isDisposed()) navigate();
        }, this::failed);
    }

    private void navigate() {
        if (!player.setUrl(destination.toASCIIString())) {
            throw new IllegalStateException("WebView2 could not load the player");
        }
    }

    static boolean sameCoursePage(URI page, String target) {
        try {
            URI uri = URI.create(target);
            return "https".equalsIgnoreCase(uri.getScheme()) && page.getHost().equalsIgnoreCase(uri.getHost())
                    && uri.getUserInfo() == null && (uri.getPort() == -1 || uri.getPort() == 443)
                    && (page.getPath().equals(uri.getPath()) || page.getPath().equals(uri.getPath() + "/"));
        } catch (IllegalArgumentException error) {
            return false;
        }
    }

    private void failed(Throwable error) {
        EventQueue.invokeLater(() -> {
            if (!closed) onFailure.accept(error);
        });
    }

    void stop() {
        if (closed) return;
        closed = true;
        if (runtime == null) return;
        runtime.post(display -> {
            if (shell != null && !shell.isDisposed()) shell.dispose();
        }, error -> LOG.debug("Unable to release the native course player", error));
    }
}
