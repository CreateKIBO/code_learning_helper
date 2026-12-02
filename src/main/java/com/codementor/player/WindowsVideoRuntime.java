package com.codementor.player;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import org.eclipse.swt.SWTError;
import org.eclipse.swt.widgets.Display;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** The one SWT UI thread that owns every widget of the floating player, shared by all open projects. */
@Service(Service.Level.APP)
public final class WindowsVideoRuntime implements Disposable {
    private static final Logger LOG = Logger.getInstance(WindowsVideoRuntime.class);
    private final CompletableFuture<Display> ready = new CompletableFuture<>();
    // Each stage enqueues one command on the Display. Independent callbacks on ready
    // can run in reverse order when the first caller arrives before Display creation.
    private CompletableFuture<Display> submitted = ready;
    private volatile boolean stopped;

    public WindowsVideoRuntime() {
        Thread thread = new Thread(this::dispatch, "CodeMentor WebView2");
        thread.setDaemon(true);
        thread.start();
    }

    private void dispatch() {
        Display display = null;
        try {
            display = new Display();
            display.setData("org.eclipse.swt.internal.win32.appLocalDir",
                    Path.of(PathManager.getSystemPath(), "codementor-webview2").toString());
            ready.complete(display);
            while (!stopped && !display.isDisposed()) {
                if (!display.readAndDispatch()) display.sleep();
            }
        } catch (RuntimeException | SWTError | LinkageError error) {
            ready.completeExceptionally(error);
            LOG.warn("WebView2 event loop unavailable", error);
        } finally {
            stopped = true;
            if (display != null && !display.isDisposed()) display.dispose();
        }
    }

    synchronized void post(Consumer<Display> action, Consumer<Throwable> failed) {
        if (ready.isDone() && submitted.isDone()) {
            dispatchReady(action, failed);
            return;
        }
        submitted = submitted.whenComplete((display, error) -> {
            if (error != null) {
                failed.accept(error);
                return;
            }
            enqueue(display, action, failed);
        });
    }

    private void dispatchReady(Consumer<Display> action, Consumer<Throwable> failed) {
        if (ready.isCompletedExceptionally()) {
            ready.whenComplete((ignored, error) -> failed.accept(error));
            return;
        }
        Display display = ready.getNow(null);
        if (display == null) {
            failed.accept(new IllegalStateException("WebView2 event loop unavailable"));
            return;
        }
        enqueue(display, action, failed);
    }

    private void enqueue(Display display, Consumer<Display> action, Consumer<Throwable> failed) {
        try {
            if (stopped || display.isDisposed()) throw new IllegalStateException("WebView2 event loop has stopped");
            display.asyncExec(() -> {
                try {
                    action.accept(display);
                } catch (RuntimeException | SWTError | LinkageError failure) {
                    failed.accept(failure);
                }
            });
        } catch (RuntimeException failure) {
            failed.accept(failure);
        }
    }

    @Override
    public void dispose() {
        stopped = true;
        ready.thenAccept(display -> {
            if (!display.isDisposed()) display.wake();
        });
    }
}
