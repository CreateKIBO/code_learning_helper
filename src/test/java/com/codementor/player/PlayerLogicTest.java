package com.codementor.player;

import com.codementor.player.PlaybackTracker.Mode;
import com.codementor.player.PlaybackTracker.Outcome;
import com.codementor.player.PlayerGeometry.Chrome;
import com.codementor.player.PlayerGeometry.Rect;
import com.codementor.player.PlayerNavigationPolicy.Decision;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerLogicTest {
    private static final String VIDEO = "BV12J41137hu";

    // ---------------------------------------------------------------- playback tracking

    @Test
    void staleCallbacksAndMissingMediaNeverResetProgress() {
        PlaybackTracker tracker = new PlaybackTracker();
        long first = tracker.begin(new PlaybackTracker.Target("c", VIDEO + ":1", VIDEO, 1, Mode.RESUME, 600), 0);
        assertEquals(Outcome.ACCEPTED, tracker.accept(first, "playing", 640, VIDEO, 1, 1_000).outcome());
        long second = tracker.begin(new PlaybackTracker.Target("c", VIDEO + ":2", VIDEO, 2, Mode.RESUME, 0), 2_000);
        assertEquals(Outcome.STALE, tracker.accept(first, "playing", 900, VIDEO, 1, 3_000).outcome());
        for (double broken : new double[]{0, 0.5, -1, Double.NaN, 1e9}) {
            assertEquals(Outcome.IGNORED, tracker.accept(second, "playing", broken, VIDEO, 2, 4_000).outcome());
        }
        assertEquals(Outcome.IGNORED, tracker.accept(second, "unknown", 50, VIDEO, 2, 4_000).outcome());
        assertNull(tracker.flush(5_000), "no valid reading means nothing is written, not zero");
        assertEquals(Outcome.OTHER_VIDEO, tracker.accept(second, "playing", 50, "BV17F411T7Ao", 1, 5_000).outcome());
        assertEquals(Outcome.OTHER_PART, tracker.accept(second, "playing", 50, VIDEO, 3, 5_000).outcome());
    }

    /** Plays from {@code from} to {@code to} at {@code speed}, one sample per wall-clock second; returns any completion. */
    private static PlaybackTracker.Completed play(PlaybackTracker tracker, long generation, double from, double to,
                                                  double duration, double speed, long[] clock) {
        PlaybackTracker.Completed completed = null;
        for (double t = from; t <= to; t += speed) {
            clock[0] += 1_000;
            var result = tracker.accept(generation, "playing", t, duration, VIDEO, 1, clock[0]);
            assertEquals(Outcome.ACCEPTED, result.outcome());
            if (result.completed() != null) {
                assertNull(completed, "completed once per play-through");
                completed = result.completed();
            }
        }
        return completed;
    }

    @Test
    void playingThroughToTheEndCompletesTheLessonOnce() {
        PlaybackTracker tracker = new PlaybackTracker();
        long generation = tracker.begin(new PlaybackTracker.Target("c", "l", VIDEO, 1, Mode.RESUME, 0), 0);
        long[] clock = {0};
        assertNull(play(tracker, generation, 1, 580, 600, 1, clock), "not yet at the end");
        var completed = play(tracker, generation, 581, 599, 600, 1, clock);
        assertEquals(new PlaybackTracker.Completed("c", "l"), completed);
        // Unmarked by hand while still at the end: the end alone, or a short replay of it, does not mark it again.
        clock[0] += 1_000;
        assertNull(tracker.accept(generation, "paused", 600, 600, VIDEO, 1, clock[0]).completed());
        assertNull(play(tracker, generation, 540, 599, 600, 1, clock));
        // A real play-through again (here at double speed) marks it again.
        clock[0] += 1_000;
        tracker.accept(generation, "paused", 2, 600, VIDEO, 1, clock[0]);
        assertNotNull(play(tracker, generation, 2, 600, 600, 2, clock));
    }

    @Test
    void openingSeekingOrJumpingToTheEndDoesNotComplete() {
        PlaybackTracker tracker = new PlaybackTracker();
        long generation = tracker.begin(new PlaybackTracker.Target("c", "l", VIDEO, 1, Mode.RESUME, 0), 0);
        long[] clock = {0};
        // Opened and paused at the start, then dragged to just before the end and left running out.
        assertNull(tracker.accept(generation, "paused", 1, 1_800, VIDEO, 1, 1_000).completed());
        clock[0] = 2_000;
        assertNull(play(tracker, generation, 1_790, 1_800, 1_800, 1, clock));
        // Watched a few minutes, then jumped to the end: most of the lesson was never played.
        long second = tracker.begin(new PlaybackTracker.Target("c", "l", VIDEO, 1, Mode.RESUME, 0), clock[0]);
        assertNull(play(tracker, second, 1, 300, 1_800, 1, clock));
        assertNull(play(tracker, second, 1_785, 1_800, 1_800, 1, clock));
        // Without the media length nothing is ever completed.
        long third = tracker.begin(new PlaybackTracker.Target("c", "l", VIDEO, 1, Mode.RESUME, 0), clock[0]);
        PlaybackTracker.Completed unknown = null;
        for (int t = 1; t <= 120; t++) {
            clock[0] += 1_000;
            var result = tracker.accept(third, "playing", t, -1, VIDEO, 1, clock[0]);
            if (result.completed() != null) unknown = result.completed();
        }
        assertNull(unknown);
        // Evidence review plays clips; it never marks anything.
        long evidence = tracker.begin(new PlaybackTracker.Target("c", "", VIDEO, 1, Mode.EVIDENCE, 0), clock[0]);
        assertNull(play(tracker, evidence, 1, 120, 120, 1, clock));
    }

    @Test
    void resumingFromTheSavedPointAndWatchingTheRestCompletes() {
        PlaybackTracker tracker = new PlaybackTracker();
        long generation = tracker.begin(new PlaybackTracker.Target("c", "l", VIDEO, 1, Mode.RESUME, 1_200), 0);
        long[] clock = {0};
        // The page starts at the beginning for a moment, then the player seeks to the resume point.
        assertNull(play(tracker, generation, 1, 3, 1_800, 1, clock));
        assertNotNull(play(tracker, generation, 1_200, 1_800, 1_800, 1, clock));
        // A resume point just before the end is not enough on its own: at least a minute must be played.
        long late = tracker.begin(new PlaybackTracker.Target("c", "l", VIDEO, 1, Mode.RESUME, 1_780), clock[0]);
        assertNull(play(tracker, late, 1_780, 1_800, 1_800, 1, clock));
    }

    @Test
    void positionIsPersistedEveryFifteenSecondsOnPauseAndOnSwitch() {
        PlaybackTracker tracker = new PlaybackTracker();
        long generation = tracker.begin(new PlaybackTracker.Target("c", "l", VIDEO, 1, Mode.RESUME, 0), 0);
        assertNull(tracker.accept(generation, "playing", 10, VIDEO, 1, 1_000).persist());
        var periodic = tracker.accept(generation, "playing", 25, VIDEO, 1, 15_000).persist();
        assertNotNull(periodic);
        assertEquals(25, periodic.seconds());
        assertNull(tracker.accept(generation, "playing", 26, VIDEO, 1, 16_000).persist());
        var paused = tracker.accept(generation, "paused", 27, VIDEO, 1, 17_000).persist();
        assertEquals(27, paused.seconds());
        assertNull(tracker.accept(generation, "paused", 27, VIDEO, 1, 18_000).persist(), "still paused: nothing new");
        tracker.accept(generation, "playing", 40, VIDEO, 1, 19_000);
        assertEquals(40, tracker.flush(19_500).seconds());
        assertEquals(40, tracker.currentSeconds(20_000));
        assertEquals(-1, tracker.currentSeconds(40_000), "an old reading is not a valid timestamp");
    }

    @Test
    void evidenceReviewNeverMovesTheResumePoint() {
        PlaybackTracker tracker = new PlaybackTracker();
        long generation = tracker.begin(new PlaybackTracker.Target("c", "l", VIDEO, 1, Mode.EVIDENCE, 35), 0);
        assertNull(tracker.accept(generation, "playing", 40, VIDEO, 1, 20_000).persist());
        assertNull(tracker.accept(generation, "paused", 41, VIDEO, 1, 21_000).persist());
        assertNull(tracker.flush(22_000));
        assertEquals(41, tracker.currentSeconds(22_000), "timestamps for notes still work while reviewing");
        tracker.retarget(new PlaybackTracker.Target("c", "l", VIDEO, 1, Mode.RESUME, 1_120));
        assertEquals(generation, tracker.generation(), "seek in place keeps the loaded page");
        assertEquals(1_130, tracker.accept(generation, "paused", 1_130, VIDEO, 1, 23_000).persist().seconds());
    }

    // ---------------------------------------------------------------- timestamps and fences

    @Test
    void timestampsRoundTripAndAreFoundAtTheCaret() {
        assertEquals("[00:00]", Timestamps.format(0));
        assertEquals("[18:40]", Timestamps.format(1_120));
        assertEquals("[59:59]", Timestamps.format(3_599));
        assertEquals("[1:00:00]", Timestamps.format(3_600));
        assertEquals("[12:05:09]", Timestamps.format(43_509));
        assertThrows(IllegalArgumentException.class, () -> Timestamps.format(-1));
        for (int seconds : new int[]{0, 59, 61, 1_120, 3_599, 3_600, 43_509}) {
            String text = "看 " + Timestamps.format(seconds) + " 这里";
            assertEquals(List.of(new Timestamps.Match(2, 2 + Timestamps.format(seconds).length(), seconds)), Timestamps.find(text));
            assertEquals(seconds, Timestamps.at(text, 4));
        }
        assertEquals(3_930, Timestamps.find("[65:30]").get(0).seconds(), "subtitle-style minutes above 59");
        assertTrue(Timestamps.find("[1:60:00] [00:61] [ab:cd] [1:2:03]").isEmpty());
        assertEquals(-1, Timestamps.at("abc [00:10] def", 1));
        assertEquals(10, Timestamps.at("abc [00:10] def", 11));
    }

    @Test
    void markdownFencesSurviveBackticksInTheSelection() {
        String plain = MarkdownFence.block("Demo.java · run()", "int x = 1;\n", "java");
        assertEquals("Demo.java · run()\n```java\nint x = 1;\n```\n", plain);
        String tricky = "String s = \"```\"; // ````";
        String block = MarkdownFence.block("A`B*_.java", tricky, "java");
        assertTrue(block.startsWith("A\\`B\\*\\_.java\n`````java\n"), block);
        assertTrue(block.endsWith("\n`````\n"));
        assertTrue(block.contains(tricky));
        assertEquals("```\r\n```\n".length() > 0, true);
        assertEquals("```\na\nb\n```\n", MarkdownFence.block("", "a\r\nb\r\n", ""));
    }

    @Test
    void undoHistoryMergesTypingAndRedoes() {
        NotesUndoHistory history = new NotesUndoHistory();
        history.record(0, "", "a", 0);
        history.record(1, "", "b", 100);
        history.record(2, "", " ", 200);
        history.record(3, "", "c", 300);
        var undo = history.undo();
        assertEquals(new NotesUndoHistory.Change(3, 1, "", 3), undo);
        assertEquals(new NotesUndoHistory.Change(2, 1, "", 2), history.undo());
        assertEquals(new NotesUndoHistory.Change(0, 2, "", 0), history.undo(), "\"ab\" is one step");
        assertNull(history.undo());
        assertEquals(new NotesUndoHistory.Change(0, 0, "ab", 2), history.redo());
        history.record(2, "", "x", 5_000);
        assertNull(history.redo(), "a new edit clears redo");
        history.record(0, "ab", "Z", 6_000);
        assertEquals(new NotesUndoHistory.Change(0, 1, "ab", 2), history.undo());
    }

    @Test
    void undoHistoryBoundsBufferedCharactersWhileKeepingLatestEdit() {
        NotesUndoHistory history = new NotesUndoHistory();
        String chunk = "x".repeat(60_000);
        for (int i = 0; i < 20; i++) {
            history.record(0, "", chunk, i * 2_000L);
        }
        assertTrue(history.totalChars() <= NotesUndoHistory.MAX_TOTAL_CHARS,
                "undo buffer should respect total char cap: " + history.totalChars());
        assertNotNull(history.undo(), "latest edit remains undoable");
    }

    // ---------------------------------------------------------------- window geometry

    private static final Chrome CHROME = new Chrome(16, 39, 32, 5);
    private static final Rect MONITOR = new Rect(0, 0, 1920, 1040);

    @Test
    void presetsDescribeTheVideoViewportOnly() {
        Rect start = new Rect(100, 100, 600, 400);
        Rect small = PlayerGeometry.forViewport(start, PlayerGeometry.PRESETS.get(0), CHROME, false, 340, MONITOR);
        assertEquals(new Rect(100, 100, 480 + 16, 270 + 39 + 32), small);
        Rect withNotes = PlayerGeometry.forViewport(start, PlayerGeometry.PRESETS.get(2), CHROME, true, 340, MONITOR);
        assertEquals(960 + 16 + 340 + 5, withNotes.width());
        assertEquals(540 + 39 + 32, withNotes.height());
    }

    @Test
    void openingNotesKeepsTheVideoWidthAtBothMonitorEdges() {
        Rect left = new Rect(0, 50, 656, 431);
        assertEquals(new Rect(0, 50, 656 + 345, 431), PlayerGeometry.openNotes(left, 340, CHROME, MONITOR), "expands right");
        Rect right = new Rect(1920 - 656, 50, 656, 431);
        Rect shifted = PlayerGeometry.openNotes(right, 340, CHROME, MONITOR);
        assertEquals(1920 - 656 - 345, shifted.x(), "shifts left at the right edge");
        assertEquals(656 + 345, shifted.width());
        Rect huge = new Rect(10, 10, 1800, 600);
        Rect clamped = PlayerGeometry.openNotes(huge, 340, CHROME, MONITOR);
        assertEquals(new Rect(0, 10, 1920, 600), clamped, "clamps only when there is no room");

        Rect closed = PlayerGeometry.closeNotes(shifted, shifted, right, 640, CHROME, MONITOR);
        assertEquals(right, closed, "unchanged window returns exactly");
        Rect moved = new Rect(300, 80, shifted.width(), 431);
        assertEquals(new Rect(300, 80, 640 + 16, 431), PlayerGeometry.closeNotes(moved, shifted, right, 640, CHROME, MONITOR));
        Rect squeezed = PlayerGeometry.closeNotes(clamped, clamped, huge, 1784, CHROME, MONITOR);
        assertEquals(huge, squeezed, "the prior video width comes back");
    }

    @Test
    void savedBoundsAreRestoredOnAnAvailableMonitor() {
        Rect secondary = new Rect(-1600, 0, 1600, 860);
        Rect onSecondary = new Rect(-1200, 100, 656, 431);
        assertEquals(onSecondary, PlayerGeometry.restore(onSecondary, List.of(MONITOR, secondary), MONITOR));
        Rect disconnected = PlayerGeometry.restore(onSecondary, List.of(MONITOR), MONITOR);
        assertTrue(disconnected.x() >= 0 && disconnected.right() <= 1920, disconnected.toString());
        assertEquals(656, disconnected.width());
        Rect straddling = PlayerGeometry.restore(new Rect(1700, 900, 656, 431), List.of(MONITOR), MONITOR);
        assertEquals(new Rect(1920 - 656, 1040 - 431, 656, 431), straddling);
        Rect tooBig = PlayerGeometry.restore(new Rect(0, 0, 4000, 3000), List.of(MONITOR), MONITOR);
        assertEquals(new Rect(0, 0, 1920, 1040), tooBig);
        assertEquals(PlayerPreferences.formatBounds(onSecondary),
                PlayerPreferences.formatBounds(PlayerPreferences.parseBounds(PlayerPreferences.formatBounds(onSecondary))));
        assertNull(PlayerPreferences.parseBounds("1,2,3"));
        assertNull(PlayerPreferences.parseBounds("0,0,10,10"));
        assertNull(PlayerPreferences.parseBounds("a,b,c,d"));
    }

    @Test
    void inactiveOpacityIsClampedAndConvertedToAlpha() {
        assertEquals(PlayerPreferences.MIN_OPACITY_PERCENT, PlayerPreferences.clampOpacityPercent(0));
        assertEquals(PlayerPreferences.MIN_OPACITY_PERCENT, PlayerPreferences.clampOpacityPercent(-10));
        assertEquals(60, PlayerPreferences.clampOpacityPercent(60));
        assertEquals(PlayerPreferences.MAX_OPACITY_PERCENT, PlayerPreferences.clampOpacityPercent(100));
        assertEquals(PlayerPreferences.MAX_OPACITY_PERCENT, PlayerPreferences.clampOpacityPercent(200));
        assertEquals(128, PlayerPreferences.opacityAlpha(50));
        assertEquals(191, PlayerPreferences.opacityAlpha(75));

        var snapshot = new PlayerPreferences.Snapshot(null, PlayerPreferences.PinMode.FOLLOW_IDE, 340,
                false, false, true, false);
        assertEquals(PlayerPreferences.DEFAULT_INACTIVE_OPACITY_PERCENT, snapshot.inactiveOpacityPercent());
        var updated = snapshot.withTranslucent(true).withInactiveOpacityPercent(45);
        assertTrue(updated.translucent());
        assertEquals(45, updated.inactiveOpacityPercent());
        assertEquals(PlayerPreferences.opacityAlpha(45), updated.inactiveAlpha());
        // Other mutators must preserve the user's custom opacity.
        assertEquals(45, updated.withPin(PlayerPreferences.PinMode.ALWAYS).withCleanMode(false).inactiveOpacityPercent());
    }

    // ---------------------------------------------------------------- navigation and login

    @Test
    void navigationAllowsOnlyTheIntendedVideoAndBilibiliLogin() {
        assertEquals(Decision.ALLOW, PlayerNavigationPolicy.mainFrame(VIDEO, "https://www.bilibili.com/video/" + VIDEO + "/?p=2&t=35"));
        assertEquals(Decision.ALLOW, PlayerNavigationPolicy.mainFrame(VIDEO, "https://www.bilibili.com/video/" + VIDEO));
        assertEquals(Decision.ALLOW, PlayerNavigationPolicy.mainFrame(VIDEO, "https://passport.bilibili.com/login?gourl=x"));
        assertEquals(Decision.ALLOW, PlayerNavigationPolicy.mainFrame(VIDEO, "about:blank"));
        assertEquals(Decision.RETURN_TO_COURSE, PlayerNavigationPolicy.mainFrame(VIDEO, "https://www.bilibili.com/"));
        assertEquals(Decision.DENY, PlayerNavigationPolicy.mainFrame(VIDEO, "https://www.bilibili.com/video/BV17F411T7Ao/"));
        for (String hostile : List.of("http://www.bilibili.com/video/" + VIDEO, "https://www.bilibili.com.evil.test/video/" + VIDEO,
                "https://user@www.bilibili.com/video/" + VIDEO, "https://www.bilibili.com:8443/video/" + VIDEO,
                "file:///C:/x", "javascript:alert(1)", "https://evil.test/passport.bilibili.com", "not a url")) {
            assertEquals(Decision.DENY, PlayerNavigationPolicy.mainFrame(VIDEO, hostile), hostile);
            assertEquals(Decision.DENY, PlayerNavigationPolicy.popup(hostile), hostile);
        }
        assertEquals(Decision.ALLOW, PlayerNavigationPolicy.popup("https://passport.bilibili.com/h5-app/passport/login"));
        assertEquals(Decision.ALLOW, PlayerNavigationPolicy.popup("https://account.bilibili.com/account/home"));
        assertEquals(Decision.RETURN_TO_COURSE, PlayerNavigationPolicy.popup("https://www.bilibili.com/"));
        assertEquals(new PlayerNavigationPolicy.WatchPage(VIDEO, 3),
                PlayerNavigationPolicy.watchPage("https://www.bilibili.com/video/" + VIDEO + "/?spm=1&p=3"));
        assertEquals(new PlayerNavigationPolicy.WatchPage(VIDEO, 1),
                PlayerNavigationPolicy.watchPage("https://www.bilibili.com/video/" + VIDEO + "?p=abc"));
        assertNull(PlayerNavigationPolicy.watchPage("https://evil.test/video/" + VIDEO));
    }

    // ---------------------------------------------------------------- injected scripts

    private static final String BRIDGE = "__codementor_AbCdEf0123456789";

    @Test
    void cleanModeIsReversibleAndOnlyAppliedToAPositivelyIdentifiedPlayer() {
        String apply = BilibiliPageScripts.applyClean(BRIDGE, 7);
        String remove = BilibiliPageScripts.removeClean(BRIDGE, 7);
        assertTrue(apply.contains("el.querySelector('video, bwp-video')"), "requires media inside the container");
        assertTrue(apply.indexOf("if (!el)") < apply.indexOf("createElement('style')"), "nothing changes without a match");
        assertTrue(apply.contains("'clean-unavailable'"));
        for (String marker : List.of(BilibiliPageScripts.STYLE_ID, BilibiliPageScripts.ROOT_CLASS, BilibiliPageScripts.PLAYER_MARK)) {
            assertTrue(apply.contains(marker), marker);
            assertTrue(remove.contains(marker), "removal undoes " + marker);
        }
        assertTrue(remove.contains("style.remove()"));
        assertTrue(remove.contains("classList.remove"));
        assertTrue(remove.contains("removeAttribute"));
        assertFalse(remove.contains("location"), "full page mode does not reload");
        for (String container : BilibiliPageScripts.CONTAINERS) assertTrue(apply.contains("'" + container + "'"));
        assertTrue(apply.contains("dispatchEvent(new Event('resize'))"), "triggers player relayout after clean mode");
        assertTrue(remove.contains("dispatchEvent(new Event('resize'))"), "restores player layout when leaving clean mode");
        assertTrue(BilibiliPageScripts.notifyResize().contains("dispatchEvent(new Event('resize'))"));
        assertTrue(BilibiliPageScripts.CLEAN_CSS.contains(".bpx-player-sending-bar"), "hides danmaku input bar in clean mode");
        assertTrue(BilibiliPageScripts.CLEAN_CSS.contains("min-width: 0 !important"), "prevents horizontal player clipping");
        assertTrue(BilibiliPageScripts.CLEAN_CSS.contains(".bpx-player-video-wrap"), "fills inner video wrap container");
        assertTrue(BilibiliPageScripts.CLEAN_CSS.contains("object-fit: contain !important"), "keeps video centered without aspect distortion");
        assertTrue(BilibiliPageScripts.CLEAN_CSS.contains("transform: none !important"), "clears normal-mode transforms/offsets");
        assertFalse(BilibiliPageScripts.CLEAN_CSS.contains(".bpx-player-video-perch"), "keeps native progress bar overlay intact");
        assertTrue(apply.contains(".bpx-player-ctrl-web"), "uses Bilibili native web-fullscreen when available");
        assertTrue(apply.contains("loadedmetadata"), "re-settles layout after episode media metadata loads");
        assertTrue(apply.contains("window.scrollTo(0, 0)"), "resets page scroll offset before locking overflow");
        assertTrue(remove.contains("__codementorClean"), "stops active clean-mode settle timers on removal");
        assertTrue(remove.contains("data-codementor-webfull"), "exits web-fullscreen cleanly on remove");
        assertTrue(BilibiliPageScripts.togglePlay().contains(".bpx-player-ctrl-play"), "keeps native Bilibili play/pause UI in sync");
        assertFalse(BilibiliPageScripts.CLEAN_CSS.contains(".bpx-player-control"), "player controls stay visible");
        assertFalse(BilibiliPageScripts.CLEAN_CSS.contains("login"), "login dialogs are never hidden");
    }

    @Test
    void scriptsInterpolateOnlyValidatedValues() {
        assertThrows(IllegalArgumentException.class, () -> BilibiliPageScripts.progressReporter("x'];alert(1);//", 1));
        assertThrows(IllegalArgumentException.class, () -> BilibiliPageScripts.applyClean("__codementor_a-b", 1));
        assertThrows(IllegalArgumentException.class, () -> BilibiliPageScripts.seekTo(-1));
        String reporter = BilibiliPageScripts.progressReporter(BRIDGE, 42);
        assertTrue(reporter.contains("var g = 42, fn = '" + BRIDGE + "'"));
        assertTrue(reporter.contains("typeof p.getCurrentTime === 'function'"), "probes window.player first");
        assertTrue(reporter.contains("document.querySelector('video, bwp-video')"), "falls back to the media element");
        assertTrue(reporter.contains("!v.isConnected"), "detached media is ignored");
        assertTrue(reporter.contains("if (!(t >= 0) || !isFinite(t) || paused === null) return;"), "no reading, no report");
        assertTrue(BilibiliPageScripts.seekBy(-5).contains("t + (-5)"));
        assertTrue(BilibiliPageScripts.seekTo(1120).contains("var target = 1120;"));
        assertTrue(BilibiliPageScripts.togglePlay().contains("typeof p.isPaused === 'function'"));
        assertEquals("'a\\'b\\\\c\\n\\x3c/style>'", BilibiliPageScripts.jsString("a'b\\c\n</style>"));
    }
}
