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
    /** The end counts from this far before the real end (credits, the player stopping a moment early). */
    static final double END_WINDOW_MIN_SECONDS = 3;
    static final double END_WINDOW_MAX_SECONDS = 20;
    static final double END_WINDOW_SHARE = 0.02;
    /** Share of the stretch from where this viewing started to the end that must really have been played. */
    static final double COVERAGE_SHARE = 0.8;
    /** At least this much real playing, or half of a shorter video, so a jump to just before the end never counts. */
    static final double MIN_PLAYED_SECONDS = 60;
    /** Fastest playback speed counted as watching; a bigger jump between two samples is a seek. */
    static final double MAX_SPEED = 3;
    static final double SAMPLE_SLACK_SECONDS = 1.5;
    /** Until this much was really played, a jump moves where this viewing counts from. */
    static final double SETTLING_SECONDS = 10;

    public enum Mode { RESUME, EVIDENCE }

    public record Target(String courseId, String lessonId, String video, int part, Mode mode, int startSeconds) {}

    public record Persist(String courseId, String lessonId, int seconds) {}

    public enum Outcome { STALE, IGNORED, OTHER_VIDEO, OTHER_PART, ACCEPTED }

    /** The lesson was played through to its end in this viewing; the caller marks it as watched. */
    public record Completed(String courseId, String lessonId) {}

    public record Result(Outcome outcome, Persist persist, int part, Completed completed) {
        public Result(Outcome outcome, Persist persist, int part) {
            this(outcome, persist, part, null);
        }
    }

    private long generation;
    private Target target;
    private int latestSeconds = -1;
    private long latestAt;
    private boolean paused = true;
    private int lastPersisted = -1;
    private long lastPersistAt;
    // Watching to the end, for this viewing of this lesson only.
    private double playedSeconds;
    private double startedAt = -1;
    private double lastPosition = -1;
    private long lastPositionAt;
    private boolean lastWasPlaying;
    /** Completed once already in this viewing: another completion needs the whole video played again. */
    private boolean completedInViewing;

    /** Starts tracking a newly loaded page; returns the generation the page must report with. */
    public long begin(Target next, long now) {
        target = next;
        generation++;
        latestSeconds = -1;
        latestAt = 0;
        paused = true;
        lastPersisted = -1;
        lastPersistAt = now;
        resetWatching();
        completedInViewing = false;
        return generation;
    }

    public long generation() { return generation; }

    public Target target() { return target; }

    public boolean paused() { return paused; }

    public Result accept(long sampleGeneration, String kind, double seconds, String video, int part, long now) {
        return accept(sampleGeneration, kind, seconds, -1, video, part, now);
    }

    /** {@code duration} is the media length in seconds, or a negative value when the page does not know it. */
    public Result accept(long sampleGeneration, String kind, double seconds, double duration, String video, int part,
                         long now) {
        if (target == null || sampleGeneration != generation) return new Result(Outcome.STALE, null, 0);
        if (!("playing".equals(kind) || "paused".equals(kind)) || Double.isNaN(seconds) || seconds < 1
                || seconds > MAX_MEDIA_SECONDS) {
            return new Result(Outcome.IGNORED, null, 0);
        }
        if (video != null && !video.isEmpty() && !video.equals(target.video())) return new Result(Outcome.OTHER_VIDEO, null, 0);
        if (part > 0 && part != target.part()) return new Result(Outcome.OTHER_PART, null, part);
        latestSeconds = (int) seconds;
        latestAt = now;
        Completed completed = watch(kind, seconds, duration, now);
        boolean nowPaused = "paused".equals(kind);
        boolean becamePaused = nowPaused && !paused;
        paused = nowPaused;
        Persist persist = null;
        if (target.mode() == Mode.RESUME && (becamePaused || now - lastPersistAt >= PERSIST_INTERVAL_MS)) {
            persist = take(now);
        }
        return new Result(Outcome.ACCEPTED, persist, part, completed);
    }

    /**
     * Counts only real playing: the time moved forward between two playing samples by no more than the
     * wall clock allows at {@link #MAX_SPEED}. Opening, selecting, pausing and seeking add nothing. The
     * lesson is complete once a sample is within the end window and the learner really played
     * {@link #COVERAGE_SHARE} of the stretch from where this viewing started, and at least
     * {@link #MIN_PLAYED_SECONDS} (half of a shorter video). After that the count starts over and, within the
     * same viewing, needs {@link #COVERAGE_SHARE} of the whole video, so a learner who unmarks the lesson is not
     * marked again until another real play-through to the end.
     */
    private Completed watch(String kind, double seconds, double duration, long now) {
        if (target.mode() != Mode.RESUME || target.lessonId().isEmpty()) return null;
        boolean playing = "playing".equals(kind);
        if (lastPosition >= 0) {
            double moved = seconds - lastPosition;
            double wall = Math.max(0, now - lastPositionAt) / 1000.0;
            boolean steady = moved > 0 && moved <= wall * MAX_SPEED + SAMPLE_SLACK_SECONDS;
            if (playing && lastWasPlaying && steady) {
                playedSeconds += moved;
            } else if (Math.abs(moved) > wall * MAX_SPEED + SAMPLE_SLACK_SECONDS && playedSeconds < SETTLING_SECONDS) {
                // A jump before anything was really watched (the player seeking to the resume point, or the
                // learner choosing where to start): this viewing starts from the new position instead.
                startedAt = -1;
            }
        }
        if (playing) startedAt = startedAt < 0 ? seconds : Math.min(startedAt, seconds);
        lastPosition = seconds;
        lastPositionAt = now;
        lastWasPlaying = playing;
        if (startedAt < 0 || !(duration > 0) || duration > MAX_MEDIA_SECONDS || seconds > duration + 1) return null;
        double window = Math.max(END_WINDOW_MIN_SECONDS, Math.min(END_WINDOW_MAX_SECONDS, duration * END_WINDOW_SHARE));
        if (seconds < duration - window) return null;
        double stretch = completedInViewing ? duration : Math.max(0, duration - Math.min(startedAt, duration));
        double needed = Math.max(stretch * COVERAGE_SHARE, Math.min(MIN_PLAYED_SECONDS, duration * 0.5));
        if (playedSeconds < needed) return null;
        resetWatching();
        completedInViewing = true;
        return new Completed(target.courseId(), target.lessonId());
    }

    private void resetWatching() {
        playedSeconds = 0;
        startedAt = -1;
        lastPosition = -1;
        lastPositionAt = 0;
        lastWasPlaying = false;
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
        resetWatching();
        completedInViewing = false;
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
        // Moving by hand is not watching: the next sample is compared with this position, not the old one.
        lastPosition = seconds;
        lastPositionAt = now;
        lastWasPlaying = false;
    }

    public void end() {
        target = null;
        generation++;
    }
}
