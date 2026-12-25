package com.codementor.regression;

import com.codementor.course.CourseTutor;
import com.codementor.course.CourseTutor.Task;
import com.codementor.course.handout.HandoutExcerpt;
import com.codementor.course.handout.HandoutModels.Binding;
import com.codementor.course.handout.HandoutModels.Section;
import com.codementor.course.handout.HandoutRecall;
import com.codementor.lang.CFunctions;
import com.codementor.lang.CodeSourceLanguage;
import com.codementor.lang.FunctionSpan;
import com.codementor.lang.GoFunctions;
import com.codementor.lang.PythonFunctions;
import com.codementor.lang.PythonSourceLanguage;
import com.codementor.lang.SourceLanguages;
import com.codementor.model.PrivacyFilter;
import com.codementor.privacy.FileExclusionPolicy;
import com.codementor.review.ReviewContext;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 固定的 Python / Go / C / C++ 本地回归语料。
 *
 * <p>只验证函数边界、排除、脱敏、跟课请求和讲义检索，不调用真实模型。
 */
class MultilangLearningCorpusTest {

    @Test
    void validatesOfflineMultilangLearningScenarios() {
        List<CorpusCase> corpus = loadCorpus();
        assertTrue(corpus.size() >= 24, "语料不足 24 条：" + corpus.size());
        Map<String, Integer> byLanguage = new HashMap<>();
        Set<String> ids = new HashSet<>();
        FileExclusionPolicy exclusionPolicy = new FileExclusionPolicy("");

        for (CorpusCase item : corpus) {
            assertTrue(ids.add(item.id), "重复语料 ID：" + item.id);
            byLanguage.merge(item.language, 1, Integer::sum);
            assertEquals(
                    item.shouldExclude,
                    exclusionPolicy.evaluate(item.filePath).excluded(),
                    item.id);
            if (item.shouldExclude) continue;

            if (!item.expectedFunction.isBlank()) {
                assertEquals(item.expectedFunction, functionAt(item), item.id);
            }

            String masked = mask(item);
            if (!item.secretLiteral.isBlank()) {
                assertFalse(masked.contains(item.secretLiteral), item.id);
            }
            if (!item.safeSnippet.isBlank()) {
                assertTrue(masked.contains(item.safeSnippet), item.id + " 误遮：" + masked);
            }

            if (!item.question.isBlank()) {
                verifyTutorRequest(item);
            }
        }

        for (String language : List.of("Python", "Go", "C", "C++")) {
            assertTrue(byLanguage.getOrDefault(language, 0) >= 6, language + " 语料不足 6 条");
        }
    }

    private static void verifyTutorRequest(CorpusCase item) {
        int caret = item.code.indexOf(item.caretMarker);
        assertTrue(caret >= 0, item.id + " 找不到 caretMarker");
        ReviewContext context = attach(item, caret);
        List<HandoutExcerpt> handouts = List.of();
        if (!item.handoutText.isBlank()) {
            Section section = new Section();
            section.id = item.id;
            section.order = 0;
            section.locator = "第 1 页";
            section.heading = item.handoutTitle;
            section.text = item.handoutText;
            if (!item.secretLiteral.isBlank()) {
                section.text = item.handoutText + "\npassword = \"" + item.secretLiteral + "\"";
            }
            var source = new HandoutRecall.Source(
                    "h" + "a".repeat(32), item.handoutTitle, Binding.course(), List.of(section));
            handouts = HandoutRecall.recall(List.of(source), "L1", item.question, item.code);
            assertFalse(handouts.isEmpty(), item.id + " 讲义未命中");
            for (HandoutExcerpt excerpt : handouts) {
                if (!item.secretLiteral.isBlank()) {
                    assertFalse(excerpt.text().contains(item.secretLiteral), item.id);
                }
            }
        }
        var material = new CourseTutor.Material(
                "课节", "", "", List.of(), "", null, handouts);
        var request = CourseTutor.request(Task.QUESTION, material, context, item.language, item.question);
        JsonObject data = JsonParser.parseString(request.data()).getAsJsonObject();
        assertEquals(item.language, data.get("code_language").getAsString(), item.id);
        assertTrue(data.has("code_context"), item.id);
        assertFalse(data.has("java_context"), item.id);
        if (!item.secretLiteral.isBlank()) {
            assertFalse(request.data().contains(item.secretLiteral), item.id);
            assertFalse(request.code().contains(item.secretLiteral), item.id);
        }
        if (!item.safeSnippet.isBlank()) {
            assertTrue(data.get("code_context").getAsString().contains(item.safeSnippet), item.id);
            assertTrue(request.code().contains(item.safeSnippet), item.id);
        }
        String instructions = CourseTutor.instructions(request);
        assertTrue(instructions.startsWith("你是 JetBrains IDE 里的中文 " + item.language + " 入门导师。"), item.id);
        assertFalse(instructions.contains("IDEA"), item.id);
        assertFalse(instructions.contains("Java 入门导师"), item.id);
        assertTrue(instructions.contains("一个 " + item.language + " 知识点"), item.id);
        assertTrue(CourseTutor.instructions(Task.QUESTION).startsWith("你是 IDEA 里的中文 Java 入门导师。"));
    }

    private static ReviewContext attach(CorpusCase item, int caret) {
        return switch (item.language) {
            case "Python" -> {
                var attached = PythonSourceLanguage.attach(item.code, caret, caret, caret, false);
                assertNotNull(attached, item.id);
                yield PythonSourceLanguage.context(item.filePath, true, attached, 1L);
            }
            case "Go" -> {
                var attached = CodeSourceLanguage.attachGo(item.code, caret, caret, caret, false);
                assertNotNull(attached, item.id);
                yield CodeSourceLanguage.context(item.filePath, true, SourceLanguages.GO, attached, 1L);
            }
            case "C", "C++" -> {
                var attached = CodeSourceLanguage.attachC(item.code, caret, caret, caret, false);
                assertNotNull(attached, item.id);
                yield CodeSourceLanguage.context(item.filePath, true, item.language, attached, 1L);
            }
            default -> throw new IllegalStateException(item.language);
        };
    }

    private static String functionAt(CorpusCase item) {
        int caret = item.code.indexOf(item.caretMarker);
        assertTrue(caret >= 0, item.id + " 找不到 caretMarker");
        return switch (item.language) {
            case "Python" -> {
                PythonFunctions.Function function = PythonFunctions.enclosing(item.code, caret);
                assertNotNull(function, item.id);
                yield function.qualifiedName();
            }
            case "Go" -> {
                FunctionSpan function = GoFunctions.enclosing(item.code, caret);
                assertNotNull(function, item.id);
                yield function.qualifiedName();
            }
            case "C", "C++" -> {
                FunctionSpan function = CFunctions.enclosing(item.code, caret);
                assertNotNull(function, item.id);
                yield function.qualifiedName();
            }
            default -> throw new IllegalStateException(item.language);
        };
    }

    private static String mask(CorpusCase item) {
        return "Python".equals(item.language)
                ? PrivacyFilter.mask(item.code)
                : PrivacyFilter.maskSourceCode(item.code);
    }

    private static List<CorpusCase> loadCorpus() {
        var stream = MultilangLearningCorpusTest.class.getResourceAsStream(
                "/regression/multilang-learning-corpus.json");
        assertNotNull(stream);
        try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            return new Gson().fromJson(
                    reader,
                    new TypeToken<List<CorpusCase>>() {}.getType());
        } catch (Exception e) {
            throw new IllegalStateException("读取多语言回归语料失败", e);
        }
    }

    private static final class CorpusCase {
        private String id;
        private String language;
        private String filePath;
        private String code;
        private String caretMarker;
        private String expectedFunction;
        private boolean shouldExclude;
        private String secretLiteral;
        private String safeSnippet;
        private String question;
        private String handoutTitle;
        private String handoutText;
    }
}
