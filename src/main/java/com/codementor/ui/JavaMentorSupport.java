package com.codementor.ui;

import com.codementor.project.ProjectKnowledgeService;
import com.intellij.openapi.project.Project;

/**
 * Loads {@link ProjectKnowledgeService} only from this class. {@link MentorToolWindowPanel} reaches it after
 * {@code SourceLanguages.javaAvailable()} is true, so a non-Java IDE never initializes the Java scanner.
 */
final class JavaMentorSupport implements MentorKnowledgeSession {
    private final Project project;
    private final ProjectKnowledgeService service;
    private final ProjectKnowledgeService.Listener listener;

    private JavaMentorSupport(Project project, Runnable onChange) {
        this.project = project;
        this.service = ProjectKnowledgeService.getInstance(project);
        this.listener = onChange::run;
        service.addListener(listener);
        service.warmUp();
    }

    static MentorKnowledgeSession open(Project project, Runnable onChange) {
        return new JavaMentorSupport(project, onChange);
    }

    @Override
    public String statusText() {
        return service.statusText();
    }

    @Override
    public void openManager() {
        if (!project.isDisposed()) ProjectKnowledgeDialogs.manage(project);
    }

    @Override
    public void dispose() {
        service.removeListener(listener);
    }
}
