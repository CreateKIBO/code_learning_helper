package com.codementor.course;

import com.codementor.course.CourseData.CourseView;
import com.codementor.course.CourseData.LessonView;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * One course's question memory: every question the learner asked in that course's 「问答」, across all of its
 * lessons, with repeats of the same question merged into one entry and counted.
 *
 * <p>The memory is derived from the lessons' {@code conversation.json}, which stays the only record of the
 * questions and answers; it can always be rebuilt from them. It is kept next to them as
 * {@code <course dir>/question-memory.json}, so removing the course removes it too.
 *
 * <p>Pure logic without locking; {@link CourseLibraryCore} owns the mutable {@link Data} under its lock.
 */
public final class CourseQuestionMemory {
    static final String FILE = "question-memory.json";
    static final int VERSION = 1;
    /** Entries kept per course. Beyond this, one-off questions asked longest ago are dropped first. */
    public static final int MAX_ENTRIES = 200;
    static final int MAX_LESSONS = 20;
    static final int MAX_VARIANTS = 3;
    static final int MAX_QUESTION_CHARS = 300;
    /** Asked this many times or more: the learner keeps coming back to it, so it needs more practice. */
    public static final int PRACTICE_THRESHOLD = 2;
    /** Bigram overlap at or above which two questions are the same question in other words. */
    static final double SAME = 0.72;
    /** Overlap at or above which an earlier question is worth mentioning to the tutor as related. */
    static final double RELATED = 0.45;
    static final int MAX_HINTS = 3;

    /** Greetings and particles that do not change what is being asked. */
    private static final String[] FILLERS = {"请问", "老师", "导师", "您好", "你好", "谢谢", "麻烦", "请教", "一下",
            "吗", "呢", "啊", "呀", "吧", "嘛"};
    private static final Comparator<EntryView> DISPLAY_ORDER = Comparator
            .comparing(EntryView::needsPractice).reversed()
            .thenComparing(Comparator.comparingInt(EntryView::count).reversed())
            .thenComparing(Comparator.comparingLong(EntryView::lastAt).reversed());

    private CourseQuestionMemory() {}

    // ------------------------------------------------------------------ stored form ({@code question-memory.json})

    static final class Data {
        public int version = VERSION;
        public List<Entry> entries = new ArrayList<>();

        void normalize() {
            if (entries == null) entries = new ArrayList<>();
            entries.removeIf(entry -> entry == null || entry.question == null || entry.question.isBlank());
            for (Entry entry : entries) {
                if (entry.variants == null) entry.variants = new ArrayList<>();
                if (entry.lessons == null) entry.lessons = new ArrayList<>();
                entry.variants.removeIf(item -> item == null || item.isBlank());
                entry.lessons.removeIf(item -> item == null || item.isBlank());
                entry.count = Math.max(1, entry.count);
            }
            while (entries.size() > MAX_ENTRIES) entries.remove(evictionCandidate(entries));
        }
    }

    static final class Entry {
        /** The wording the first time it was asked; what the 「记忆」 tab shows. */
        public String question = "";
        /** Other wordings of the same question, used for matching later repeats. */
        public List<String> variants = new ArrayList<>();
        public int count;
        /** Lesson IDs where it was asked, most recent last. */
        public List<String> lessons = new ArrayList<>();
        public long firstAt;
        public long lastAt;
        /** Comparison keys of the wording and its variants; not stored, rebuilt on first use. */
        transient List<Key> keys;

        List<Key> keys() {
            if (keys == null) {
                keys = new ArrayList<>(1 + variants.size());
                keys.add(Key.of(question));
                for (String variant : variants) keys.add(Key.of(variant));
            }
            return keys;
        }
    }

    /** A comparison key with its character pairs, computed once per wording. */
    record Key(String text, Set<String> grams) {
        static Key of(String question) {
            String key = key(question);
            return new Key(key, bigrams(key));
        }
    }

    // ------------------------------------------------------------------ immutable views

    public record EntryView(String question, int count, List<String> lessonIds, long firstAt, long lastAt) {
        public boolean needsPractice() { return count >= PRACTICE_THRESHOLD; }
    }

    /** A course's memory, entries needing practice first, then by how often and how recently they were asked. */
    public record View(String courseId, List<EntryView> entries) {
        public int practiceCount() {
            int n = 0;
            for (EntryView entry : entries) if (entry.needsPractice()) n++;
            return n;
        }

        public int askedCount() {
            int n = 0;
            for (EntryView entry : entries) n += entry.count();
            return n;
        }
    }

    /** An earlier question related to the one being asked now. */
    public record Match(EntryView entry, boolean same, double score) {}

    static View view(String courseId, Data data) {
        List<EntryView> entries = new ArrayList<>(data.entries.size());
        for (Entry entry : data.entries) {
            entries.add(new EntryView(entry.question, entry.count, List.copyOf(entry.lessons), entry.firstAt, entry.lastAt));
        }
        entries.sort(DISPLAY_ORDER);
        return new View(courseId, List.copyOf(entries));
    }

    // ------------------------------------------------------------------ recording

    /** Adds one asked question: merged into the entry it repeats, or a new entry. */
    static void record(Data data, String lessonId, String question, long at) {
        String text = clip(question == null ? "" : question.strip());
        Key key = Key.of(text);
        if (key.text().isEmpty()) return;
        Entry best = null;
        double bestScore = 0;
        for (Entry entry : data.entries) {
            double score = 0;
            for (Key known : entry.keys()) score = Math.max(score, similarity(key, known));
            if (score > bestScore) {
                best = entry;
                bestScore = score;
            }
        }
        if (best == null || bestScore < SAME) {
            Entry entry = new Entry();
            entry.question = text;
            entry.count = 1;
            entry.lessons.add(lessonId);
            entry.firstAt = at;
            entry.lastAt = at;
            data.entries.add(entry);
            if (data.entries.size() > MAX_ENTRIES) data.entries.remove(evictionCandidate(data.entries));
            return;
        }
        best.count++;
        best.lastAt = Math.max(best.lastAt, at);
        best.lessons.remove(lessonId);
        best.lessons.add(lessonId);
        while (best.lessons.size() > MAX_LESSONS) best.lessons.remove(0);
        if (bestScore < 1 && best.variants.size() < MAX_VARIANTS) {
            best.variants.add(text);
            best.keys = null;
        }
    }

    /** One-off questions asked longest ago go first; repeated ones only when nothing else is left. */
    private static Entry evictionCandidate(List<Entry> entries) {
        Entry candidate = null;
        for (Entry entry : entries) {
            if (candidate == null) {
                candidate = entry;
                continue;
            }
            boolean once = entry.count < PRACTICE_THRESHOLD;
            boolean candidateOnce = candidate.count < PRACTICE_THRESHOLD;
            if (once && !candidateOnce || once == candidateOnce && entry.lastAt < candidate.lastAt) candidate = entry;
        }
        return candidate;
    }

    // ------------------------------------------------------------------ matching

    /** Earlier questions related to {@code question}, the closest first; at most {@code limit}. */
    public static List<Match> related(View view, String question, int limit) {
        Key key = Key.of(clip(question == null ? "" : question.strip()));
        List<Match> matches = new ArrayList<>();
        if (view == null || key.text().isEmpty()) return matches;
        for (EntryView entry : view.entries()) {
            double score = similarity(key, Key.of(entry.question()));
            if (score >= RELATED) matches.add(new Match(entry, score >= SAME, score));
        }
        matches.sort(Comparator.comparingDouble(Match::score).reversed()
                .thenComparing(match -> !match.entry().needsPractice()));
        return matches.size() > limit ? new ArrayList<>(matches.subList(0, limit)) : matches;
    }

    /** Whether two wordings are the same question by the memory's own rule (used to avoid repeating it). */
    public static boolean sameQuestion(String a, String b) {
        Key first = Key.of(clip(a == null ? "" : a.strip()));
        Key second = Key.of(clip(b == null ? "" : b.strip()));
        return similarity(first, second) >= SAME;
    }

    /**
     * The few memory entries the tutor gets with a question, or {@code null} when the course's memory has not
     * been read (the request is then sent as before, without {@code course_memory}).
     */
    public static List<CourseTutor.MemoryHint> hints(View view, CourseView course, String question) {
        if (view == null) return null;
        List<CourseTutor.MemoryHint> hints = new ArrayList<>();
        for (Match match : related(view, question, MAX_HINTS)) {
            List<String> lessons = new ArrayList<>();
            List<String> ids = match.entry().lessonIds();
            for (int i = ids.size() - 1; i >= 0 && lessons.size() < 3; i--) {
                String label = lessonLabel(course, ids.get(i));
                if (label != null) lessons.add(label);
            }
            hints.add(new CourseTutor.MemoryHint(match.entry().question(), match.entry().count(), lessons,
                    match.entry().needsPractice(), match.same()));
        }
        return hints;
    }

    /** 「第 3 集 数组」, or {@code null} for a lesson the course no longer lists. */
    public static String lessonLabel(CourseView course, String lessonId) {
        if (course == null) return null;
        int index = course.indexOf(lessonId);
        if (index < 0) return null;
        LessonView lesson = course.lessons().get(index);
        String title = lesson.title() == null ? "" : lesson.title().strip();
        return "第 " + (index + 1) + " 集" + (title.isEmpty() ? "" : " " + title);
    }

    /**
     * Comparison key: width/case folded, greetings and particles removed, only letters and digits kept, so
     * 「请问老师，for 循环为什么会越界？」 and 「for循环为什么会越界」 are the same text.
     */
    static String key(String text) {
        if (text == null || text.isBlank()) return "";
        String folded = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        for (String filler : FILLERS) folded = folded.replace(filler, "");
        StringBuilder key = new StringBuilder(Math.min(folded.length(), MAX_QUESTION_CHARS));
        folded.codePoints().filter(Character::isLetterOrDigit).limit(MAX_QUESTION_CHARS).forEach(key::appendCodePoint);
        return key.toString();
    }

    /**
     * 1 for equal keys; otherwise the Dice overlap of their character pairs. A short question contained in a
     * longer one counts as the same only when it is most of it, so 「数组越界」 does not swallow every
     * question that mentions arrays.
     */
    static double similarity(String a, String b) {
        return similarity(new Key(a, bigrams(a)), new Key(b, bigrams(b)));
    }

    private static double similarity(Key first, Key second) {
        String a = first.text();
        String b = second.text();
        if (a.isEmpty() || b.isEmpty()) return 0;
        if (a.equals(b)) return 1;
        String shorter = a.length() <= b.length() ? a : b;
        String longer = shorter == a ? b : a;
        double dice = dice(first.grams(), second.grams());
        if (shorter.codePointCount(0, shorter.length()) >= 6 && longer.contains(shorter)
                && shorter.length() >= longer.length() * 0.75) {
            return Math.max(SAME, dice);
        }
        return dice;
    }

    private static double dice(Set<String> left, Set<String> right) {
        if (left.isEmpty() || right.isEmpty()) return 0;
        int common = 0;
        for (String pair : left) if (right.contains(pair)) common++;
        return 2.0 * common / (left.size() + right.size());
    }

    private static Set<String> bigrams(String text) {
        int[] points = text.codePoints().toArray();
        Set<String> pairs = new HashSet<>();
        for (int i = 0; i + 1 < points.length; i++) pairs.add(new String(points, i, 2));
        return pairs;
    }

    private static String clip(String text) {
        if (text.length() <= MAX_QUESTION_CHARS) return text;
        int end = MAX_QUESTION_CHARS - 1;
        if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end) + "…";
    }
}
