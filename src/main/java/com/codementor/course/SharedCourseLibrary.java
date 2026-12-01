package com.codementor.course;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.util.concurrency.AppExecutorUtil;

import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The IDE-wide course library. Large content lives in {@code <config>/codementor/courses/}, outside
 * workspace.xml, application component XML and the system/cache directory; it does not roam.
 * Listener callbacks arrive on the EDT.
 */
@Service(Service.Level.APP)
public final class SharedCourseLibrary implements Disposable {
    private static final Logger LOG = Logger.getInstance(SharedCourseLibrary.class);
    private final ExecutorService io = AppExecutorUtil.createBoundedApplicationPoolExecutor("CodeMentor Course Library", 1);
    private final CourseLibraryCore core;

    public SharedCourseLibrary() {
        core = new CourseLibraryCore(storageRoot(), io,
                action -> ApplicationManager.getApplication().invokeLater(action, ModalityState.any()),
                System::currentTimeMillis,
                error -> LOG.warn("Course library storage error", error));
        core.load();
    }

    public static Path storageRoot() {
        return PathManager.getConfigDir().resolve("codementor").resolve("courses");
    }

    public static CourseLibraryCore getInstance() {
        return ApplicationManager.getApplication().getService(SharedCourseLibrary.class).core;
    }

    @Override
    public void dispose() {
        // Writes were accepted before shutdown; give the storage thread a bounded chance to finish them.
        try {
            core.flush().get(3, TimeUnit.SECONDS);
        } catch (Exception error) {
            LOG.warn("Course library writes did not finish before shutdown", error);
        }
    }
}
