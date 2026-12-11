package com.codementor.privacy;

import com.codementor.review.ReviewContext;

/** 生成与真实发送路径一致的脱敏预览文本。 */
public final class SendPreviewFormatter {

    private SendPreviewFormatter() {}

    public static String format(ReviewContext context, int maxChars) {
        MaskedReviewPayload payload = MaskedReviewPayload.from(context);
        StringBuilder outbound = new StringBuilder();
        // First, so the preview's length limit can never cut it: it must be visible in full.
        if (!payload.learnerMemory().isBlank()) {
            outbound.append("--- 学习者记忆（本机归纳的以往卡点，不含源码；可在「更多… → 学习记忆…」关闭）---\n")
                    .append(payload.learnerMemory())
                    .append("\n\n");
        }
        if (!payload.projectRules().isBlank()) {
            outbound.append("--- 项目学习约定与本次学习目标或问题（.codementor/rules.md / 本次输入）---\n")
                    .append(payload.projectRules())
                    .append("\n\n");
        }
        if (!payload.projectKnowledge().isBlank()) {
            outbound.append("--- 项目画像摘要（本机扫描得到的声明级信息，不含方法体）---\n")
                    .append(payload.projectKnowledge())
                    .append("\n\n");
        }
        outbound.append("--- 代码上下文 ---\n")
                .append(payload.modelContext());
        String preview = outbound.toString();
        if (maxChars < 1 || preview.length() <= maxChars) {
            return preview;
        }
        return preview.substring(0, maxChars) + "\n...（发送预览已截断）";
    }
}
