package com.codementor.model;

import com.codementor.review.GuideStep;
import com.codementor.review.ReviewResult;
import com.codementor.review.Suggestion;
import com.codementor.review.VerificationResult;
import com.intellij.openapi.diagnostic.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Rejects model suggestions whose claimed evidence cannot be found in the sent context. */
final class EvidenceGroundingValidator {

    /** 证据长度的合法区间；PromptBuilder 用同一常量生成提示词，避免校验与提示脱节。 */
    static final int MIN_NORMALIZED_EVIDENCE_CHARS = 8;
    static final int MAX_NORMALIZED_EVIDENCE_CHARS = 160;
    /** 逐段讲解的代码片段允许比建议证据更短（如 {@code i++}），但不能短到没有定位意义。 */
    static final int MIN_NORMALIZED_STEP_CODE_CHARS = 3;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Logger LOG = Logger.getInstance(EvidenceGroundingValidator.class);

    private EvidenceGroundingValidator() {}

    static final class GroundingException extends JsonResponseParser.ParseException {
        GroundingException() {
            super("模型结论无法从当前可见代码中核对");
        }
    }

    static ReviewResult requireGrounded(ReviewResult result, String sentModelContext)
            throws JsonResponseParser.ParseException {
        return requireGrounded(result, sentModelContext, sentModelContext);
    }

    static ReviewResult requireGrounded(
            ReviewResult result,
            String sentModelContext,
            String allowedSourceCode) throws JsonResponseParser.ParseException {
        for (Suggestion suggestion : result.suggestions()) {
            requireEvidence(
                    suggestion.getEvidence(), sentModelContext, allowedSourceCode);
        }
        return result;
    }

    /**
     * 过滤逐段讲解：代码片段必须是目标源码里空白等价的连续原文，否则丢弃这一步。
     * 讲解步骤是增强内容，不合格只丢弃单步，不让整次结果失败；没有代码片段的步骤
     * （下一步指导里的整体思路）原样保留。
     */
    static ReviewResult keepGroundedSteps(
            ReviewResult result,
            String sentModelContext,
            String allowedSourceCode) {
        if (result.steps().isEmpty()) return result;
        String context = normalize(sentModelContext);
        String source = normalize(allowedSourceCode);
        List<GuideStep> kept = new ArrayList<>();
        for (GuideStep step : result.steps()) {
            if (!step.hasCode()) {
                kept.add(step);
                continue;
            }
            String code = normalize(stripWrappingQuotes(step.code()));
            if (code.length() >= MIN_NORMALIZED_STEP_CODE_CHARS
                    && context.contains(code)
                    && source.contains(code)) {
                kept.add(step);
            }
        }
        return kept.size() == result.steps().size() ? result : result.withSteps(kept);
    }

    /**
     * 解释模式只丢弃证据无法核对的理解要点，不让一条不合格的 evidence 作废整次讲解：
     * 摘要是概述，逐段讲解另有校验，其余要点仍然有据可读。要点不进入修改验证流程，
     * 所以不需要像评审建议那样“一条不合格就整次重试”。一条有据的要点都不剩时才视为无法核对。
     */
    static ReviewResult keepGroundedPoints(
            ReviewResult result,
            String sentModelContext,
            String allowedSourceCode) throws GroundingException {
        List<Suggestion> kept = new ArrayList<>();
        for (Suggestion suggestion : result.suggestions()) {
            if (isGrounded(suggestion.getEvidence(), sentModelContext, allowedSourceCode)) {
                kept.add(suggestion);
            }
        }
        if (kept.size() < result.suggestions().size()) {
            // 只记录数量：模型原文不写入 IDE 日志。
            LOG.warn("解释模式丢弃了 " + (result.suggestions().size() - kept.size())
                    + " 条证据无法核对的理解要点");
        }
        if (kept.isEmpty()) throw new GroundingException();
        return kept.size() == result.suggestions().size()
                ? result
                : result.withSuggestions(List.copyOf(kept));
    }

    static VerificationResult requireGrounded(
            VerificationResult result,
            String sentCurrentContext,
            String allowedCurrentSourceCode) throws JsonResponseParser.ParseException {
        requireEvidence(
                result.getEvidence(), sentCurrentContext, allowedCurrentSourceCode);
        return result;
    }

    private static void requireEvidence(
            String rawEvidence,
            String sentContext,
            String allowedSourceCode) throws GroundingException {
        if (!isGrounded(rawEvidence, sentContext, allowedSourceCode)) {
            throw new GroundingException();
        }
    }

    private static boolean isGrounded(
            String rawEvidence, String sentContext, String allowedSourceCode) {
        String evidence = normalize(stripWrappingQuotes(rawEvidence));
        return evidence.length() >= MIN_NORMALIZED_EVIDENCE_CHARS
                && evidence.length() <= MAX_NORMALIZED_EVIDENCE_CHARS
                && normalize(sentContext).contains(evidence)
                && normalize(allowedSourceCode).contains(evidence);
    }

    private static String normalize(String value) {
        return WHITESPACE.matcher(value == null ? "" : value.trim()).replaceAll(" ");
    }

    private static String stripWrappingQuotes(String value) {
        if (value == null || value.length() < 2) return value;
        String trimmed = value.trim();
        if (trimmed.length() < 2) return trimmed;
        char first = trimmed.charAt(0);
        char last = trimmed.charAt(trimmed.length() - 1);
        boolean wrapped = (first == '`' && last == '`')
                || (first == '"' && last == '"')
                || (first == '\'' && last == '\'')
                || (first == '“' && last == '”')
                || (first == '‘' && last == '’');
        return wrapped ? trimmed.substring(1, trimmed.length() - 1) : trimmed;
    }
}
