package com.codementor.course;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.startup.ProjectActivity;
import kotlin.Unit;
import kotlin.coroutines.Continuation;
import org.jetbrains.annotations.NotNull;

/**
 * Moves a pre-1.6 workspace's course records into the shared library the first time the project opens.
 *
 * <p>Order: the shared library writes merged content, then the catalogue with this project's journal
 * entry. Only after that completes are this project's exercise records copied into
 * {@link ProjectCourseState} and the legacy component cleared; both live in workspace.xml, so the IDE
 * saves them together. A failure at any step leaves the legacy data in place for the next opening.
 */
public final class MigrateCourseLibraryActivity implements ProjectActivity {
    private static final Logger LOG = Logger.getInstance(MigrateCourseLibraryActivity.class);

    @Override
    public Object execute(@NotNull Project project, @NotNull Continuation<? super Unit> continuation) {
        CourseLibraryCore core = SharedCourseLibrary.getInstance();
        core.whenLoaded().thenRun(() -> onEdt(project, () -> migrate(project, core)));
        return Unit.INSTANCE;
    }

    static void migrate(Project project, CourseLibraryCore core) {
        ProjectCourseState local = ProjectCourseState.getInstance(project);
        local.prune(core.tombstones());
        LegacyCourseLibrary legacy = project.getService(LegacyCourseLibrary.class);
        if (legacy.isEmpty()) return;
        LegacyCourseLibrary.Snapshot snapshot = legacy.snapshot();
        core.migrateLegacy(project.getLocationHash(), project.getName(), snapshot).thenAccept(result -> onEdt(project, () -> {
            if (result.status() == CourseLibraryCore.MigrationStatus.FAILED) {
                LOG.warn("Course migration will be retried next time the project opens", result.error());
                return;
            }
            local.importLegacy(snapshot, result.renamed(), result.skippedDeleted(), System.currentTimeMillis());
            legacy.clear();
        }));
    }

    private static void onEdt(Project project, Runnable action) {
        ApplicationManager.getApplication().invokeLater(action, ModalityState.NON_MODAL,
                ignored -> project.isDisposed());
    }
}
