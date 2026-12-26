package com.codementor.model;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.diagnostic.Logger;

import java.util.function.BooleanSupplier;

/**
 * Shared OpenAI-compatible Chat Completions request construction and bounded protocol retry logic,
 * reused by both {@link ZhiPuModelClient} and {@link ConnectionTester}.
 */
final class ModelProtocol {

    private static final Logger LOG = Logger.getInstance(ModelProtocol.class);
    private static final Gson GSON = new Gson();

    static final int DEFAULT_MAX_TOKENS = 2_400;
    private static final int DEEPSEEK_STRUCTURED_MAX_TOKENS = 8_192;
    private static final double TEMPERATURE_DEFAULT = 0.3;
    private static final double TEMPERATURE_RETRY = 0.1;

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

    private ModelProtocol() {}

    @FunctionalInterface
    interface StructuredParser<T> {
        T parse(String content) throws JsonResponseParser.ParseException;
    }

    static <T> T sendAndParseWithRetry(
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

    static String buildRequestBody(
            ModelRequestConfig config,
            String systemPrompt,
            String userPrompt,
            boolean structuredOutput) {
        return buildRequestBody(config, systemPrompt, userPrompt, structuredOutput, DEFAULT_MAX_TOKENS);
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

    static String shortId(String requestId) {
        if (requestId == null) return "unknown";
        return requestId.substring(0, Math.min(8, requestId.length()));
    }
}
