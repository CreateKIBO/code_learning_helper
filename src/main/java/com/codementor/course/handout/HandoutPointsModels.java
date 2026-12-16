package com.codementor.course.handout;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code <courseKey>/handout-points.json}: each lesson's generated learning points, the handout fingerprint they
 * were made from and how much of the handouts was sent. Objective course material, kept apart from the
 * learner's own memory. Mutable for Gson; only changed on the course library's storage thread.
 */
public final class HandoutPointsModels {
    public static final int VERSION = 1;

    private HandoutPointsModels() {}

    public static final class File {
        public int version = VERSION;
        public Map<String, LessonPoints> lessons = new LinkedHashMap<>();

        public void normalize() {
            if (lessons == null) lessons = new LinkedHashMap<>();
            lessons.entrySet().removeIf(entry -> entry.getKey() == null || entry.getKey().isBlank()
                    || entry.getValue() == null);
            lessons.values().forEach(LessonPoints::normalize);
            lessons.entrySet().removeIf(entry -> entry.getValue().points.isEmpty());
        }
    }

    public static final class LessonPoints {
        /** The lesson's handout fingerprint when these points were made; another value means 「待更新」. */
        public String lessonHash = "";
        public String inputHash = "";
        public int promptVersion;
        public int sectionsSent;
        public int sectionsTotal;
        public long generatedAt;
        public List<StoredPoint> points = new ArrayList<>();

        void normalize() {
            if (lessonHash == null) lessonHash = "";
            if (inputHash == null) inputHash = "";
            if (points == null) points = new ArrayList<>();
            points.removeIf(point -> point == null || point.text == null || point.text.isBlank());
            points.forEach(StoredPoint::normalize);
            if (points.size() > HandoutPoints.MAX_POINTS) points = new ArrayList<>(points.subList(0, HandoutPoints.MAX_POINTS));
        }
    }

    public static final class StoredPoint {
        public String text = "";
        public String docKey = "";
        public String sectionId = "";
        /** 「《第3章 数组》第 5 页」. */
        public String source = "";
        public String sourceQuote = "";
        public String codeQuote = "";

        void normalize() {
            if (docKey == null) docKey = "";
            if (sectionId == null) sectionId = "";
            if (source == null) source = "";
            if (sourceQuote == null) sourceQuote = "";
            if (codeQuote == null) codeQuote = "";
        }

        public static StoredPoint of(HandoutPoints.Point point) {
            StoredPoint stored = new StoredPoint();
            stored.text = point.text();
            stored.docKey = point.docKey();
            stored.sectionId = point.sectionId();
            stored.source = point.source();
            stored.sourceQuote = point.sourceQuote();
            stored.codeQuote = point.codeQuote();
            return stored;
        }
    }
}
