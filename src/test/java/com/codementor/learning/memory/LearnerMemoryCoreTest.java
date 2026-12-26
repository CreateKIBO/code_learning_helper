package com.codementor.learning.memory;

import com.codementor.learning.memory.LearnerMemoryCore.EntryView;
import com.codementor.learning.memory.LearnerMemoryModels.Kind;
import com.codementor.learning.memory.LearnerMemoryModels.Source;
import com.codementor.learning.memory.LearnerMemoryModels.Status;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LearnerMemoryCoreTest {
    private static final String POINT = "数组下标越界";

    @TempDir
    Path root;
    private final AtomicLong clock = new AtomicLong(1_000);
    private final List<Throwable> errors = new ArrayList<>();
    private LearnerMemoryCore core;

    @BeforeEach
    void setUp() {
        core = newCore();
    }

    private LearnerMemoryCore newCore() {
        return new LearnerMemoryCore(root.resolve("config/codementor/learner-memory.json"),
                root.resolve("system/codementor/project-memory"), Runnable::run, Runnable::run,
                () -> clock.incrementAndGet(), errors::add);
    }

    private void record(LearnerSignal signal) throws Exception {
        core.record(signal, "/projects/a").get(5, TimeUnit.SECONDS);
    }

    private static LearnerSignal negative(String id, String session) {
        return LearnerSignal.negative(id, Source.QUESTION, session, POINT, "循环条件写成了小于等于长度",
                "用下标走一遍", "为什么会越界", "course-1", List.of(), null);
    }

    private static LearnerSignal positive(String id, String session) {
        return LearnerSignal.positive(id, Source.REVIEW, session, POINT, "");
    }

    private EntryView only() {
        List<EntryView> entries = core.snapshot();
        assertEquals(1, entries.size(), entries.toString());
        return entries.get(0);
    }

    // ------------------------------------------------------------------ state machine

    @Test
    void twoSessionsNeedPracticeButRepeatsInOneSessionDoNot() throws Exception {
        record(negative("n1", "s1"));
        assertEquals(Status.ACTIVE, only().status());
        record(negative("n2", "s1"));
        assertEquals(Status.ACTIVE, only().status(), "the same session twice is still one session");
        assertEquals(2, only().occurrences());
        assertEquals(1, only().distinctSessions());
        record(negative("n3", "s2"));
        assertEquals(Status.NEEDS_PRACTICE, only().status());
    }

    @Test
    void aRepeatedCourseQuestionNeedsPracticeAtOnce() throws Exception {
        record(negative("q1", "s1").withRepeatedQuestion());
        assertEquals(Status.NEEDS_PRACTICE, only().status());
    }

    @Test
    void unresolvedOnlyUpgradesAnExistingEntry() throws Exception {
        record(negative("v1", "s1").withUnresolved());
        assertEquals(Status.ACTIVE, only().status(), "a first UNRESOLVED is just a first sighting");
        record(negative("v2", "s1").withUnresolved());
        assertEquals(Status.NEEDS_PRACTICE, only().status());
    }

    @Test
    void twoPositivesInARowMasterAndANegativeBreaksTheStreak() throws Exception {
        record(negative("n1", "s1"));
        record(positive("p1", "s1"));
        assertEquals(Status.ACTIVE, only().status());
        record(negative("n2", "s1"));
        record(positive("p2", "s1"));
        assertEquals(1, only().resolvedStreak());
        record(positive("p3", "s1"));
        assertEquals(Status.MASTERED, only().status());
    }

    @Test
    void aPositiveForAPointNeverSeenAsAProblemIsIgnored() throws Exception {
        record(positive("p1", "s1"));
        assertTrue(core.snapshot().isEmpty());
    }

    @Test
    void userMasteryIsImmediate() throws Exception {
        record(negative("n1", "s1"));
        record(negative("n2", "s2"));
        core.master(only().memoryId()).get(5, TimeUnit.SECONDS);
        assertEquals(Status.MASTERED, only().status());
    }

    @Test
    void aNegativeInANewSessionReopensAMasteredEntryAndItReaccumulates() throws Exception {
        record(negative("n1", "s1"));
        record(negative("n2", "s2"));
        assertEquals(Status.NEEDS_PRACTICE, only().status());
        core.master(only().memoryId()).get(5, TimeUnit.SECONDS);
        assertEquals(Status.MASTERED, only().status());

        record(negative("n3", "s3"));
        assertEquals(Status.ACTIVE, only().status(),
                "reopened as ACTIVE, not straight back to NEEDS_PRACTICE from the old sessions");
        assertEquals(0, only().resolvedStreak());

        record(negative("n4", "s4"));
        assertEquals(Status.NEEDS_PRACTICE, only().status(), "a second new session makes it need practice again");
    }

    @Test
    void aRepeatNegativeFromAnAlreadySeenSessionDoesNotReopen() throws Exception {
        record(negative("n1", "s1"));
        record(positive("p1", "s1"));
        record(positive("p2", "s1"));
        assertEquals(Status.MASTERED, only().status());
        record(negative("n2", "s1"));
        assertEquals(Status.MASTERED, only().status(), "a repeat within the same session does not reopen");
        assertEquals(2, only().occurrences());
    }

    @Test
    void autoMasteredEntriesReopenTheSameWay() throws Exception {
        record(negative("n1", "s1"));
        record(positive("p1", "s1"));
        record(positive("p2", "s1"));
        assertEquals(Status.MASTERED, only().status());
        record(negative("n2", "s2"));
        assertEquals(Status.ACTIVE, only().status());
        record(positive("p3", "s2"));
        record(positive("p4", "s2"));
        assertEquals(Status.MASTERED, only().status(), "after reopening it can be mastered again");
    }

    @Test
    void theSameSignalShownAgainFromTheCacheCountsOnce() throws Exception {
        record(negative("review:r1:S1", "review:r1"));
        record(negative("review:r1:S1", "review:r1"));
        assertEquals(1, only().occurrences());
    }

    @Test
    void stateSurvivesARestart() throws Exception {
        record(negative("n1", "s1"));
        record(negative("n2", "s2"));
        LearnerMemoryCore reopened = newCore();
        reopened.ready().get(5, TimeUnit.SECONDS);
        assertEquals(Status.NEEDS_PRACTICE, reopened.snapshot().get(0).status());
        assertEquals(2, reopened.snapshot().get(0).distinctSessions());
    }

    @Test
    void contributionsFoldedIntoTheBaseKeepTheState() throws Exception {
        for (int i = 0; i < LearnerMemoryLogic.MAX_CONTRIBUTIONS + 5; i++) record(negative("n" + i, "s" + i));
        assertEquals(LearnerMemoryLogic.MAX_CONTRIBUTIONS + 5, only().occurrences());
        assertEquals(Status.NEEDS_PRACTICE, only().status());
        String json = Files.readString(root.resolve("config/codementor/learner-memory.json"));
        assertTrue(json.contains("\"base\""), json);
    }

    // ------------------------------------------------------------------ false positives

    @Test
    void aFalsePositiveTakesBackItsReviewAndVerificationAndRestoringBringsThemBack() throws Exception {
        String base = LearnerMemoryBridge.reviewSignalId("r1", "S1");
        LearnerSignal review = LearnerSignal.negative(base, Source.REVIEW, "review:r1", POINT, "下标越界", "", "",
                "", List.of(), new LearnerSignal.AnchorDraft("", "", "src/A.java", "A#run", "A#run", "越界", "a[i]"));
        record(negative("q1", "s0"));
        record(review);
        record(negative(base + ":verify:v1", "review:r1").withUnresolved());
        EntryView before = only();
        assertEquals(Status.NEEDS_PRACTICE, before.status());
        assertEquals(3, before.occurrences());
        assertEquals(1, core.view("/projects/a").get(5, TimeUnit.SECONDS).anchors().get(before.memoryId()).size());

        core.exclude(base, "/projects/a").get(5, TimeUnit.SECONDS);
        EntryView excluded = only();
        assertEquals(1, excluded.occurrences(), "the review and its verification are both taken back");
        assertEquals(Status.ACTIVE, excluded.status());
        assertTrue(core.view("/projects/a").get(5, TimeUnit.SECONDS).anchors().isEmpty(), "its code anchor goes too");

        record(negative(base + ":verify:v2", "review:r1"));
        assertEquals(1, only().occurrences(), "a later signal of an excluded suggestion stays out");

        core.restore(base, review, "/projects/a").get(5, TimeUnit.SECONDS);
        EntryView restored = only();
        assertEquals(before.occurrences(), restored.occurrences());
        assertEquals(before.status(), restored.status());
        assertEquals(1, core.view("/projects/a").get(5, TimeUnit.SECONDS).anchors().get(restored.memoryId()).size());
    }

    @Test
    void anEntryMadeOnlyOfAFalsePositiveDisappearsAndComesBack() throws Exception {
        String base = LearnerMemoryBridge.reviewSignalId("r9", "S2");
        LearnerSignal review = LearnerSignal.negative(base, Source.REVIEW, "review:r9", "空指针检查", "未判空", "", "",
                "", List.of(), null);
        record(review);
        assertEquals(1, core.snapshot().size());
        core.exclude(base, "/projects/a").get(5, TimeUnit.SECONDS);
        assertTrue(core.snapshot().isEmpty(), "hidden everywhere, so never selected for a request either");
        assertTrue(LearnerMemorySelector.select(core.snapshot(), "空指针检查 未判空", "", null, 1500).isEmpty());
        core.restore(base, review, "/projects/a").get(5, TimeUnit.SECONDS);
        assertEquals(1, core.snapshot().size());
        assertEquals("空指针检查", core.snapshot().get(0).knowledgePoint());
    }

    // ------------------------------------------------------------------ projects and storage

    @Test
    void projectAnchorsStayInTheirOwnProjectAndTheSharedLayerHoldsNoCode() throws Exception {
        String secretCode = "int total = calculateOrderTotal(customerOrders); String apiKey = \"sk-proj-ABCDEFGHIJKLMNOPQRSTUV\";";
        LearnerSignal signal = new LearnerSignal("review:rA:S1", Source.REVIEW, Kind.NEGATIVE, "review:rA", POINT,
                "calculateOrderTotal(customerOrders) 里 `total` 循环越界", "看 OrderService.java 的边界", "",
                "", false, false, LearnerMemorySanitizer.forbiddenNames(secretCode, "OrderService#calculateOrderTotal",
                "OrderService"),
                new LearnerSignal.AnchorDraft("", "", "src/main/java/shop/OrderService.java",
                        "OrderService#calculateOrderTotal", "OrderService#calculateOrderTotal(List)",
                        "循环越界", secretCode));
        core.record(signal, "/projects/a").get(5, TimeUnit.SECONDS);

        String shared = Files.readString(root.resolve("config/codementor/learner-memory.json"), StandardCharsets.UTF_8);
        for (String leak : List.of("calculateOrderTotal", "customerOrders", "OrderService", "src/main", ".java",
                "sk-proj", "apiKey", "total =")) {
            assertFalse(shared.contains(leak), leak + " leaked into the shared layer: " + shared);
        }

        var a = core.view("/projects/a").get(5, TimeUnit.SECONDS);
        var b = core.view("/projects/b").get(5, TimeUnit.SECONDS);
        assertEquals(1, a.entries().size());
        assertEquals(1, b.entries().size(), "the abstract entry is shared");
        assertTrue(b.anchors().isEmpty(), "project b never sees project a's code");
        var anchor = a.anchors().values().iterator().next().get(0);
        assertEquals("src/main/java/shop/OrderService.java", anchor.filePath());
        assertFalse(anchor.snippet().contains("ABCDEFGHIJKLMNOPQRSTUV"), "the snippet is masked: " + anchor.snippet());
        assertTrue(anchor.snippet().length() <= LearnerMemorySanitizer.MAX_SNIPPET);

        Path projectFile = core.projectFile("/projects/a");
        assertEquals(LearnerMemoryCore.projectHash("/projects/a") + ".json", projectFile.getFileName().toString());
        assertTrue(projectFile.getFileName().toString().matches("[a-f0-9]{32}\\.json"));
        assertFalse(Files.exists(core.projectFile("/projects/b")));
        String request = LearnerMemorySelector.select(b.entries(), POINT + " 循环", "", null, 1500).text();
        assertFalse(request.isEmpty());
        assertFalse(request.contains("OrderService") || request.contains("calculateOrderTotal") || request.contains("sk-proj"),
                request);
    }

    @Test
    void anUnreadableSharedFileIsMovedAsideNotOverwritten() throws Exception {
        Path shared = root.resolve("config/codementor/learner-memory.json");
        Files.createDirectories(shared.getParent());
        Files.writeString(shared, "{ not json");
        core.ready().get(5, TimeUnit.SECONDS);
        assertTrue(core.snapshot().isEmpty());
        assertEquals(1, errors.size());
        try (Stream<Path> files = Files.list(shared.getParent())) {
            Path aside = files.filter(file -> file.getFileName().toString().startsWith("learner-memory.json.unreadable-"))
                    .findFirst().orElse(null);
            assertNotNull(aside);
            assertEquals("{ not json", Files.readString(aside));
        }
        record(negative("n1", "s1"));
        assertEquals(1, core.snapshot().size());
    }

    @Test
    void atMostEightyProjectFilesAreKeptTheOldestGoFirst() throws Exception {
        Path dir = root.resolve("system/codementor/project-memory");
        for (int i = 0; i < LearnerMemoryCore.MAX_PROJECT_FILES + 5; i++) {
            String project = "/projects/p" + i;
            core.record(LearnerSignal.negative("n" + i, Source.REVIEW, "s" + i, POINT, "", "", "", "", List.of(),
                    new LearnerSignal.AnchorDraft("", "", "src/A.java", "A#run", "", "", "a[i]")), project)
                    .get(5, TimeUnit.SECONDS);
            Files.setLastModifiedTime(core.projectFile(project), java.nio.file.attribute.FileTime.fromMillis(10_000L + i));
        }
        try (Stream<Path> files = Files.list(dir)) {
            assertEquals(LearnerMemoryCore.MAX_PROJECT_FILES, files.count());
        }
        assertTrue(Files.exists(core.projectFile("/projects/p" + (LearnerMemoryCore.MAX_PROJECT_FILES + 4))));
        assertFalse(Files.exists(core.projectFile("/projects/p0")));
    }

    @Test
    void cancelledViewSkipsTheQueuedDiskRead() {
        var tasks = new ArrayList<Runnable>();
        var memory = new LearnerMemoryCore(root.resolve("learner-memory.json"), root.resolve("projects"),
                tasks::add, Runnable::run, clock::incrementAndGet, errors::add);
        var read = memory.view("project");
        assertTrue(read.cancel(false));
        tasks.forEach(Runnable::run);
        assertTrue(read.isCancelled());
        // A cancelled read must not have initialized the shared store.
        tasks.clear();
        var ready = memory.ready();
        assertFalse(ready.isDone());
        tasks.forEach(Runnable::run);
        assertTrue(ready.isDone());
        assertTrue(errors.isEmpty());
    }

    @Test
    void clearingRemovesBothLayersAndNothingElse() throws Exception {
        Path config = root.resolve("config/codementor");
        Path system = root.resolve("system/codementor");
        Files.createDirectories(config.resolve("courses"));
        Files.writeString(config.resolve("courses/question-memory.json"), "{}");
        Files.createDirectories(system);
        Files.writeString(system.resolve("learning-events.jsonl"), "{}\n");
        core.record(LearnerSignal.negative("n1", Source.REVIEW, "s1", POINT, "", "", "", "", List.of(),
                new LearnerSignal.AnchorDraft("", "", "src/A.java", "A#run", "", "", "a[i]")), "/projects/a")
                .get(5, TimeUnit.SECONDS);
        assertTrue(Files.exists(config.resolve("learner-memory.json")));
        assertTrue(Files.exists(core.projectFile("/projects/a")));

        Path damaged = Files.writeString(config.resolve("learner-memory.json.unreadable-1234"), "broken");
        Path unrelated = Files.writeString(config.resolve("learner-memory.json.unreadable-notes"), "keep");
        core.clearAll().get(5, TimeUnit.SECONDS);
        assertFalse(Files.exists(damaged));
        assertTrue(Files.exists(unrelated));
        assertTrue(core.snapshot().isEmpty());
        assertFalse(Files.exists(config.resolve("learner-memory.json")));
        assertFalse(Files.exists(system.resolve("project-memory")));
        assertTrue(Files.exists(config.resolve("courses/question-memory.json")), "course question memory stays");
        assertTrue(Files.exists(system.resolve("learning-events.jsonl")), "only learner memory is cleared here");
    }

    @Test
    void aPassedSelfTestCountsForTheLessonsOpenEntriesOfThisProjectOnly() throws Exception {
        LearnerSignal.AnchorDraft lesson = new LearnerSignal.AnchorDraft("c1", "L1", "src/A.java", "A#run", "", "", "x");
        core.record(LearnerSignal.negative("a1", Source.ASSESSMENT, "s1", POINT, "", "", "", "c1", List.of(), lesson),
                "/projects/a").get(5, TimeUnit.SECONDS);
        core.recordLessonPositive("/projects/b", "c1", "L1", "selftest:x", "s1").get(5, TimeUnit.SECONDS);
        assertEquals(0, only().resolvedStreak(), "another project's self-test knows nothing of this anchor");
        core.recordLessonPositive("/projects/a", "c1", "L1", "selftest:y", "s1").get(5, TimeUnit.SECONDS);
        assertEquals(1, only().resolvedStreak());
    }

    @Test
    void recordAllBatchesSignalsIntoOneNotificationAndPersistsAnchors() throws Exception {
        java.util.concurrent.atomic.AtomicInteger notifications = new java.util.concurrent.atomic.AtomicInteger();
        core.addListener(notifications::incrementAndGet);
        LearnerSignal s1 = LearnerSignal.negative("review:batch:S1", Source.REVIEW, "review:batch",
                "空指针检查", "缺少判空", "", "", "c1", List.of(),
                new LearnerSignal.AnchorDraft("c1", "L1", "src/A.java", "A#f", "", "缺少判空", "x.len()"));
        LearnerSignal s2 = LearnerSignal.negative("review:batch:S2", Source.REVIEW, "review:batch",
                "资源释放", "未关闭流", "", "", "c1", List.of(),
                new LearnerSignal.AnchorDraft("c1", "L1", "src/A.java", "A#f", "", "未关闭流", "new FileInputStream()"));

        core.recordAll(List.of(s1, s2), "/projects/batch").get(5, TimeUnit.SECONDS);

        assertEquals(1, notifications.get(), "batch record should publish once");
        var view = core.view("/projects/batch").get(5, TimeUnit.SECONDS);
        assertEquals(2, view.entries().size());
        assertEquals(2, view.anchors().size());
    }
}
