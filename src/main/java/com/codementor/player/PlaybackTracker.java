package com.codementor.player;

/**
 * Pure playback bookkeeping for one player session. Confined to the EDT by {@link CoursePlayerService}.
 *
 * <p>Samples carry the generation of the page load that produced them; anything from an older
 * generation, without a usable time, or from a different video is ignored, so a stale callback or a
 * missing media element can never move the resume point back to zero.
 */
public final class PlaybackTracker {
    public static final long PERSIST_INTERVAL_MS = 15_000;
    public static final long FRESH_SAMPLE_MS = 4_000;
    static final double MAX_MEDIA_SECONDS = 48 * 3600;

    public enum Mode { RESUME, EVIDENCE }

    public record Target(String courseId, String lessonId, String video, int part, Mode mode, int startSeconds) {}

    public record Persist(String courseId, String lessonId, int seconds) {}

    public enum Outcome { STALE, IGNORED, OTHER_VIDEO, OTHER_PART, ACCEPTED }

    public record Result(Outcome outcome, Persist persist, int part) {}

    private long generation;
    private Target target;
    private int latestSeconds = -1;
    private long latestAt;
    private boolean paused = true;
    private int lastPersisted = -1;
    private long lastPersistAt;

    /** Starts tracking a newly loaded page; returns the generation the page must report with. */
    public long begin(Target next, long now) {
        target = next;
        generation++;
        latestSeconds = -1;
        latestAt = 0;
        paused = true;
        lastPersisted = -1;
        lastPersistAt = now;
        return generation;
    }

    public long generation() { return generation; }

    public Target target() { return target; }

    public boolean paused() { return paused; }

    public Result accept(long sampleGeneration, String kind, double seconds, String video, int part, long now) {
        if (target == null || sampleGeneration != generation) return new Result(Outcome.STALE, null, 0);
        if (!("playing".equals(kind) || "paused".equals(kind)) || Double.isNaN(seconds) || seconds < 1
                || seconds > MAX_MEDIA_SECONDS) {
            return new Result(Outcome.IGNORED, null, 0);
        }
        if (video != null && !video.isEmpty() && !video.equals(target.video())) return new Result(Outcome.OTHER_VIDEO, null, 0);
        if (part > 0 && part != target.part()) return new Result(Outcome.OTHER_PART, null, part);
        latestSeconds = (int) seconds;
        latestAt = now;
        boolean nowPaused = "paused".equals(kind);
        boolean becamePaused = nowPaused && !paused;
        paused = nowPaused;
        Persist persist = null;
        if (target.mode() == Mode.RESUME && (becamePaused || now - lastPersistAt >= PERSIST_INTERVAL_MS)) {
            persist = take(now);
        }
        return new Result(Outcome.ACCEPTED, persist, part);
    }

    /** Position to save on pause, lesson switch or close; never a reading from evidence review. */
    public Persist flush(long now) {
        if (target == null || target.mode() != Mode.RESUME) return null;
        return take(now);
    }

    private Persist take(long now) {
        lastPersistAt = now;
        if (latestSeconds < 1 || latestSeconds == lastPersisted) return null;
        lastPersisted = latestSeconds;
        return new Persist(target.courseId(), target.lessonId(), latestSeconds);
    }

    /** The current media time if a sample arrived recently, otherwise -1. */
    public int currentSeconds(long now) {
        return latestSeconds >= 0 && now - latestAt <= FRESH_SAMPLE_MS ? latestSeconds : -1;
    }

    /** Latest valid time regardless of age (used when reopening the same lesson). */
    public int latestSeconds() { return latestSeconds; }

    /** After the page switched part within the same video to a lesson the course knows. */
    public void retarget(Target next) {
        target = next;
        latestSeconds = -1;
        lastPersisted = -1;
    }

    /**
     * The learner set the position by hand and the page was sought there. It is already saved, so the
     * next flush must not write back the old playing position before a new sample arrives.
     */
    public void movedTo(int seconds, long now) {
        if (target == null || seconds < 0) return;
        latestSeconds = seconds;
        latestAt = now;
        lastPersisted = seconds;
        lastPersistAt = now;
    }

    public void end() {
        target = null;
        generation++;
    }
}
