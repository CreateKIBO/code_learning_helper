package com.codementor.player;

import org.eclipse.swt.internal.win32.OS;
import org.eclipse.swt.widgets.Shell;

/**
 * The only place that calls Win32 directly. Every method uses functions verified to be exported by the
 * pinned {@code org.eclipse.swt.win32.win32.x86_64:3.126.0} {@code OS} class, and runs on the SWT thread.
 */
final class WindowsWin32 {
    private WindowsWin32() {}

    /**
     * Changes only the z-order band of an existing window: no move, no resize and no activation, so the
     * same Shell, Browser, playback position and keyboard focus are kept.
     */
    static boolean setTopmost(Shell shell, boolean topmost) {
        if (shell == null || shell.isDisposed()) return false;
        long insertAfter = topmost ? OS.HWND_TOPMOST : OS.HWND_NOTOPMOST;
        return OS.SetWindowPos(shell.handle, insertAfter, 0, 0, 0, 0,
                OS.SWP_NOMOVE | OS.SWP_NOSIZE | OS.SWP_NOACTIVATE);
    }

    /** Shows a hidden shell without taking focus away from the IDE editor. */
    static void showWithoutActivating(Shell shell) {
        if (shell == null || shell.isDisposed()) return;
        if (!OS.IsWindowVisible(shell.handle)) OS.ShowWindow(shell.handle, OS.SW_SHOWNOACTIVATE);
    }

    /**
     * True when the foreground window belongs to this IDE process: an IDEA frame, the player Shell, its
     * WebView2 host window or a login popup owned by it. WebView2 renders in a child process, but the
     * top-level window that receives foreground status is always the SWT shell in this process.
     */
    static boolean foregroundInThisProcess() {
        long foreground = OS.GetForegroundWindow();
        if (foreground == 0) return false;
        int[] process = new int[1];
        OS.GetWindowThreadProcessId(foreground, process);
        return process[0] == OS.GetCurrentProcessId();
    }

    /** True when the foreground window is {@code shell} or a window owned by it (for example a login popup). */
    static boolean foregroundBelongsTo(Shell shell) {
        if (shell == null || shell.isDisposed()) return false;
        long window = OS.GetForegroundWindow();
        for (int depth = 0; window != 0 && depth < 8; depth++) {
            if (window == shell.handle) return true;
            long owner = OS.GetWindow(window, OS.GW_OWNER);
            window = owner != 0 ? owner : OS.GetParent(window);
        }
        return false;
    }
}
