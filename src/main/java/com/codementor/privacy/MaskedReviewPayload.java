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
        return new MaskedReviewPayload(
                safeMask(context.getModelContext()),
                safeMask(context.getProjectRules()),
                safeMask(context.getProjectKnowledge()),
                safeMask(context.getLearnerMemory()));
    }

    private static String safeMask(String value) {
        String masked = PrivacyFilter.mask(value);
        return masked == null ? "" : masked;
    }
}
