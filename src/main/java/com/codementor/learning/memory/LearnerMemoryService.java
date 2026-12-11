package com.codementor.learning.memory;

import com.codementor.settings.CodeMentorSettings;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.util.concurrency.AppExecutorUtil;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The learner's own memory across the course tutor and the code mentor. The shared layer lives in the IDE config
 * directory (a plain file, so settings sync and export never carry it); each project's code anchors live in the
 * IDE system directory under a hash of that project's key.
 */
@Service(Service.Level.APP)
public final class LearnerMemoryService implements Disposable {
    private static final Logger LOG = Logger.getInstance(LearnerMemoryService.class);
    public interface AttachListener {
        void attachChanged(boolean attach);
    }

    private final ExecutorService executor;
    private final LearnerMemoryCore core;
    private final List<AttachListener> attachListeners = new CopyOnWriteArrayList<>();

    public LearnerMemoryService() {
        executor = AppExecutorUtil.createBoundedApplicationPoolExecutor("CodeMentor Learner Memory", 1);
        core = new LearnerMemoryCore(
                PathManager.getConfigDir().resolve("codementor").resolve("learner-memory.json"),
                Path.of(PathManager.getSystemPath(), "codementor", "project-memory"),
                executor,
                AppExecutorUtil.getAppExecutorService(),
                System::currentTimeMillis,
                error -> LOG.warn("学习者记忆读写失败", error));
    }

    public static LearnerMemoryService getInstance() {
        return ApplicationManager.getApplication().getService(LearnerMemoryService.class);
    }

    public LearnerMemoryCore core() {
        return core;
    }

    /** Same key as the project profile: the project's base path, or its name without one. Never stored in clear. */
    public static String projectKey(Project project) {
        String basePath = project.getBasePath();
        return basePath == null || basePath.isBlank() ? project.getName() : basePath;
    }

    // ------------------------------------------------------------------ the one switch

    public boolean isAttachEnabled() {
        return CodeMentorSettings.getInstance().isAttachLearnerMemory();
    }

    /** Changes the global switch; every checkbox showing it follows. */
    public void setAttachEnabled(boolean attach) {
        CodeMentorSettings settings = CodeMentorSettings.getInstance();
        if (settings.isAttachLearnerMemory() == attach) return;
        settings.setAttachLearnerMemory(attach);
        attachListeners.forEach(listener -> listener.attachChanged(attach));
    }

    public void addAttachListener(AttachListener listener) { attachListeners.add(listener); }

    public void removeAttachListener(AttachListener listener) { attachListeners.remove(listener); }

    // ------------------------------------------------------------------ helpers for signal sources

    @Override
    public void dispose() {
        // Let queued writes finish instead of dropping them.
        executor.shutdown();
        try {
            if (!executor.awaitTermination(2, TimeUnit.SECONDS)) executor.shutdownNow();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
