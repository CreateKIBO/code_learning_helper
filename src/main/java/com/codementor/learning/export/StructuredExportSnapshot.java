package com.codementor.learning.export;

import java.util.List;

/** Immutable export payload after privacy filtering. No local paths or project keys. */
public record StructuredExportSnapshot(
        int schemaVersion,
        String exportedAt,
        String scope,
        boolean includeProjectAnchors,
        List<MemoryEntry> learnerMemory,
        List<Course> courses,
        WeakPoints weakPoints) {

    public static final int SCHEMA_VERSION = 1;

    public record MemoryEntry(
            String memoryId,
            String knowledgePoint,
            String patternSummary,
            String status,
            List<String> sources,
            int occurrences,
            int distinctSessions,
            int resolvedStreak,
            List<String> priorAngles,
            List<String> recentQuestions,
            String lastTriggeredAt,
            String courseId,
            List<Anchor> anchors) {}

    public record Anchor(String filePath, String targetName, String issueSummary, String snippet) {}

    public record Course(String courseId, String title, List<Lesson> lessons, List<HandoutMemoryPoint> handoutMemory) {}

    public record Lesson(
            String lessonId,
            String title,
            boolean watched,
            int seconds,
            String notes,
            List<HandoutPoint> handoutPoints) {}

    public record HandoutPoint(String text, String source, String sourceQuote, String codeQuote) {}

    public record HandoutMemoryPoint(String docTitle, int section, String concept, String note, String quote) {}

    public record WeakPoints(
            int reviewedSuggestions,
            int explanationViews,
            int completedVerifications,
            int resolvedVerifications,
            int helpfulFeedback,
            int notHelpfulFeedback,
            int falsePositiveFeedback,
            List<WeakPoint> items) {}

    public record WeakPoint(String knowledgePoint, int occurrences) {}
}
