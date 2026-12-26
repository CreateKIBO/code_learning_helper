package com.codementor.privacy;

import com.codementor.model.PrivacyFilter;
import com.codementor.review.ReviewContext;

/** The exact masked learning payload used by both preview and model request paths. */
public record MaskedReviewPayload(
        String modelContext, String projectRules, String projectKnowledge, String learnerMemory) {

    public MaskedReviewPayload(String modelContext, String projectRules, String projectKnowledge) {
        this(modelContext, projectRules, projectKnowledge, "");
    }

    public static MaskedReviewPayload from(ReviewContext context) {
        boolean sourceCode = context != null && !context.isJava();
        return new MaskedReviewPayload(
                safeMask(context.getModelContext(), sourceCode),
                safeMask(context.getProjectRules(), false),
                safeMask(context.getProjectKnowledge(), false),
                safeMask(context.getLearnerMemory(), false));
    }

    private static String safeMask(String value, boolean sourceCode) {
        String masked = sourceCode ? PrivacyFilter.maskSourceCode(value) : PrivacyFilter.mask(value);
        return masked == null ? "" : masked;
    }
}
