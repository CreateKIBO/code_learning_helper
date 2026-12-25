package com.codementor.course.handout;

/**
 * One recalled handout section as sent to the course tutor. {@code text} is already masked, has its code in
 * fenced blocks exactly as written, and is what the send preview shows. {@code hit} is false for a
 * neighbouring step added for context.
 */
public record HandoutExcerpt(String docKey, String sectionId, String docTitle, String locator, String heading,
                             int order, String text, boolean hit, boolean generated) {
    public HandoutExcerpt(String docKey, String sectionId, String docTitle, String locator, String heading,
                          int order, String text, boolean hit) {
        this(docKey, sectionId, docTitle, locator, heading, order, text, hit, false);
    }

    /** 「《第3章 数组》第 5 页」. */
    public String source() {
        return "《" + docTitle + "》" + locator;
    }
}
