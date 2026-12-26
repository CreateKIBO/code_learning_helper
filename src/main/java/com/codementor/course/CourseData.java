package com.codementor.course;

import java.util.ArrayList;
import java.util.List;

/**
 * Serialized shapes of the shared course library. Instances are mutable and are only touched by
 * {@link CourseLibraryCore} under its lock; UI code receives the immutable views at the bottom.
 */
public final class CourseData {
    private CourseData() {}

    /** {@code catalog.json}: identities, lesson order, progress and the migration journal. */
    public static final class Catalog {
        public int version = 1;
        public List<Course> courses = new ArrayList<>();
        public List<Tombstone> tombstones = new ArrayList<>();
        public List<Migration> migrations = new ArrayList<>();
        public List<ResumeChoice> resumeChoices = new ArrayList<>();

        void normalize() {
            if (courses == null) courses = new ArrayList<>();
            if (tombstones == null) tombstones = new ArrayList<>();
            if (migrations == null) migrations = new ArrayList<>();
            if (resumeChoices == null) resumeChoices = new ArrayList<>();
            courses.removeIf(course -> course == null || course.id == null || course.id.isBlank());
            courses.forEach(Course::normalize);
            tombstones.removeIf(item -> item == null || item.courseId == null);
            migrations.removeIf(item -> item == null || item.projectKey == null);
            resumeChoices.removeIf(item -> item == null || item.courseId == null || item.options == null);
        }

        /** Structural copy taken under the library lock so JSON serialization can run unlocked. */
        Catalog copyForWrite() {
            Catalog copy = new Catalog();
            copy.version = version;
            copy.courses = new ArrayList<>(courses.size());
            for (Course course : courses) copy.courses.add(course.copyForWrite());
            copy.tombstones = new ArrayList<>(tombstones.size());
            for (Tombstone item : tombstones) copy.tombstones.add(new Tombstone(item.courseId, item.deletedAt));
            copy.migrations = new ArrayList<>(migrations.size());
            for (Migration item : migrations) {
                Migration m = new Migration();
                m.projectKey = item.projectKey;
                m.projectName = item.projectName;
                m.completedAt = item.completedAt;
                copy.migrations.add(m);
            }
            copy.resumeChoices = new ArrayList<>(resumeChoices.size());
            for (ResumeChoice choice : resumeChoices) {
                ResumeChoice c = new ResumeChoice();
                c.courseId = choice.courseId;
                c.options = new ArrayList<>(choice.options.size());
                for (ResumeOption opt : choice.options) {
                    c.options.add(new ResumeOption(opt.lessonId, opt.lessonTitle, opt.seconds, opt.origin));
                }
                copy.resumeChoices.add(c);
            }
            return copy;
        }
    }

    public static final class Course {
        public String id = "";
        public String title = "";
        public boolean customTitle;
        /** Course IDs under which older workspaces stored this course. */
        public List<String> aliases = new ArrayList<>();
        public String resumeLesson = "";
        /** True while the resume point came only from a pre-1.6 workspace and has no newer playback. */
        public boolean resumeFromLegacy;
        public String resumeOrigin = "";
        /** Optional root folder for folder-imported local courses, used by refresh. */
        public String sourceRoot = "";
        public boolean recursive = true;
        public List<Lesson> lessons = new ArrayList<>();

        public Course() {}

        public Course(String id, String title) {
            this.id = id;
            this.title = title;
        }

        void normalize() {
            if (title == null) title = "";
            if (aliases == null) aliases = new ArrayList<>();
            if (resumeLesson == null) resumeLesson = "";
            if (resumeOrigin == null) resumeOrigin = "";
            if (sourceRoot == null) sourceRoot = "";
            if (lessons == null) lessons = new ArrayList<>();
            lessons.removeIf(lesson -> lesson == null || lesson.video == null);
            lessons.forEach(Lesson::normalize);
        }

        Lesson lesson(String lessonId) {
            for (Lesson lesson : lessons) if (lesson.id().equals(lessonId)) return lesson;
            return null;
        }

        Course copyForWrite() {
            Course copy = new Course(id, title);
            copy.customTitle = customTitle;
            copy.aliases = new ArrayList<>(aliases);
            copy.resumeLesson = resumeLesson;
            copy.resumeFromLegacy = resumeFromLegacy;
            copy.resumeOrigin = resumeOrigin;
            copy.sourceRoot = sourceRoot;
            copy.recursive = recursive;
            copy.lessons = new ArrayList<>(lessons.size());
            for (Lesson lesson : lessons) copy.lessons.add(lesson.copyForWrite());
            return copy;
        }

        @Override
        public String toString() { return title; }
    }

    public static final class Lesson {
        public String video = "";
        public long cid;
        public int part = 1;
        public String title = "";
        public int seconds;
        public boolean watched;
        public String materialHash = "";
        /** Fingerprint of the handouts covering this lesson; empty when none do. Part of the material fingerprint. */
        public String handoutHash = "";
        /** Local absolute video file path for local-video lessons; empty for Bilibili lessons. */
        public String localPath = "";
        /** Optional sibling or manually imported local subtitle file path (.srt / .vtt). */
        public String subtitlePath = "";
        private transient String cachedCombinedMaterialHash;
        private transient String cachedMaterialInput;
        private transient String cachedHandoutInput;

        public Lesson() {}

        public Lesson(String video, long cid, int part, String title) {
            this.video = video;
            this.cid = cid;
            this.part = part;
            this.title = title;
        }

        public static Lesson local(String video, int part, String title, String localPath, String subtitlePath) {
            Lesson lesson = new Lesson(video, 0, part, title);
            lesson.localPath = localPath == null ? "" : localPath;
            lesson.subtitlePath = subtitlePath == null ? "" : subtitlePath;
            return lesson;
        }

        public String id() { return CourseIds.lessonId(video, part); }

        public boolean isLocal() { return localPath != null && !localPath.isBlank(); }

        void normalize() {
            if (title == null) title = "";
            if (materialHash == null) materialHash = "";
            if (handoutHash == null) handoutHash = "";
            if (localPath == null) localPath = "";
            if (subtitlePath == null) subtitlePath = "";
            if (part < 1) part = 1;
            if (seconds < 0) seconds = 0;
        }

        String combinedMaterialHash() {
            String mat = materialHash == null ? "" : materialHash;
            String hand = handoutHash == null ? "" : handoutHash;
            if (cachedCombinedMaterialHash != null
                    && mat.equals(cachedMaterialInput)
                    && hand.equals(cachedHandoutInput)) {
                return cachedCombinedMaterialHash;
            }
            String combined = CourseIds.withHandouts(mat, hand);
            cachedMaterialInput = mat;
            cachedHandoutInput = hand;
            cachedCombinedMaterialHash = combined;
            return combined;
        }

        Lesson copyForWrite() {
            Lesson copy = new Lesson(video, cid, part, title);
            copy.seconds = seconds;
            copy.watched = watched;
            copy.materialHash = materialHash;
            copy.handoutHash = handoutHash;
            copy.localPath = localPath;
            copy.subtitlePath = subtitlePath;
            return copy;
        }
    }

    public static final class Tombstone {
        public String courseId = "";
        public long deletedAt;

        public Tombstone() {}

        Tombstone(String courseId, long deletedAt) {
            this.courseId = courseId;
            this.deletedAt = deletedAt;
        }
    }

    public static final class Migration {
        public String projectKey = "";
        public String projectName = "";
        public long completedAt;
    }

    public static final class ResumeChoice {
        public String courseId = "";
        public List<ResumeOption> options = new ArrayList<>();
    }

    public static final class ResumeOption {
        public String lessonId = "";
        public String lessonTitle = "";
        public int seconds;
        public String origin = "";

        public ResumeOption() {}

        ResumeOption(String lessonId, String lessonTitle, int seconds, String origin) {
            this.lessonId = lessonId;
            this.lessonTitle = lessonTitle;
            this.seconds = seconds;
            this.origin = origin;
        }

        boolean same(ResumeOption other) {
            return lessonId.equals(other.lessonId) && seconds == other.seconds;
        }
    }

    // ---- Immutable views handed to UI code ----

    /**
     * {@code materialHash} already includes the lesson's handouts ({@link CourseIds#withHandouts}); it is what
     * exercise reports compare against. {@code handoutHash} is empty when no handout covers the lesson.
     */
    public record LessonView(String id, String video, long cid, int part, String title, int seconds,
                             boolean watched, String materialHash, String localPath, String subtitlePath,
                             String handoutHash) {
        public LessonView(String id, String video, long cid, int part, String title, int seconds,
                          boolean watched, String materialHash) {
            this(id, video, cid, part, title, seconds, watched, materialHash, "", "", "");
        }

        public LessonView(String id, String video, long cid, int part, String title, int seconds,
                          boolean watched, String materialHash, String localPath, String subtitlePath) {
            this(id, video, cid, part, title, seconds, watched, materialHash, localPath, subtitlePath, "");
        }

        public boolean hasHandouts() { return handoutHash != null && !handoutHash.isEmpty(); }

        public boolean isLocal() { return localPath != null && !localPath.isBlank(); }

        static LessonView of(Lesson lesson) {
            return new LessonView(lesson.id(), lesson.video, lesson.cid, lesson.part, lesson.title,
                    lesson.seconds, lesson.watched, lesson.combinedMaterialHash(),
                    lesson.localPath, lesson.subtitlePath, lesson.handoutHash);
        }
    }

    /** The course selector needs no lesson snapshots or material fingerprints. */
    public record CourseChoice(String id, String title) {
        @Override public String toString() { return title; }
    }

    public record CourseView(String id, String title, String resumeLessonId, List<LessonView> lessons,
                             String sourceRoot, boolean recursive) {
        public CourseView(String id, String title, String resumeLessonId, List<LessonView> lessons) {
            this(id, title, resumeLessonId, lessons, "", true);
        }

        public boolean isLocal() {
            return CourseIds.isLocalCourse(id) || lessons.stream().anyMatch(LessonView::isLocal);
        }

        static CourseView of(Course course) {
            return new CourseView(course.id, course.title, course.resumeLesson,
                    course.lessons.stream().map(LessonView::of).toList(), course.sourceRoot, course.recursive);
        }

        public LessonView lesson(String lessonId) {
            for (LessonView lesson : lessons) if (lesson.id().equals(lessonId)) return lesson;
            return null;
        }

        public int indexOf(String lessonId) {
            for (int i = 0; i < lessons.size(); i++) if (lessons.get(i).id().equals(lessonId)) return i;
            return -1;
        }

        /** The resume lesson, or the first lesson when none was recorded. */
        public LessonView resumeLesson() {
            LessonView resume = lesson(resumeLessonId);
            return resume != null || lessons.isEmpty() ? resume : lessons.get(0);
        }

        @Override
        public String toString() { return title; }
    }

    public record ResumeOptionView(String lessonId, String lessonTitle, int seconds, String origin) {}

    public record ResumeChoiceView(String courseId, String courseTitle, List<ResumeOptionView> options) {}
}
