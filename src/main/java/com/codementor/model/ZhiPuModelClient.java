package com.codementor.model;

import com.codementor.practice.Exercise;
import com.codementor.practice.ExerciseRequest;
import com.codementor.privacy.MaskedReviewPayload;
import com.codementor.review.CancellableRequest;
import com.codementor.review.FollowUpRequest;
import com.codementor.review.ReviewContext;
import com.codementor.review.ReviewMode;
import com.codementor.review.ReviewResult;
import com.codementor.review.ReviewService;
import com.codementor.review.Suggestion;
import com.codementor.review.VerificationRequest;
import com.codementor.review.VerificationResult;
import com.codementor.settings.ApiKeyStore;
import com.codementor.course.CourseTutor;
import com.codementor.course.handout.HandoutMemory;
import com.codementor.course.handout.HandoutPoints;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.util.concurrency.AppExecutorUtil;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * GLM/OpenAI-compatible model client. Every operation uses the immutable configuration supplied
 * by its coordinator; mutable settings are never reread in the worker thread.
 */
public final class ZhiPuModelClient implements ReviewService {

    private static final Logger LOG = Logger.getInstance(ZhiPuModelClient.class);
    private static final Gson GSON = new Gson();
    private static final int DEFAULT_MAX_TOKENS = 2_400;
    private static final int HANDOUT_POINTS_MAX_TOKENS = 1_200;
    /**
     * 评审 / 解释 / 下一步指导的输出上限。解释模式新增了逐段讲解和“为什么这样写”等字段，
     * 2,400 个 token 容易把 JSON 截断成无法解析的半截，因此单独放宽；其余操作不变。
     * 取 4,000 而不是 4,096：部分旧模型（如 GLM-4-Plus）的输出上限是 4K，超出会被服务端拒绝。
     */
    private static final int REVIEW_MAX_TOKENS = 4_000;
    private static final int DEEPSEEK_STRUCTURED_MAX_TOKENS = 8_192;
    private static final String STRUCTURED_RETRY_INSTRUCTION =
            "上一次响应没有产生可解析的最终答案。请跳过思考过程，"
                    + "从字符 { 开始，立即只输出符合既定 schema 的完整 JSON；"
                    + "不要 markdown、前言、解释或空白占位。";
    private static final String TEXT_RETRY_INSTRUCTION =
            "上一次响应没有产生符合要求的最终答案。请立即直接回答，"
                    + "不要输出思考过程，并严格遵守上一条消息的格式要求。";
    /**
     * 证据校验失败时追加的纠正要求。只重发原请求时模型并不知道 evidence 哪里不合格，
     * 低温重试往往给出同样的证据；明确指出问题并重申逐字复制，重试才可能得到有据的结果。
     */
    private static final String EVIDENCE_CORRECTION =
            "上一次输出中的 evidence 不是“分析目标”源码中的连续原文，已被拒绝。"
                    + "本次每条 evidence 都必须逐字复制分析目标源码里连续 "
                    + EvidenceGroundingValidator.MIN_NORMALIZED_EVIDENCE_CHARS + "~"
                    + EvidenceGroundingValidator.MAX_NORMALIZED_EVIDENCE_CHARS
                    + " 个字符，不得改写、省略或拼接，也不得引用所在方法背景、方法签名或诊断摘要。";
    static final Duration MENTOR_REQUEST_TIMEOUT = Duration.ofSeconds(120);
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    private static final double TEMPERATURE_DEFAULT = 0.3;
    private static final double TEMPERATURE_RETRY = 0.1;

    private final ModelHttpTransport transport;
    private final Supplier<String> apiKeySupplier;
    private final ExecutorService workerExecutor;

    public ZhiPuModelClient() {
        this(HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .build(), ApiKeyStore::getApiKey);
    }

    ZhiPuModelClient(HttpClient client) {
        this(client, ApiKeyStore::getApiKey);
    }

    ZhiPuModelClient(HttpClient client, Supplier<String> apiKeySupplier) {
        this(client, apiKeySupplier, AppExecutorUtil.createBoundedApplicationPoolExecutor(
                "CodeMentor Model IO", 4));
    }

    ZhiPuModelClient(
            HttpClient client,
            Supplier<String> apiKeySupplier,
            ExecutorService workerExecutor) {
        transport = new ModelHttpTransport(client, MENTOR_REQUEST_TIMEOUT);
        this.apiKeySupplier = Objects.requireNonNull(apiKeySupplier, "apiKeySupplier");
        this.workerExecutor = Objects.requireNonNull(workerExecutor, "workerExecutor");
    }

    /** 释放模型 IO 线程池；由 CodeMentorService 在应用关闭时调用。 */
    public void shutdown() {
        workerExecutor.shutdown();
    }

    @Override
    public CancellableRequest review(
            ModelRequestConfig config,
            ReviewContext context,
            String requestId,
            Callback callback) {
        return startWorker(() -> doReview(config, context, requestId, callback));
    }

    @Override
    public CancellableRequest verify(
            ModelRequestConfig config,
            VerificationRequest request,
            String requestId,
            VerificationCallback callback) {
        return startWorker(() -> doVerification(config, request, requestId, callback));
    }

    @Override
    public CancellableRequest followUp(
            ModelRequestConfig config,
            FollowUpRequest request,
            String requestId,
            FollowUpCallback callback) {
        return startWorker(() -> doFollowUp(config, request, requestId, callback));
    }

    @Override
    public CancellableRequest generateExercise(
            ModelRequestConfig config,
            ExerciseRequest request,
            String requestId,
            ExerciseCallback callback) {
        return startWorker(() -> doExercise(config, request, requestId, callback));
    }

    public CancellableRequest tutorCourse(
            ModelRequestConfig config,
            CourseTutor.Request request,
            String requestId,
            BooleanSupplier stillAllowed,
            Consumer<CourseTutor.Reply> success,
            Consumer<String> failure) {
        return startWorker(() -> executeOperation(requestId, "跟课辅导",
                new OperationMessages("", "跟课结果格式不正确：", "跟课请求失败：", "跟课请求失败，请重试。"),
                apiKey -> {

                    String body = buildRequestBody(config, CourseTutor.instructions(request),
                            request.data(), true, DEFAULT_MAX_TOKENS);
                    return sendAndParseWithRetry(transport, config, apiKey, body, requestId, "跟课辅导", stillAllowed,
                            content -> {
                                try {
                                    return CourseTutor.parse(request, content);
                                } catch (RuntimeException invalid) {
                                    throw new JsonResponseParser.ParseException("请重试以获取可核对的结果");
                                }
                            });
                },
                success, failure));
    }

    /**
     * 「生成本集学习重点」: exactly one model call with the handout sections already shown in the preview. The reply
     * is checked against those sections ({@link HandoutPoints#parse}); unlike other requests there is no automatic
     * second attempt, because the preview promised a single call. Nothing is stored here.
     */
    public CancellableRequest summarizeHandoutPoints(
            ModelRequestConfig config,
            HandoutPoints.Input input,
            String requestId,
            BooleanSupplier stillAllowed,
            Consumer<java.util.List<HandoutPoints.Point>> success,
            Consumer<String> failure) {
        return startWorker(() -> executeOperation(requestId, "学习重点",
                new OperationMessages("", "", "学习重点生成失败：", "学习重点生成失败，没有保存，可以稍后重试。"),
                apiKey -> {
                    if (!stillAllowed.getAsBoolean()) {
                        throw new ModelHttpTransport.ApiException("模型设置或发送授权已变化，没有保存，请重试。");
                    }
                    String body = buildRequestBody(config, HandoutPoints.instructions(), input.data(), true,
                            HANDOUT_POINTS_MAX_TOKENS);
                    String content;
                    try {
                        content = transport.send(config, apiKey, body);
                    } catch (ModelHttpTransport.EmptyContentException empty) {
                        throw new ModelHttpTransport.ApiException(empty.getMessage() + "，没有保存，可以稍后重试。");
                    }
                    if (!stillAllowed.getAsBoolean()) {
                        throw new ModelHttpTransport.ApiException("模型设置或发送授权已变化，没有保存，请重试。");
                    }
                    try {
                        return HandoutPoints.parse(input, content);
                    } catch (IllegalArgumentException unverified) {
                        // A fixed message without model text; the caller shows it as is.
                        LOG.warn("[" + shortId(requestId) + "] 学习重点未通过讲义核对");
                        throw new PointsRejected();
                    }
                },
                success, failure));
    }

    /** The reply did not give 3–5 points that could be checked against the handout. */
    private static final class PointsRejected extends JsonResponseParser.ParseException {
        PointsRejected() {
            super(HandoutPoints.UNVERIFIED);
        }
    }

    public CancellableRequest organizeHandout(ModelRequestConfig config, HandoutMemory.Request request,
            String requestId, BooleanSupplier allowed, Consumer<List<HandoutMemory.Point>> success, Consumer<String> failure) {
        return startWorker(() -> executeOperation(requestId, "整理讲义",
                new OperationMessages("", "讲义记忆格式不正确：", "整理讲义失败：", "整理讲义失败，请重试。"),
                apiKey -> {
                    String body = buildRequestBody(config, HandoutMemory.INSTRUCTIONS, request.data(), true, DEFAULT_MAX_TOKENS);
                    return sendAndParseWithRetry(transport, config, apiKey, body, requestId, "整理讲义", allowed,
                            content -> {
                                try {
                                    return HandoutMemory.parse(request, content);
                                } catch (RuntimeException invalid) {
                                    throw new JsonResponseParser.ParseException("未返回可核对原文的知识点。");
                                }
                            });
                }, success, failure));
    }

    private CancellableRequest startWorker(Runnable task) {
        // 模型请求是长达 120 秒的阻塞 IO；专用有界池避免评审/验证/追问/练习并发时
        // 占满 AppExecutorUtil 共享池，饿死平台上其他短时任务。
        Future<?> future = workerExecutor.submit(task);
        return CancellableRequest.forFuture(future);
    }

    private void doReview(
            ModelRequestConfig config,
            ReviewContext context,
            String requestId,
            Callback callback) {
        executeOperation(
                requestId,
                "评审",
                new OperationMessages(
                        "模型建议无法从当前可见代码中核对，请重试。",
                        "模型返回格式不正确：",
                        "",
                        "评审失败，请稍后重试"),
                apiKey -> {
                    MaskedReviewPayload payload = MaskedReviewPayload.from(context);
                    String userPrompt = PromptBuilder.buildUserPrompt(
                            payload.modelContext(),
                            config.teachingLevel(),
                            context.getJavaWebContext(),
                            payload.projectRules(),
                            context.getReviewMode(),
                            context.isTruncated(),
                            payload.projectKnowledge(),
                            payload.learnerMemory(),
                            context.getSourceLanguage());
                    String maskedCode = maskCode(context, context.getCode());
                    String requestBody = buildRequestBody(
                            config,
                            PromptBuilder.buildSystemPrompt(context.getReviewMode(), context.getSourceLanguage()),
                            userPrompt,
                            true,
                            REVIEW_MAX_TOKENS);
                    return sendAndParseWithRetry(
                            config,
                            apiKey,
                            requestBody,
                            requestId,
                            "评审",
                            content -> groundReview(
                                    JsonResponseParser.parseReview(
                                            content, context.getReviewMode()),
                                    payload.modelContext(),
                                    maskedCode,
                                    context.getReviewMode()));
                },
                callback::onSuccess,
                callback::onFailure);
    }

    /**
     * 评审和下一步指导的每条建议都必须有据，否则重试；解释模式只丢弃证据无法核对的要点，
     * 因为它不进入修改验证流程，丢掉一条仍好过让整次讲解失败。
     */
    private static ReviewResult groundReview(
            ReviewResult result,
            String sentModelContext,
            String maskedCode,
            ReviewMode mode)
            throws JsonResponseParser.ParseException {
        ReviewResult grounded = mode == ReviewMode.EXPLAIN
                ? EvidenceGroundingValidator.keepGroundedPoints(result, sentModelContext, maskedCode)
                : EvidenceGroundingValidator.requireGrounded(result, sentModelContext, maskedCode);
        return EvidenceGroundingValidator.keepGroundedSteps(grounded, sentModelContext, maskedCode);
    }

    private void doVerification(
            ModelRequestConfig config,
            VerificationRequest request,
            String requestId,
            VerificationCallback callback) {
        executeOperation(
                requestId,
                "修改验证",
                new OperationMessages(
                        "模型验证结论无法从当前代码中核对，请重试。",
                        "修改验证返回格式不正确：",
                        "",
                        "修改验证失败，请稍后重试"),
                apiKey -> {
                    ReviewContext current = request.getCurrentContext();
                    String userPrompt = maskCode(current, PromptBuilder.buildVerificationUserPrompt(
                            request.getOriginalContext().getModelContext(),
                            current.getModelContext(),
                            request.getSuggestion(),
                            current.getSourceLanguage()));
                    String maskedCurrentContext = maskCode(current, current.getModelContext());
                    String maskedCurrentCode = maskCode(current, current.getCode());
                    String body = buildRequestBody(
                            config,
                            PromptBuilder.buildVerificationSystemPrompt(current.getSourceLanguage()),
                            userPrompt,
                            true);
                    return sendAndParseWithRetry(
                            config,
                            apiKey,
                            body,
                            requestId,
                            "修改验证",
                            content -> EvidenceGroundingValidator.requireGrounded(
                                    JsonResponseParser.parseVerification(content),
                                    maskedCurrentContext,
                                    maskedCurrentCode));
                },
                callback::onSuccess,
                callback::onFailure);
    }

    private void doFollowUp(
            ModelRequestConfig config,
            FollowUpRequest request,
            String requestId,
            FollowUpCallback callback) {
        executeOperation(
                requestId,
                "追问",
                new OperationMessages(
                        // 追问不经过证据校验器，不会抛出 GroundingException；占位保持骨架统一。
                        "",
                        "导师回答未满足学习格式：",
                        "追问失败：",
                        "追问失败，请稍后重试"),
                apiKey -> {
                    ReviewContext followContext = request.getContext();
                    String userPrompt = maskCode(followContext, PromptBuilder.buildFollowUpUserPrompt(
                            followContext.getModelContext(),
                            request.getSuggestion(),
                            request.getQuestion(),
                            config.teachingLevel(),
                            followContext.getJavaWebContext(),
                            followContext.getProjectKnowledge(),
                            followContext.getLearnerMemory(),
                            followContext.getSourceLanguage()));
                    String body = buildRequestBody(
                            config,
                            PromptBuilder.buildFollowUpSystemPrompt(followContext.getSourceLanguage()),
                            userPrompt,
                            false);
                    return sendAndParseWithRetry(
                            config,
                            apiKey,
                            body,
                            requestId,
                            "追问",
                            JsonResponseParser::parseFollowUp);
                },
                callback::onSuccess,
                callback::onFailure);
    }

    private static String maskCode(ReviewContext context, String value) {
        return context != null && !context.isJava()
                ? PrivacyFilter.maskSourceCode(value)
                : PrivacyFilter.mask(value);
    }

    private void doExercise(
            ModelRequestConfig config,
            ExerciseRequest request,
            String requestId,
            ExerciseCallback callback) {
        executeOperation(
                requestId,
                "小练习",
                new OperationMessages(
                        // 小练习不经过证据校验器，不会抛出 GroundingException；占位保持骨架统一。
                        "",
                        "小练习返回格式不正确：",
                        "",
                        "生成小练习失败，请稍后重试"),
                apiKey -> {
                    String userPrompt = PrivacyFilter.mask(
                            PromptBuilder.buildExerciseUserPrompt(request));
                    String body = buildRequestBody(
                            config,
                            PromptBuilder.buildExerciseSystemPrompt(),
                            userPrompt,
                            true);
                    return sendAndParseWithRetry(
                            config,
                            apiKey,
                            body,
                            requestId,
                            "小练习",
                            content -> JsonResponseParser.parseExercise(
                                    content, request.getKnowledgePoint()));
                },
                callback::onSuccess,
                callback::onFailure);
    }

    /** 四个模型操作的公共执行骨架：取 Key、执行任务、统一的失败分类与耗时日志。 */
    private <T> void executeOperation(
            String requestId,
            String operation,
            OperationMessages messages,
            ApiKeyTask<T> task,
            Consumer<T> onSuccess,
            Consumer<String> onFailure) {
        long startedAt = System.currentTimeMillis();
        try {
            String apiKey = requireApiKey();
            if (apiKey == null) {
                onFailure.accept(apiKeyMissingMessage());
                return;
            }
            T result = task.run(apiKey);
            if (!Thread.currentThread().isInterrupted()) onSuccess.accept(result);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (EvidenceGroundingValidator.GroundingException e) {
            onFailure.accept(messages.groundingFailure());
        } catch (JsonResponseParser.ParseException e) {
            onFailure.accept(messages.parsePrefix() + e.getMessage());
        } catch (ModelHttpTransport.ApiException e) {
            onFailure.accept(messages.apiPrefix().isEmpty()
                    ? e.getMessage()
                    : messages.apiPrefix() + e.getMessage());
        } catch (Exception e) {
            LOG.warn("[" + shortId(requestId) + "] " + operation + "内部异常", e);
            onFailure.accept(messages.genericFailure());
        } finally {
            logElapsed(requestId, operation, startedAt);
        }
    }

    private record OperationMessages(
            String groundingFailure,
            String parsePrefix,
            String apiPrefix,
            String genericFailure) {}

    @FunctionalInterface
    private interface ApiKeyTask<T> {
        T run(String apiKey) throws Exception;
    }

    private <T> T sendAndParseWithRetry(
            ModelRequestConfig config,
            String apiKey,
            String requestBody,
            String requestId,
            String operation,
            StructuredParser<T> parser)
            throws InterruptedException,
                    ModelHttpTransport.ApiException,
                    JsonResponseParser.ParseException {
        return sendAndParseWithRetry(
                transport,
                config,
                apiKey,
                requestBody,
                requestId,
                operation,
                parser);
    }

    private static <T> T sendAndParseWithRetry(
            ModelHttpTransport transport,
            ModelRequestConfig config,
            String apiKey,
            String requestBody,
            String requestId,
            String operation,
            StructuredParser<T> parser)
            throws InterruptedException,
                    ModelHttpTransport.ApiException,
                    JsonResponseParser.ParseException {
        return sendAndParseWithRetry(transport, config, apiKey, requestBody,
                requestId, operation, () -> true, parser);
    }

    private static <T> T sendAndParseWithRetry(
            ModelHttpTransport transport,
            ModelRequestConfig config,
            String apiKey,
            String requestBody,
            String requestId,
            String operation,
            BooleanSupplier stillAllowed,
            StructuredParser<T> parser)
            throws InterruptedException,
                    ModelHttpTransport.ApiException,
                    JsonResponseParser.ParseException {
        String attemptBody = requestBody;
        for (int attempt = 1; attempt <= 2; attempt++) {
            if (!stillAllowed.getAsBoolean()) {
                throw new ModelHttpTransport.ApiException("代码、模型设置或发送授权已变化，请重试。");
            }
            try {
                return parser.parse(transport.send(config, apiKey, attemptBody));
            } catch (ModelHttpTransport.EmptyContentException e) {
                LOG.warn("[" + shortId(requestId) + "] " + operation
                        + " 未收到最终答案（第 " + attempt + " 次）：" + e.getMessage());
                if (attempt == 2) throw e;
                attemptBody = buildProtocolRetryBody(requestBody);
            } catch (JsonResponseParser.ParseException e) {
                // 解析器的消息是固定文案、不含模型原文，可以安全写入日志并说明失败的具体原因。
                LOG.warn("[" + shortId(requestId) + "] " + operation
                        + " 响应格式校验失败（第 " + attempt + " 次）：" + e.getMessage());
                if (attempt == 2) throw e;
                attemptBody = buildProtocolRetryBody(
                        requestBody,
                        e instanceof EvidenceGroundingValidator.GroundingException);
            }
        }
        throw new IllegalStateException("unreachable retry state");
    }

    /** 供 ConnectionTester 复用同一重试骨架；固定使用评审 JSON 解析器。 */
    static ReviewResult sendAndParseForConnectionTest(
            ModelHttpTransport transport,
            ModelRequestConfig config,
            String apiKey,
            String requestBody,
            String requestId,
            String operation)
            throws InterruptedException,
                    ModelHttpTransport.ApiException,
                    JsonResponseParser.ParseException {
        return sendAndParseWithRetry(
                transport,
                config,
                apiKey,
                requestBody,
                requestId,
                operation,
                JsonResponseParser::parseReview);
    }

    @FunctionalInterface
    private interface StructuredParser<T> {
        T parse(String content) throws JsonResponseParser.ParseException;
    }

    static String buildRequestBody(
            ModelRequestConfig config,
            String systemPrompt,
            String userPrompt,
            boolean structuredOutput) {
        return buildRequestBody(
                config, systemPrompt, userPrompt, structuredOutput, DEFAULT_MAX_TOKENS);
    }

    static String buildRequestBody(
            ModelRequestConfig config,
            String systemPrompt,
            String userPrompt,
            boolean structuredOutput,
            int maxTokens) {
        JsonObject body = new JsonObject();
        boolean officialDeepSeek =
                ModelEndpointValidator.isOfficialDeepSeekEndpoint(config.endpoint());
        body.addProperty("model", config.model());
        body.addProperty("temperature", TEMPERATURE_DEFAULT);
        body.addProperty(
                "max_tokens",
                structuredOutput && officialDeepSeek
                        ? DEEPSEEK_STRUCTURED_MAX_TOKENS
                        : maxTokens);
        if (officialDeepSeek) {
            JsonObject thinking = new JsonObject();
            thinking.addProperty("type", "disabled");
            body.add("thinking", thinking);
        }
        if (structuredOutput) {
            JsonObject responseFormat = new JsonObject();
            responseFormat.addProperty("type", "json_object");
            body.add("response_format", responseFormat);
        }

        JsonArray messages = new JsonArray();
        messages.add(message("system", systemPrompt));
        messages.add(message("user", userPrompt));
        body.add("messages", messages);
        return GSON.toJson(body);
    }

    /** Changes the second attempt so providers with occasional empty JSON output do not replay it. */
    static String buildProtocolRetryBody(String requestBody) {
        return buildProtocolRetryBody(requestBody, false);
    }

    /** @param evidenceRejected 上一次失败是否因为 evidence 不在分析目标源码中。 */
    static String buildProtocolRetryBody(String requestBody, boolean evidenceRejected) {
        JsonObject body = JsonParser.parseString(requestBody).getAsJsonObject();
        JsonArray messages = body.getAsJsonArray("messages");
        JsonObject lastUserMessage = messages.get(messages.size() - 1).getAsJsonObject();
        String originalPrompt = lastUserMessage.get("content").getAsString();
        String retryInstruction = (body.has("response_format")
                ? STRUCTURED_RETRY_INSTRUCTION
                : TEXT_RETRY_INSTRUCTION)
                + (evidenceRejected ? EVIDENCE_CORRECTION : "");
        lastUserMessage.addProperty("content", originalPrompt + "\n\n" + retryInstruction);
        body.addProperty("temperature", TEMPERATURE_RETRY);
        return GSON.toJson(body);
    }

    private static JsonObject message(String role, String content) {
        JsonObject message = new JsonObject();
        message.addProperty("role", role);
        message.addProperty("content", content);
        return message;
    }

    private String requireApiKey() {
        String apiKey = apiKeySupplier.get();
        return apiKey == null || apiKey.isBlank() ? null : apiKey;
    }

    private static String apiKeyMissingMessage() {
        return "请先在 Settings → Tools → CodeMentor 配置 API Key";
    }

    private static void logElapsed(String requestId, String operation, long startedAt) {
        LOG.info("[" + shortId(requestId) + "] " + operation + "耗时 "
                + (System.currentTimeMillis() - startedAt) + "ms");
    }

    private static String shortId(String requestId) {
        if (requestId == null) return "unknown";
        return requestId.substring(0, Math.min(8, requestId.length()));
    }
}
