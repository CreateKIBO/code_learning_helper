package com.codementor.player;

import com.intellij.ide.AppLifecycleListener;
import com.intellij.openapi.application.ApplicationManager;
import org.jetbrains.annotations.NotNull;

/** Closes the player while the EDT still runs, so its last position and notes are handed over and saved. */
public final class PlayerLifecycleListener implements AppLifecycleListener {
    @Override
    public void appWillBeClosed(boolean isRestart) {
        CoursePlayerService service = ApplicationManager.getApplication().getServiceIfCreated(CoursePlayerService.class);
        if (service != null) service.close();
    }
}
