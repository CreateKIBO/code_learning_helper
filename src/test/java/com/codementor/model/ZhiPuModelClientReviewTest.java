package com.codementor.model;

import com.codementor.review.GuideStep;
import com.codementor.review.ReviewContext;
import com.codementor.review.ReviewResult;
import com.codementor.review.ReviewService;
import com.codementor.review.ReviewMode;
import com.codementor.privacy.SendPreviewFormatter;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.codementor.settings.CodeMentorSettings;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.codementor.course.handout.HandoutMemory;
import com.codementor.course.handout.HandoutImporter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ZhiPuModelClientReviewTest {

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) server.stop(0);
    }

    @Test
    void handoutOrganizationUsesPreviewPayloadAndHonorsRevokedConsentBeforeRetry() throws Exception {
        List<String> bodies = new CopyOnWriteArrayList<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat", exchange -> {
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, successResponse(bodies.size() == 1
                    ? "{\"points\":[{\"section\":1,\"concept\":\"数组\",\"note\":\"检查范围\",\"quote\":\"数组下标\"}]}"
                    : "{\"points\":[]}"));
        });
        server.start();
        var config = new ModelRequestConfig("http://127.0.0.1:" + server.getAddress().getPort() + "/chat",
                "test-model", CodeMentorSettings.TeachingLevel.JAVAWEB, ModelRequestConfig.CURRENT_PROMPT_SCHEMA);
        var client = new ZhiPuModelClient(HttpClient.newHttpClient(), () -> "test-key");
        try {
            var request = HandoutMemory.prepare(HandoutImporter.paste("课件", "数组下标从零开始。").sections());
            var result = new java.util.concurrent.CompletableFuture<List<HandoutMemory.Point>>();
            client.organizeHandout(config, request, "handout-1", () -> true, result::complete,
                    error -> result.completeExceptionally(new AssertionError(error)));
            assertEquals("数组", result.get(5, TimeUnit.SECONDS).get(0).concept());
            var messages = com.google.gson.JsonParser.parseString(bodies.get(0)).getAsJsonObject().getAsJsonArray("messages");
            assertEquals(request.data(), messages.get(1).getAsJsonObject().get("content").getAsString());
            var failure = new java.util.concurrent.CompletableFuture<String>();
            client.organizeHandout(config, request, "handout-2", () -> bodies.size() == 1,
                    points -> failure.complete("unexpected"), failure::complete);
            assertTrue(failure.get(5, TimeUnit.SECONDS).contains("授权"));
            assertEquals(2, bodies.size());
        } finally {
            client.shutdown();
        }
    }

    @Test
    void mentorReviewRecoversFromEmptyProviderContent() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        List<String> requestBodies = new CopyOnWriteArrayList<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat", exchange -> {
            requestBodies.add(new String(
                    exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (attempts.incrementAndGet() == 1) {
                respond(exchange, reasoningOnlyResponse());
            } else {
                respond(exchange, successResponse(
                        "{\"summary\":\"这个小方法职责清晰。\",\"suggestions\":[]}"));
            }
        });
        server.start();

        ModelRequestConfig config = new ModelRequestConfig(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/chat",
                "test-model",
                CodeMentorSettings.TeachingLevel.JAVAWEB,
                ModelRequestConfig.CURRENT_PROMPT_SCHEMA);
        ZhiPuModelClient client = new ZhiPuModelClient(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build(),
                () -> "test-key");
        CountDownLatch completed = new CountDownLatch(1);
        AtomicReference<ReviewResult> result = new AtomicReference<>();
        AtomicReference<String> failure = new AtomicReference<>();

        client.review(config, context(), "review-empty-retry", new ReviewService.Callback() {
            @Override
            public void onSuccess(ReviewResult reviewResult) {
                result.set(reviewResult);
                completed.countDown();
            }

            @Override
            public void onFailure(String errorMessage) {
                failure.set(errorMessage);
                completed.countDown();
            }
        });

        assertTrue(completed.await(5, TimeUnit.SECONDS), "mentor callback timed out");
        assertNull(failure.get(), failure.get());
        assertNotNull(result.get());
        assertEquals("这个小方法职责清晰。", result.get().summary());
        assertEquals(2, attempts.get());
        assertEquals(2, requestBodies.size());
        assertTrue(requestBodies.get(1).contains("完整 JSON"));
        assertFalse(requestBodies.get(1).contains("逐字复制"));
    }

    @Test
    void nextStepMasksGoalAndRejectsEvidenceOutsideTheSelectionBeforeRetrying() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        List<String> bodies = new CopyOnWriteArrayList<>();
        String target = "return left + right;";
        String background = "int add(int left, int right)";
        ReviewContext context = new ReviewContext("src/Demo.java", "选中代码", target,
                "// 所在方法背景\n" + background + "\n// 分析目标：选中代码\n" + target,
                false, 1L, "selection", -1, -1)
                .withReviewMode(ReviewMode.NEXT_STEP)
                .withProjectRules("本次学习目标：添加边界校验。apiKey = \"goal-secret-value\"");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat", exchange -> {
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            JsonObject task = new JsonObject();
            task.addProperty("category", "JAVA_USAGE");
            task.addProperty("certainty", "MEDIUM");
            task.addProperty("title", "明确边界输入");
            task.addProperty("evidence", attempts.incrementAndGet() == 1 ? background : target);
            task.addProperty("hint", "极值输入会怎样？");
            task.addProperty("explanation", "先定义边界再动手实现。");
            task.addProperty("example", "");
            task.addProperty("knowledgePoint", "整数边界");
            task.addProperty("verificationCriteria", "列出正常值和极值的预期结果");
            task.addProperty("nextStep", "先写出两个边界输入的预期结果");
            task.addProperty("selfCheckQuestion", "相加溢出时你期望怎样处理？");
            JsonArray tasks = new JsonArray();
            tasks.add(task);
            JsonObject response = new JsonObject();
            response.addProperty("summary", "从当前加法语句出发明确边界");
            response.add("suggestions", tasks);
            respond(exchange, successResponse(response.toString()));
        });
        server.start();
        ZhiPuModelClient client = new ZhiPuModelClient(HttpClient.newHttpClient(), () -> "test-key");
        ModelRequestConfig config = new ModelRequestConfig(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/chat", "test-model",
                CodeMentorSettings.TeachingLevel.BEGINNER, ModelRequestConfig.CURRENT_PROMPT_SCHEMA);
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<ReviewResult> result = new AtomicReference<>();
        AtomicReference<String> failure = new AtomicReference<>();
        client.review(config, context, "next-step", new ReviewService.Callback() {
            @Override
            public void onSuccess(ReviewResult value) {
                result.set(value);
                done.countDown();
            }
            @Override
            public void onFailure(String message) {
                failure.set(message);
                done.countDown();
            }
        });
        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertNull(failure.get(), failure.get());
        assertEquals(2, attempts.get());
        assertEquals(target, result.get().suggestions().get(0).getEvidence());
        assertFalse(SendPreviewFormatter.format(context, 32_000).contains("goal-secret-value"));
        for (String body : bodies) {
            assertTrue(body.contains("指导下一步编码"));
            assertTrue(body.contains("添加边界校验"));
            assertFalse(body.contains("goal-secret-value"));
        }
        assertTrue(bodies.get(1).contains("逐字复制"));
    }

    @Test
    void explanationKeepsGroundedPointsInsteadOfFailingWhenOnePointIsNotInTheTarget()
            throws Exception {
        String target = "return left + right;";
        AtomicInteger attempts = new AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat", exchange -> {
            attempts.incrementAndGet();
            respond(exchange, successResponse(explanation(
                    List.of(point(target), point("return Math.addExact(left, right);")),
                    List.of(new String[] {"return left + right;", "返回两数之和"},
                            new String[] {"log.debug(left);", "模型编造的步骤"})).toString()));
        });
        server.start();
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<ReviewResult> result = new AtomicReference<>();
        AtomicReference<String> failure = new AtomicReference<>();

        new ZhiPuModelClient(HttpClient.newHttpClient(), () -> "test-key").review(
                config(), context().withReviewMode(ReviewMode.EXPLAIN),
                "explain-partially-grounded", callback(done, result, failure));

        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertNull(failure.get(), failure.get());
        assertEquals(1, attempts.get());
        assertEquals("这个方法把两个数相加后返回。", result.get().summary());
        assertEquals(1, result.get().suggestions().size());
        assertEquals(target, result.get().suggestions().get(0).getEvidence());
        assertEquals(List.of("返回两数之和"),
                result.get().steps().stream().map(GuideStep::what).toList());
    }

    @Test
    void explanationRetriesWithEvidenceCorrectionWhenNoPointQuotesTheTarget() throws Exception {
        String target = "return left + right;";
        AtomicInteger attempts = new AtomicInteger();
        List<String> bodies = new CopyOnWriteArrayList<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat", exchange -> {
            bodies.add(new String(
                    exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, successResponse(explanation(
                    List.of(point(attempts.incrementAndGet() == 1
                            ? "return Math.addExact(left, right);" : target)),
                    List.of()).toString()));
        });
        server.start();
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<ReviewResult> result = new AtomicReference<>();
        AtomicReference<String> failure = new AtomicReference<>();

        new ZhiPuModelClient(HttpClient.newHttpClient(), () -> "test-key").review(
                config(), context().withReviewMode(ReviewMode.EXPLAIN),
                "explain-retry-with-correction", callback(done, result, failure));

        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertNull(failure.get(), failure.get());
        assertEquals(2, attempts.get());
        assertEquals(target, result.get().suggestions().get(0).getEvidence());
        assertFalse(bodies.get(0).contains("逐字复制"));
        assertTrue(bodies.get(1).contains("逐字复制"));
        assertTrue(bodies.get(1).contains("完整 JSON"));
    }

    private ModelRequestConfig config() {
        return new ModelRequestConfig(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/chat", "test-model",
                CodeMentorSettings.TeachingLevel.BEGINNER, ModelRequestConfig.CURRENT_PROMPT_SCHEMA);
    }

    private static ReviewService.Callback callback(
            CountDownLatch done,
            AtomicReference<ReviewResult> result,
            AtomicReference<String> failure) {
        return new ReviewService.Callback() {
            @Override
            public void onSuccess(ReviewResult reviewResult) {
                result.set(reviewResult);
                done.countDown();
            }

            @Override
            public void onFailure(String message) {
                failure.set(message);
                done.countDown();
            }
        };
    }

    private static JsonObject point(String evidence) {
        JsonObject point = new JsonObject();
        point.addProperty("category", "JAVA_USAGE");
        point.addProperty("certainty", "MEDIUM");
        point.addProperty("title", "return 把结果交还给调用方");
        point.addProperty("evidence", evidence);
        point.addProperty("hint", "如果没有 return，调用方能拿到结果吗？");
        point.addProperty("explanation", "return 后面的表达式就是方法的返回值。");
        point.addProperty("knowledgePoint", "return 语句");
        point.addProperty("verificationCriteria", "能说出 return 的作用");
        point.addProperty("nextStep", "把 return 去掉再观察编译错误");
        point.addProperty("selfCheckQuestion", "return 后面可以跟表达式吗？");
        return point;
    }

    /** 解释模式的完整响应：摘要、可选的逐段讲解和若干理解要点。 */
    private static JsonObject explanation(List<JsonObject> points, List<String[]> walkthrough) {
        JsonObject root = new JsonObject();
        root.addProperty("summary", "这个方法把两个数相加后返回。");
        JsonArray steps = new JsonArray();
        for (String[] step : walkthrough) {
            JsonObject object = new JsonObject();
            object.addProperty("code", step[0]);
            object.addProperty("what", step[1]);
            object.addProperty("why", "说明这一段的作用");
            steps.add(object);
        }
        root.add("walkthrough", steps);
        JsonArray suggestions = new JsonArray();
        for (JsonObject point : points) suggestions.add(point);
        root.add("suggestions", suggestions);
        return root;
    }

    private static ReviewContext context() {
        String code = "int add(int left, int right) { return left + right; }";
        return new ReviewContext(
                "src/Demo.java",
                "Demo#add(int,int)",
                code,
                "class Demo { " + code + " }",
                false,
                1L,
                "fingerprint",
                13,
                64);
    }

    private static String reasoningOnlyResponse() {
        return "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{"
                + "\"reasoning_content\":\"internal reasoning\",\"content\":\"\"}}]}";
    }

    private static String successResponse(String content) {
        return "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":"
                + jsonString(content) + "}}]}";
    }

    private static String jsonString(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static void respond(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
