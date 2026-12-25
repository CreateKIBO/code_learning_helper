package com.codementor.learning.export;

/** What one local export includes. Project anchors stay off unless the learner opts in. */
public record StructuredExportOptions(
        Format format,
        Scope scope,
        String currentCourseId,
        boolean includeProjectAnchors) {

    public enum Format { JSON, MARKDOWN, BOTH }

    public enum Scope { CURRENT_COURSE, ALL_COURSES, MEMORY_ONLY }

    public StructuredExportOptions {
        if (format == null) format = Format.BOTH;
        if (scope == null) scope = Scope.ALL_COURSES;
        if (currentCourseId == null) currentCourseId = "";
    }

    public boolean includesCourses() {
        return scope != Scope.MEMORY_ONLY;
    }
}
