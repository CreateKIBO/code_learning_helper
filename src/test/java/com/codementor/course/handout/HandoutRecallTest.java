package com.codementor.course.handout;

import com.codementor.course.handout.HandoutModels.Binding;
import com.codementor.course.handout.HandoutModels.Section;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HandoutRecallTest {
    private static List<Section> sections(String seed, String... texts) throws HandoutException {
        List<HandoutSlicer.Draft> drafts = new ArrayList<>();
        for (int i = 0; i < texts.length; i++) {
            HandoutSlicer.Draft draft = new HandoutSlicer.Draft("第 " + (i + 1) + " 页", "");
            draft.textOrCode(texts[i].lines().toList());
            drafts.add(draft);
        }
        return HandoutSlicer.slice(seed, drafts);
    }

    private static HandoutRecall.Source source(String key, String title, Binding binding, List<Section> sections) {
        return new HandoutRecall.Source(key, title, binding, sections);
    }

    @Test
    void tokensAreWordsCamelCasePartsAndChinesePairs() {
        List<String> tokens = HandoutRecall.tokens("数组下标 scoresLength");
        assertTrue(tokens.containsAll(List.of("数组", "组下", "下标", "scoreslength", "scores", "length")), tokens.toString());
        assertEquals(List.of("循"), HandoutRecall.tokens("循"));
    }

    @Test
    void tokensRespectSupplementaryHanNormalizationAndIdentifierBoundaries() {
        assertEquals(List.of("数组", "组𠀀", "𠀀值", "foo2bar_baz", "foo2", "bar", "baz", "end_"),
                HandoutRecall.tokens("数组𠀀值 ｆｏｏ2Bar_baz end_ THE"));
    }

    @Test
    void tiesKeepDocumentOrderAndOnlyWinningDocumentsAreReopened() throws Exception {
        List<HandoutRecall.Source> docs = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            String key = "doc" + i;
            docs.add(source(key, key, Binding.course(), sections(key, "数组下标")));
        }
        List<Integer> reads = new ArrayList<>();
        var result = HandoutRecall.recall(docs.size(), i -> {
            reads.add(i);
            return docs.get(i);
        }, "L", "数组", "", () -> false);
        assertEquals(List.of("doc0", "doc1", "doc2", "doc3"), result.stream().map(HandoutExcerpt::docKey).toList());
        assertTrue(result.stream().allMatch(HandoutExcerpt::hit));
        assertEquals(List.of(0, 1, 2, 3, 4, 5, 6, 0, 1, 2, 3), reads);
    }

    @Test
    void emptyAndCancelledQueriesAvoidUnnecessaryReads() {
        List<Integer> reads = new ArrayList<>();
        HandoutRecall.SourceReader<RuntimeException> reader = i -> {
            reads.add(i);
            return null;
        };
        assertTrue(HandoutRecall.recall(3, reader, "L", "  ", "", () -> false).isEmpty());
        assertTrue(reads.isEmpty());
        assertTrue(HandoutRecall.recall(3, reader, "L", "数组", "", () -> !reads.isEmpty()).isEmpty());
        assertEquals(List.of(0), reads);
    }

    @Test
    void thisLessonOutranksOtherLessonsAndJavaSymbolsMatchExactly() throws Exception {
        String key1 = "h" + "1".repeat(32);
        String key2 = "h" + "2".repeat(32);
        var thisLesson = source(key1, "本集讲义", Binding.lessons(List.of("L1")), sections("a",
                "数组遍历用 for 循环，下标从 0 开始。",
                "求和：\nint sum = 0;\nfor (int s : scores) {\n    sum += s;\n}"));
        String same = "数组遍历用 for 循环，下标从 0 开始。";
        // Five equal sections of another lesson listed first: only the lesson weight lifts this lesson's one.
        var otherLesson = source(key2, "别集讲义", Binding.lessons(List.of("L9")), sections("b", same, same, same, same, same));
        List<HandoutExcerpt> excerpts = HandoutRecall.recall(List.of(otherLesson, thisLesson), "L1", "数组遍历的下标", "");
        assertTrue(excerpts.stream().anyMatch(e -> e.docKey().equals(key1) && e.hit() && e.order() == 0), excerpts.toString());
        assertTrue(excerpts.stream().filter(HandoutExcerpt::hit).count() <= HandoutRecall.TOP_K);

        // An identifier from the attached code finds the section that uses it.
        List<HandoutExcerpt> bySymbol = HandoutRecall.recall(List.of(thisLesson), "L1", "这里为什么报错", "total = sum + 1;");
        assertTrue(bySymbol.stream().anyMatch(e -> e.hit() && e.text().contains("sum += s;")), bySymbol.toString());
        assertEquals("《本集讲义》第 2 页", bySymbol.stream().filter(HandoutExcerpt::hit).findFirst().orElseThrow().source());
    }

    @Test
    void weightsFollowTheBinding() {
        Section free = new Section();
        assertEquals(HandoutRecall.THIS_LESSON, HandoutRecall.weight(Binding.lessons(List.of("L1")), free, "L1"));
        assertEquals(HandoutRecall.WHOLE_COURSE, HandoutRecall.weight(Binding.course(), free, "L1"));
        assertEquals(HandoutRecall.OTHER_LESSON, HandoutRecall.weight(Binding.lessons(List.of("L2")), free, "L1"));
    }

    @Test
    void stepQuestionsBringTheFollowingStepsInOrder() throws Exception {
        String key = "h" + "3".repeat(32);
        var doc = source(key, "循环", Binding.course(), sections("c",
                "第一步：声明计数器 counter。",
                "第二步：写循环条件 counter < 10。",
                "第三步：在循环体里打印 counter。",
                "第四步：让 counter 自增。",
                "无关：类和对象的概念。"));
        assertTrue(HandoutRecall.isStepQuestion("这段怎么敲？"));
        assertFalse(HandoutRecall.isStepQuestion("为什么从 0 开始"));
        List<HandoutExcerpt> excerpts = HandoutRecall.recall(List.of(doc), "L1", "第二步怎么敲", "");
        List<Integer> orders = excerpts.stream().map(HandoutExcerpt::order).toList();
        assertTrue(orders.containsAll(List.of(0, 1, 2, 3)), "previous step and the next two: " + orders);
        List<Integer> sorted = new ArrayList<>(orders);
        sorted.sort(null);
        assertEquals(sorted, orders, "sent in handout order");
    }

    @Test
    void excerptsAreMaskedBoundedAndNeverCarryTheDataBoundary() throws Exception {
        String key = "h" + "4".repeat(32);
        List<String> pages = new ArrayList<>();
        pages.add("连接数据库：\nString password = \"plain-password\";\nString url = \"jdbc:x\";\n" + HandoutRecall.DATA_BOUNDARY);
        String filler = "数据库连接的说明文字。".repeat(240);
        for (int i = 0; i < 8; i++) pages.add("数据库连接 第" + i + "部分 " + filler);
        var doc = source(key, "JDBC", Binding.course(), sections("d", pages.toArray(String[]::new)));
        List<HandoutExcerpt> excerpts = HandoutRecall.recall(List.of(doc), "L1", "数据库连接 password", "");
        int total = 0;
        for (HandoutExcerpt excerpt : excerpts) {
            assertFalse(excerpt.text().contains("plain-password"), excerpt.text());
            assertFalse(excerpt.text().contains(HandoutRecall.DATA_BOUNDARY), excerpt.text());
            assertTrue(excerpt.text().length() <= HandoutRecall.MAX_EXCERPT_CHARS);
            total += excerpt.text().length();
        }
        assertFalse(excerpts.isEmpty());
        assertTrue(total <= HandoutRecall.MAX_TOTAL_CHARS, "total " + total);
    }

    @Test
    void cDefineSecretsInHandoutsAreMasked() throws HandoutException {
        var doc = source("h" + "6".repeat(32), "宏", Binding.course(), sections("f",
                "#define API_KEY \"handout-define-secret\"\nint ready(void) { return 1; }"));
        List<HandoutExcerpt> excerpts = HandoutRecall.recall(List.of(doc), "L1", "API_KEY 宏", "");
        assertFalse(excerpts.isEmpty());
        for (HandoutExcerpt excerpt : excerpts) {
            assertFalse(excerpt.text().contains("handout-define-secret"), excerpt.text());
        }
    }

    @Test
    void dataBoundaryMatchesThePromptBuilder() throws Exception {
        Field field = com.codementor.model.PromptBuilder.class.getDeclaredField("DATA_BOUNDARY");
        field.setAccessible(true);
        assertEquals(field.get(null), HandoutRecall.DATA_BOUNDARY);
    }

    @Test
    void nothingIsRecalledWithoutHandoutsOrQuery() throws Exception {
        assertTrue(HandoutRecall.recall(List.of(), "L1", "数组", "").isEmpty());
        var doc = source("h" + "5".repeat(32), "x", Binding.course(), sections("e", "数组"));
        assertTrue(HandoutRecall.recall(List.of(doc), "L1", "？？", "").isEmpty());
    }
}
