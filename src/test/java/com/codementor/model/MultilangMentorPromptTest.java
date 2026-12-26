package com.codementor.model;

import com.codementor.context.TextContextExtractor;
import com.codementor.javaweb.JavaWebContext;
import com.codementor.lang.SourceLanguages;
import com.codementor.privacy.MaskedReviewPayload;
import com.codementor.review.ReviewContext;
import com.codementor.review.ReviewMode;
import com.codementor.review.ReviewResult;
import com.codementor.review.Suggestion;
import com.codementor.review.VerificationResult;
import com.codementor.settings.CodeMentorSettings;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MultilangMentorPromptTest {
    private static final List<Sample> SAMPLES = List.of(
            new Sample(SourceLanguages.PYTHON, """
                    import os
                    def load():
                        password = "hunter2pass"
                        token = os.getenv("APP_TOKEN")
                        return token
                    """, "return token"),
            new Sample(SourceLanguages.GO, """
                    package store
                    import "os"
                    func Save() string {
                        password := "hunter2pass"
                        secret := os.Getenv("APP_SECRET")
                        return secret
                    }
                    """, "return secret"),
            new Sample(SourceLanguages.C, """
                    #define DB_PASSWORD "hunter2pass"
                    const char *home(void) {
                        const char *password = "hunter2pass";
                        return getenv("HOME");
                    }
                    """, "return getenv"),
            new Sample(SourceLanguages.CPP, """
                    #define API_KEY "hunter2pass"
                    int add(int price) {
                        const char *password = "hunter2pass";
                        return price;
                    }
                    """, "return price"));

    @Test
    void javaPromptsStayOnTheExistingBuilders() {
        String system = PromptBuilder.buildSystemPrompt(ReviewMode.REVIEW, "");
        assertEquals(PromptBuilder.buildSystemPrompt(ReviewMode.REVIEW), system);
        assertTrue(system.contains("IntelliJ IDEA"));
        assertTrue(system.contains("Java 学习导师"));
    }

    @Test
    void multilangPromptsCoverEveryMentorOperationWithoutJavaLeakage() {
        for (Sample sample : SAMPLES) {
            ReviewContext context = extract(sample);
            for (ReviewMode mode : ReviewMode.values()) {
                String system = PromptBuilder.buildSystemPrompt(mode, sample.language);
                String user = PromptBuilder.buildUserPrompt(
                        context.getModelContext(),
                        CodeMentorSettings.TeachingLevel.BEGINNER,
                        JavaWebContext.unknown(),
                        "",
                        mode,
                        false,
                        "",
                        "",
                        sample.language);
                assertLanguageSafe(system, sample.language);
                assertLanguageSafe(user, sample.language);
                assertTrue(user.contains("SOURCE_CODE"));
                assertFalse(user.contains("JAVA_CODE"));
                assertFalse(user.contains("JavaWeb"));
            }
            String verification = PromptBuilder.buildVerificationSystemPrompt(sample.language);
            String followUp = PromptBuilder.buildFollowUpSystemPrompt(sample.language);
            assertLanguageSafe(verification, sample.language);
            assertLanguageSafe(followUp, sample.language);
            String followUser = PromptBuilder.buildFollowUpUserPrompt(
                    context.getModelContext(),
                    suggestion(sample.needle),
                    "这里为什么这样写？",
                    CodeMentorSettings.TeachingLevel.INTERMEDIATE,
                    JavaWebContext.unknown(),
                    "",
                    "",
                    sample.language);
            assertTrue(followUser.contains("SOURCE_CODE"));
            assertFalse(followUser.contains("当前 JavaWeb 角色"));
        }
    }

    @Test
    void maskingKeepsEnvironmentLookupsAndHidesSecrets() {
        for (Sample sample : SAMPLES) {
            ReviewContext context = extract(sample);
            MaskedReviewPayload payload = MaskedReviewPayload.from(context);
            assertFalse(payload.modelContext().contains("hunter2pass"), sample.language);
            assertTrue(payload.modelContext().contains("***"), sample.language);
            if (SourceLanguages.PYTHON.equals(sample.language)) {
                assertTrue(context.getCode().contains("os.getenv(\"APP_TOKEN\")"));
            }
            if (SourceLanguages.GO.equals(sample.language)) {
                assertTrue(context.getCode().contains("os.Getenv(\"APP_SECRET\")"));
            }
            if (SourceLanguages.C.equals(sample.language)) {
                assertTrue(context.getCode().contains("getenv(\"HOME\")"));
                ReviewContext define = selection(sample, "#define DB_PASSWORD \"hunter2pass\"");
                assertFalse(MaskedReviewPayload.from(define).modelContext().contains("hunter2pass"));
                assertTrue(define.getCode().contains("#define DB_PASSWORD \"***\""));
            }
            if (SourceLanguages.CPP.equals(sample.language)) {
                ReviewContext define = selection(sample, "#define API_KEY \"hunter2pass\"");
                assertFalse(MaskedReviewPayload.from(define).modelContext().contains("hunter2pass"));
                assertTrue(define.getCode().contains("#define API_KEY \"***\""));
            }
        }
    }

    @Test
    void languageUsageJsonParsesAndGroundsAgainstTheSentSource() throws Exception {
        for (Sample sample : SAMPLES) {
            ReviewContext context = extract(sample);
            String evidence = sample.needle;
            String json = """
                    {
                      "summary": "可见函数返回一个值",
                      "suggestions": [{
                        "category": "LANGUAGE_USAGE",
                        "certainty": "MEDIUM",
                        "title": "看清返回值",
                        "evidence": "%s",
                        "hint": "返回值从哪里来？",
                        "explanation": "这一行把结果交回调用方。",
                        "example": "",
                        "knowledgePoint": "返回值",
                        "verificationCriteria": "能指出返回语句",
                        "nextStep": "用自己的话说明返回值",
                        "selfCheckQuestion": "谁接收这个返回值？"
                      }]
                    }
                    """.formatted(evidence);
            ReviewResult parsed = JsonResponseParser.parseReview(json, ReviewMode.REVIEW);
            assertEquals(Suggestion.Category.LANGUAGE_USAGE, parsed.suggestions().get(0).getCategory());
            EvidenceGroundingValidator.requireGrounded(parsed, context.getModelContext(), context.getCode());

            String explain = """
                    {
                      "summary": "这个函数返回一个值",
                      "walkthrough": [{"code": "%s", "what": "返回结果", "why": "把结果交给调用方"}],
                      "suggestions": [{
                        "category": "LANGUAGE_USAGE",
                        "certainty": "MEDIUM",
                        "title": "返回值",
                        "evidence": "%s",
                        "hint": "调用方拿到什么？",
                        "explanation": "返回语句结束这次调用。",
                        "example": "",
                        "knowledgePoint": "返回值",
                        "verificationCriteria": "能说明返回值",
                        "nextStep": "顺着调用方继续读",
                        "selfCheckQuestion": "没有 return 会怎样？"
                      }]
                    }
                    """.formatted(evidence, evidence);
            ReviewResult explained = JsonResponseParser.parseReview(explain, ReviewMode.EXPLAIN);
            EvidenceGroundingValidator.keepGroundedPoints(explained, context.getModelContext(), context.getCode());

            String next = """
                    {
                      "summary": "函数已经能返回结果",
                      "roadmap": [{"step": "先核对返回值", "why": "这是当前可见的下一步"}],
                      "suggestions": [{
                        "category": "LANGUAGE_USAGE",
                        "certainty": "MEDIUM",
                        "title": "核对返回值",
                        "evidence": "%s",
                        "hint": "调用方期望什么？",
                        "explanation": "先确认当前返回是否符合预期。",
                        "example": "",
                        "knowledgePoint": "返回值",
                        "verificationCriteria": "能说出期望返回值",
                        "nextStep": "写下期望的返回值",
                        "selfCheckQuestion": "空输入时返回什么？"
                      }]
                    }
                    """.formatted(evidence);
            JsonResponseParser.parseReview(next, ReviewMode.NEXT_STEP);

            VerificationResult verification = JsonResponseParser.parseVerification("""
                    {"status":"RESOLVED","evidence":"%s","nextHint":""}
                    """.formatted(evidence));
            EvidenceGroundingValidator.requireGrounded(
                    verification, context.getModelContext(), context.getCode());
        }
    }

    private static void assertLanguageSafe(String prompt, String language) {
        assertTrue(prompt.contains(language), prompt);
        assertFalse(prompt.contains("IDEA"), prompt);
        assertFalse(prompt.contains("Java 学习导师"), prompt);
        assertFalse(prompt.contains("JavaWeb"), prompt);
        assertFalse(prompt.contains("IntelliJ"), prompt);
    }

    private static ReviewContext selection(Sample sample, String selected) {
        int start = sample.source.indexOf(selected);
        ReviewContext context = TextContextExtractor.extractText(
                "demo", true, sample.language, sample.source, start, start + selected.length(), start, true, 1L);
        if (context == null) throw new AssertionError(sample.language);
        return context;
    }

    private static ReviewContext extract(Sample sample) {
        int caret = sample.source.indexOf(sample.needle);
        ReviewContext context = TextContextExtractor.extractText(
                "demo", true, sample.language, sample.source, caret, caret, caret, false, 1L);
        if (context == null) throw new AssertionError(sample.language);
        return context;
    }

    private static Suggestion suggestion(String evidence) {
        return new Suggestion.Builder()
                .id("S1")
                .category(Suggestion.Category.LANGUAGE_USAGE)
                .certainty(Suggestion.Certainty.MEDIUM)
                .title("返回值")
                .evidence(evidence)
                .explanation("返回结果")
                .build();
    }

    private record Sample(String language, String source, String needle) {}
}
