package com.codementor.course.handout;

import javax.swing.text.MutableAttributeSet;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.parser.ParserDelegator;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Set;

/**
 * Visible text of an HTML page as Markdown-like text (headings, lists, code fences, paragraphs) using the JDK's
 * HTML parser, which never loads external entities or resources. Scripts, styles and templates are dropped.
 */
final class HtmlTextParser {
    private static final Set<String> HIDDEN = Set.of("script", "style", "noscript", "template", "svg", "head", "iframe",
            "object", "canvas", "button", "select", "option", "textarea");
    private static final Set<String> BLOCKS = Set.of("p", "div", "section", "article", "main", "header", "footer",
            "nav", "aside", "table", "tr", "blockquote", "ul", "ol", "dl", "dt", "dd", "figure", "figcaption", "form",
            "body", "html", "center", "address", "hr");

    /** What the page shows, with the hints the classifier needs. */
    record Page(String title, String text, int visibleChars, boolean hasPasswordField, boolean hasForm,
                String metaDescription) {}

    private HtmlTextParser() {}

    static Page parse(String html) throws HandoutException {
        Callback callback = new Callback();
        try {
            new ParserDelegator().parse(new StringReader(html), callback, true);
        } catch (IOException | RuntimeException | StackOverflowError broken) {
            throw new HandoutLinkException(HandoutLinkException.Kind.SHELL);
        }
        callback.endLine();
        String text = callback.out.toString().replaceAll("\n{3,}", "\n\n").strip();
        int visible = 0;
        String withoutCode = text.replaceAll("(?m)^```.*$", "");
        for (int i = 0; i < withoutCode.length(); i++) if (!Character.isWhitespace(withoutCode.charAt(i))) visible++;
        String title = callback.ogTitle != null ? callback.ogTitle : callback.title.toString().strip();
        return new Page(cleanTitle(title), text, visible, callback.password, callback.form,
                callback.description == null ? "" : callback.description);
    }

    static String cleanTitle(String title) {
        String clean = title == null ? "" : title.replaceAll("\\s+", " ").strip();
        clean = clean.replaceAll("\\s*[-|–—]\\s*(飞书云文档|飞书文档|Feishu Docs|Lark Docs|飞书|Feishu|Lark)\\s*$", "");
        return clean.length() > 150 ? clean.substring(0, 150) : clean;
    }

    private static final class Callback extends HTMLEditorKit.ParserCallback {
        final StringBuilder out = new StringBuilder();
        final StringBuilder title = new StringBuilder();
        final StringBuilder line = new StringBuilder();
        final Deque<String> lists = new ArrayDeque<>();
        String ogTitle;
        String description;
        boolean password;
        boolean form;
        int hidden;
        boolean inTitle;
        int pre;
        int heading;
        boolean code;
        StringBuilder preText;

        private static final java.util.regex.Pattern TRIM_NEWLINES =
                java.util.regex.Pattern.compile("^\\n|\\n+$");

        private static boolean isHeadingTag(String name) {
            return name.length() == 2 && name.charAt(0) == 'h'
                    && name.charAt(1) >= '1' && name.charAt(1) <= '6';
        }

        private String name(HTML.Tag tag) {
            return tag.toString().toLowerCase(Locale.ROOT);
        }

        @Override
        public void handleStartTag(HTML.Tag tag, MutableAttributeSet attributes, int pos) {
            String name = name(tag);
            if (name.equals("title")) {
                inTitle = true;
                return;
            }
            if (HIDDEN.contains(name)) {
                hidden++;
                return;
            }
            if (hidden > 0) return;
            if (name.equals("form")) form = true;
            if (name.equals("pre")) {
                endLine();
                if (pre++ == 0) preText = new StringBuilder();
                return;
            }
            if (pre > 0) return;
            if (isHeadingTag(name)) {
                endLine();
                heading = name.charAt(1) - '0';
                return;
            }
            if (name.equals("ul") || name.equals("ol")) {
                endLine();
                lists.push(name);
                return;
            }
            if (name.equals("li")) {
                endLine();
                line.setLength(0);
                line.append("  ".repeat(Math.max(0, lists.size() - 1))).append(lists.isEmpty() || lists.peek().equals("ul") ? "- " : "1. ");
                return;
            }
            if (name.equals("code")) {
                code = true;
                line.append('`');
                return;
            }
            if (name.equals("td") || name.equals("th")) {
                if (line.length() > 0) line.append(" | ");
                return;
            }
            if (BLOCKS.contains(name)) endLine();
        }

        @Override
        public void handleEndTag(HTML.Tag tag, int pos) {
            String name = name(tag);
            if (name.equals("title")) {
                inTitle = false;
                return;
            }
            if (HIDDEN.contains(name)) {
                if (hidden > 0) hidden--;
                return;
            }
            if (hidden > 0) return;
            if (name.equals("pre")) {
                if (pre > 0 && --pre == 0) {
                    String body = TRIM_NEWLINES.matcher(preText.toString().replace("\r\n", "\n")).replaceAll("");
                    if (!body.isBlank()) {
                        out.append("\n```\n").append(body.replace("```", "``​`")).append("\n```\n\n");
                    }
                    preText = null;
                }
                return;
            }
            if (pre > 0) return;
            if (isHeadingTag(name)) {
                String text = line.toString().strip();
                line.setLength(0);
                if (!text.isEmpty()) out.append("\n").append("#".repeat(heading)).append(' ').append(text).append("\n\n");
                heading = 0;
                return;
            }
            if (name.equals("ul") || name.equals("ol")) {
                endLine();
                line.setLength(0);
                if (!lists.isEmpty()) lists.pop();
                return;
            }
            if (name.equals("code")) {
                if (code) line.append('`');
                code = false;
                return;
            }
            if (name.equals("li") || BLOCKS.contains(name)) endLine();
        }

        @Override
        public void handleSimpleTag(HTML.Tag tag, MutableAttributeSet attributes, int pos) {
            String name = name(tag);
            if (name.equals("meta")) {
                Object property = attributes.getAttribute("property");
                if (property == null) property = attributes.getAttribute(HTML.Attribute.NAME);
                Object content = attributes.getAttribute(HTML.Attribute.CONTENT);
                if (property != null && content != null) {
                    String key = property.toString().toLowerCase(Locale.ROOT);
                    if (key.equals("og:title")) ogTitle = content.toString().strip();
                    if (key.equals("og:description") || key.equals("description")) description = content.toString().strip();
                }
                return;
            }
            if (hidden > 0) return;
            if (name.equals("input")) {
                Object type = attributes.getAttribute(HTML.Attribute.TYPE);
                if (type != null && type.toString().equalsIgnoreCase("password")) password = true;
                return;
            }
            if (name.equals("br")) {
                if (pre > 0 && preText != null) preText.append('\n');
                else endLine();
                return;
            }
            if (BLOCKS.contains(name)) endLine();
        }

        @Override
        public void handleText(char[] data, int pos) {
            if (inTitle) {
                title.append(data);
                return;
            }
            if (hidden > 0) return;
            if (pre > 0) {
                if (preText != null && preText.length() < HandoutSlicer.MAX_DOCUMENT_CHARS * 2) preText.append(data);
                return;
            }
            String text = new String(data).replace(' ', ' ');
            if (line.length() > 0 && !Character.isWhitespace(line.charAt(line.length() - 1))
                    && line.charAt(line.length() - 1) != '`' && needsSpace(line.charAt(line.length() - 1), text)) {
                line.append(' ');
            }
            line.append(text.replaceAll("\\s+", " "));
            if (out.length() > HandoutSlicer.MAX_DOCUMENT_CHARS * 2) hidden = Integer.MAX_VALUE / 2;
        }

        private boolean needsSpace(char last, String next) {
            if (next.isEmpty()) return false;
            char first = next.charAt(0);
            return Character.isLetterOrDigit(last) && Character.isLetterOrDigit(first)
                    && Character.UnicodeScript.of(last) != Character.UnicodeScript.HAN
                    && Character.UnicodeScript.of(first) != Character.UnicodeScript.HAN;
        }

        void endLine() {
            String text = line.toString().strip();
            if (text.equals("-") || text.equals("1.")) return; // a list marker waiting for its item's text
            line.setLength(0);
            if (text.isEmpty()) return;
            out.append(text).append('\n');
        }
    }
}
