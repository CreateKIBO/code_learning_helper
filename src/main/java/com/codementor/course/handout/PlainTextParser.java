package com.codementor.course.handout;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code .md}, {@code .txt} and pasted text. Markdown sections follow ATX headings and keep fenced code
 * verbatim; plain text follows lines that look like chapter headings. Long regions are cut at blank lines
 * into chunks of about {@link #CHUNK_CHARS} characters with their line ranges as locators.
 */
final class PlainTextParser {
    static final int CHUNK_CHARS = 1_500;
    private static final Pattern ATX = Pattern.compile("^ {0,3}(#{1,6})\\s+(.*?)\\s*#*\\s*$");
    private static final Pattern FENCE = Pattern.compile("^ {0,3}(```+|~~~+)\\s*([A-Za-z0-9_+#-]*).*$");
    private static final Pattern TEXT_HEADING = Pattern.compile(
            "^(第[一二三四五六七八九十百零〇0-9]+[章节课讲部分篇]|[一二三四五六七八九十]+[、.．]|\\d+(?:\\.\\d+){0,3}[、.．\\s]\\s*\\S)");

    private PlainTextParser() {}

    static List<HandoutSlicer.Draft> parse(String text, boolean markdown) {
        String[] lines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        List<Region> regions = new ArrayList<>();
        Region region = new Region("", 1);
        List<String> path = new ArrayList<>();
        String fence = null;
        String lang = "";
        StringBuilder code = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            int number = i + 1;
            if (markdown && fence != null) {
                if (line.strip().startsWith(fence) && line.strip().replace(fence.substring(0, 1), "").isEmpty()) {
                    region.code(lang, code.toString(), number);
                    code.setLength(0);
                    fence = null;
                } else {
                    if (code.length() > 0) code.append('\n');
                    code.append(line);
                }
                continue;
            }
            Matcher fenceStart = markdown ? FENCE.matcher(line) : null;
            if (fenceStart != null && fenceStart.matches()) {
                fence = fenceStart.group(1);
                lang = fenceStart.group(2);
                region.line(number);
                continue;
            }
            String heading = heading(line, markdown, path);
            if (heading != null) {
                regions.add(region);
                region = new Region(heading, number);
                region.text(line.strip(), number);
                continue;
            }
            if (line.isBlank() && region.chars >= CHUNK_CHARS) {
                regions.add(region);
                region = region.next(number + 1);
                continue;
            }
            region.text(line, number);
        }
        if (fence != null) region.code(lang, code.toString(), lines.length);
        regions.add(region);

        List<HandoutSlicer.Draft> drafts = new ArrayList<>();
        for (Region item : regions) {
            if (item.isEmpty()) continue;
            boolean chunked = regions.stream().filter(other -> other.path.equals(item.path) && !other.isEmpty()).count() > 1;
            String range = "第 " + item.first + "–" + item.last + " 行";
            String locator = !markdown || item.path.isEmpty() ? range : "§ " + item.path + (chunked ? "（" + range + "）" : "");
            HandoutSlicer.Draft draft = new HandoutSlicer.Draft(locator, item.heading());
            item.fill(draft);
            drafts.add(draft);
        }
        return drafts;
    }

    /** The heading path for a heading line, or {@code null}. Markdown keeps a path of nested headings. */
    private static String heading(String line, boolean markdown, List<String> path) {
        if (markdown) {
            Matcher matcher = ATX.matcher(line);
            if (!matcher.matches() || matcher.group(2).isBlank()) return null;
            int level = matcher.group(1).length();
            while (path.size() >= level) path.remove(path.size() - 1);
            while (path.size() < level - 1) path.add("");
            path.add(matcher.group(2).strip());
            List<String> shown = new ArrayList<>();
            for (String part : path) if (!part.isEmpty()) shown.add(part);
            return String.join(" › ", shown);
        }
        String trimmed = line.strip();
        if (trimmed.length() > 40 || trimmed.isEmpty() || JavaSymbols.looksLikeCode(trimmed)) return null;
        return TEXT_HEADING.matcher(trimmed).find() ? trimmed : null;
    }

    private static final class Region {
        final String path;
        final List<Object> parts = new ArrayList<>();
        final List<String> prose = new ArrayList<>();
        int first;
        int last;
        int chars;

        Region(String path, int first) {
            this.path = path;
            this.first = first;
            this.last = first;
        }

        Region next(int first) {
            return new Region(path, first);
        }

        String heading() {
            int split = path.lastIndexOf(" › ");
            return split < 0 ? path : path.substring(split + 3);
        }

        void line(int number) {
            last = Math.max(last, number);
        }

        void text(String line, int number) {
            prose.add(line);
            chars += line.length() + 1;
            line(number);
        }

        void code(String lang, String code, int number) {
            flushProse();
            parts.add(new HandoutModels.CodeBlock(0, lang, code));
            chars += code.length();
            line(number);
        }

        private void flushProse() {
            if (prose.isEmpty()) return;
            parts.add(new ArrayList<>(prose));
            prose.clear();
        }

        boolean isEmpty() {
            flushProse();
            for (Object part : parts) {
                if (part instanceof HandoutModels.CodeBlock block && !block.code.isBlank()) return false;
                if (part instanceof List<?> lines && lines.stream().anyMatch(item -> !((String) item).isBlank())) return false;
            }
            return true;
        }

        @SuppressWarnings("unchecked")
        void fill(HandoutSlicer.Draft draft) {
            flushProse();
            for (Object part : parts) {
                if (part instanceof HandoutModels.CodeBlock block) draft.code(block.lang, block.code);
                else draft.textOrCode((List<String>) part);
            }
        }
    }
}
