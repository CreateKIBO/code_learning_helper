package com.codementor.player;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.project.DumbAware;
import org.jetbrains.annotations.NotNull;

/**
 * Global player commands, configurable in Keymap. They act on the one IDE-wide player and only post to
 * its UI thread, so the editor keeps keyboard focus. The project in the action context becomes the
 * target for selected-code capture; it does not become the player's owner.
 */
public final class PlayerActions {
    private PlayerActions() {}

    abstract static class Base extends AnAction implements DumbAware {
        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.EDT;
        }

        @Override
        public void update(@NotNull AnActionEvent event) {
            event.getPresentation().setEnabled(CoursePlayerService.getInstance().isOpen());
        }

        @Override
        public void actionPerformed(@NotNull AnActionEvent event) {
            CoursePlayerService service = CoursePlayerService.getInstance();
            service.rememberEditor(event.getProject(), event.getData(CommonDataKeys.EDITOR));
            perform(service);
        }

        abstract void perform(CoursePlayerService service);
    }

    public static final class TogglePlay extends Base {
        @Override void perform(CoursePlayerService service) { service.togglePlay(); }
    }

    public static final class SeekBack extends Base {
        @Override void perform(CoursePlayerService service) { service.seekBy(-5); }
    }

    public static final class SeekForward extends Base {
        @Override void perform(CoursePlayerService service) { service.seekBy(5); }
    }

    public static final class ToggleNotes extends Base {
        @Override void perform(CoursePlayerService service) { service.toggleNotes(); }
    }

    public static final class ToggleWindow extends Base {
        @Override void perform(CoursePlayerService service) { service.toggleVisible(); }
    }
}
