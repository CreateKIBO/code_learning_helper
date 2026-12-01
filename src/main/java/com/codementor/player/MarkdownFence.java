package com.codementor.player;

/** Builds a Markdown code block that stays closed even when the code itself contains backticks. */
public final class MarkdownFence {
    private MarkdownFence() {}

    public static String block(String label, String code, String language) {
        String body = code.replace("\r\n", "\n").replace('\r', '\n');
        while (body.endsWith("\n")) body = body.substring(0, body.length() - 1);
        int longest = 0;
        int run = 0;
        for (int i = 0; i < body.length(); i++) {
            run = body.charAt(i) == '`' ? run + 1 : 0;
            longest = Math.max(longest, run);
        }
        String fence = "`".repeat(Math.max(3, longest + 1));
        StringBuilder result = new StringBuilder();
        if (label != null && !label.isBlank()) result.append(escape(label.strip())).append('\n');
        return result.append(fence).append(language == null ? "" : language).append('\n')
                .append(body).append('\n').append(fence).append('\n').toString();
    }

    /** Escapes inline Markdown in a file or method label so it renders literally. */
    static String escape(String text) {
        StringBuilder result = new StringBuilder();
        for (char c : text.replace('\n', ' ').toCharArray()) {
            if ("\\`*_[]<>#|".indexOf(c) >= 0) result.append('\\');
            result.append(c);
        }
        return result.toString();
    }
}
