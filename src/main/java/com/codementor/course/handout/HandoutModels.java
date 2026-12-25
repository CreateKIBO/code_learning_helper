package com.codementor.course.handout;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Stored shapes of course handouts. Only the extracted, sliced text is stored, never the original file:
 * {@code <courseKey>/handouts-index.json} lists the documents and {@code <courseKey>/handouts/<docKey>.json}
 * holds one document's sections. Instances are mutable for Gson and are only changed on the storage thread.
 */
public final class HandoutModels {
    public static final int INDEX_VERSION = 1;
    public static final int DOCUMENT_VERSION = 1;
    /**
     * Version of the extraction shared by the P1 formats (md, txt, docx, pptx, paste). Kept for old indexes; new
     * code asks {@link #parserVersion(String)}, which can move one format forward without marking the others
     * as changed.
     */
    public static final int PARSER_VERSION = 1;
    public static final int PDF_PARSER_VERSION = 1;
    public static final int LINK_PARSER_VERSION = 1;

    public static final String SOURCE_FILE = "file";
    public static final String SOURCE_PASTE = "paste";
    public static final String SOURCE_LINK = "link";
    public static final String FORMAT_PDF = "pdf";
    public static final String FORMAT_FEISHU = "feishu";

    public static final String SCOPE_COURSE = "course";
    public static final String SCOPE_LESSONS = "lessons";

    private HandoutModels() {}

    /** Extraction version of one format; bumped per format when its extraction changes. */
    public static int parserVersion(String format) {
        if (FORMAT_PDF.equals(format)) return PDF_PARSER_VERSION;
        if (FORMAT_FEISHU.equals(format)) return LINK_PARSER_VERSION;
        return PARSER_VERSION;
    }

    /** {@code handouts-index.json}. */
    public static final class Index {
        public int version = INDEX_VERSION;
        public List<DocEntry> docs = new ArrayList<>();

        public void normalize() {
            if (docs == null) docs = new ArrayList<>();
            docs.removeIf(doc -> doc == null || doc.docKey == null || !HandoutKeys.isDocKey(doc.docKey));
            docs.forEach(DocEntry::normalize);
        }

        public DocEntry find(String docKey) {
            for (DocEntry doc : docs) if (doc.docKey.equals(docKey)) return doc;
            return null;
        }
    }

    public static final class DocEntry {
        public String docKey = "";
        public String title = "";
        /** {@code md}, {@code txt}, {@code docx}, {@code pptx}, {@code pdf}, {@code html}, {@code feishu} or {@code paste}. */
        public String format = "";
        /**
         * {@code file}, {@code paste} or {@code link}. Missing in indexes written before links existed; then it is
         * inferred from {@link #sourcePath}, exactly as those versions classified handouts.
         */
        public String sourceKind = "";
        /** Where the file was imported from; empty for pasted text and links. The file itself is never copied. */
        public String sourcePath = "";
        /** For links only: the public canonical address (HTTPS, only permitted content identifiers), used to refresh. */
        public String sourceUrl = "";
        public long sourceModified;
        public long sourceSize;
        /** Digest of the original bytes; empty for pasted text. */
        public String fileHash = "";
        /** Digest of the extracted sections; part of each covered lesson's material fingerprint. */
        public String contentHash = "";
        public int parserVersion = PARSER_VERSION;
        public Binding binding = new Binding();
        public int sectionCount;
        public int chars;
        public long importedAt;
        public long refreshedAt;
        /**
         * Hash of separately confirmed AI notes. Empty for an original-only handout. Learning points are made
         * per lesson, not per document, and are kept in {@code <courseKey>/handout-points.json} instead.
         */
        public String pointsHash = "";

        void normalize() {
            if (title == null) title = "";
            if (format == null) format = "";
            if (sourcePath == null) sourcePath = "";
            if (sourceUrl == null) sourceUrl = "";
            if (!SOURCE_FILE.equals(sourceKind) && !SOURCE_PASTE.equals(sourceKind) && !SOURCE_LINK.equals(sourceKind)) {
                sourceKind = !sourceUrl.isBlank() ? SOURCE_LINK : sourcePath.isBlank() ? SOURCE_PASTE : SOURCE_FILE;
            }
            if (fileHash == null) fileHash = "";
            if (contentHash == null) contentHash = "";
            if (pointsHash == null) pointsHash = "";
            if (binding == null) binding = new Binding();
            binding.normalize();
        }

        public boolean isPasted() {
            return SOURCE_PASTE.equals(sourceKind) || (sourceKind.isBlank() && sourcePath.isBlank() && sourceUrl.isBlank());
        }

        public boolean isLink() {
            return SOURCE_LINK.equals(sourceKind);
        }
    }

    /** Whole course, or the listed lessons. */
    public static final class Binding {
        public String scope = SCOPE_COURSE;
        public List<String> lessonIds = new ArrayList<>();

        public Binding() {}

        public static Binding course() {
            return new Binding();
        }

        public static Binding lessons(List<String> lessonIds) {
            Binding binding = new Binding();
            binding.scope = SCOPE_LESSONS;
            binding.lessonIds = new ArrayList<>(new java.util.LinkedHashSet<>(lessonIds));
            binding.normalize();
            return binding;
        }

        void normalize() {
            if (lessonIds == null) lessonIds = new ArrayList<>();
            lessonIds.removeIf(id -> id == null || id.isBlank());
            if (!SCOPE_LESSONS.equals(scope) || lessonIds.isEmpty()) {
                scope = SCOPE_COURSE;
                lessonIds.clear();
            }
        }

        public boolean isCourse() {
            return SCOPE_COURSE.equals(scope);
        }

        public boolean covers(String lessonId) {
            return isCourse() || lessonIds.contains(lessonId);
        }

        public Binding copy() {
            return isCourse() ? course() : lessons(lessonIds);
        }
    }

    /** {@code handouts/<docKey>.json}. */
    public static final class Document {
        public int version = DOCUMENT_VERSION;
        public String docKey = "";
        public String docTitle = "";
        public String format = "";
        public String contentHash = "";
        public int parserVersion = PARSER_VERSION;
        public List<Section> sections = new ArrayList<>();
        public List<HandoutMemory.Point> points = List.of();

        public void normalize() {
            if (docTitle == null) docTitle = "";
            if (format == null) format = "";
            if (contentHash == null) contentHash = "";
            if (sections == null) sections = new ArrayList<>();
            sections.removeIf(section -> section == null || section.text == null);
            sections.forEach(Section::normalize);
            if (!HandoutMemory.matches(points, sections)) points = List.of();
        }

        public int chars() {
            int n = 0;
            for (Section section : sections) n += section.chars();
            for (var point : points) n += point.concept().length() + point.note().length() + point.quote().length();
            return n;
        }
    }

    public static final class Section {
        /** Stable across refreshes while the locator and position stay the same. */
        public String id = "";
        public int order;
        /** 「第 5 页」「第 5 页（含备注）」「§ 第2章 › 2.3 遍历」「第 12–40 行」. */
        public String locator = "";
        public String heading = "";
        /** Optional per-section lessons; empty means the document's binding applies. */
        public List<String> lessonIds = new ArrayList<>();
        /** Prose with {@code [[code:N]]} markers where code block N stands. */
        public String text = "";
        /** Code exactly as written: line breaks and indentation are never changed. */
        public List<CodeBlock> codeBlocks = new ArrayList<>();
        public List<String> symbols = new ArrayList<>();

        void normalize() {
            if (id == null) id = "";
            if (text == null) text = "";
            if (locator == null) locator = "";
            if (heading == null) heading = "";
            if (lessonIds == null) lessonIds = new ArrayList<>();
            if (codeBlocks == null) codeBlocks = new ArrayList<>();
            if (symbols == null) symbols = new ArrayList<>();
            codeBlocks.removeIf(block -> block == null || block.code == null);
            codeBlocks.forEach(block -> {
                if (block.lang == null) block.lang = "";
            });
        }

        public int chars() {
            int n = text.length();
            for (CodeBlock block : codeBlocks) n += block.code.length();
            return n;
        }

        /** Text with every marker replaced by its fenced code block, as shown in previews and sent to the tutor. */
        public String rendered() {
            String result = text;
            for (CodeBlock block : codeBlocks) {
                String fence = "```" + block.lang + "\n" + block.code + (block.code.endsWith("\n") ? "" : "\n") + "```";
                result = result.replace(HandoutSlicer.marker(block.index), fence);
            }
            return result.strip();
        }
    }

    public static final class CodeBlock {
        public int index;
        public String lang = "";
        public String code = "";

        public CodeBlock() {}

        public CodeBlock(int index, String lang, String code) {
            this.index = index;
            this.lang = lang;
            this.code = code;
        }
    }

    /**
     * A file or pasted text read and sliced, not yet stored. Shown in the preview; stored only after the
     * learner confirms.
     */
    public record Parsed(String title, String format, Path source, long modified, long size, String fileHash,
                         List<Section> sections, List<String> warnings, String sourceUrl) {
        public Parsed {
            sourceUrl = sourceUrl == null ? "" : sourceUrl;
        }

        /** A file or pasted text (no link). */
        public Parsed(String title, String format, Path source, long modified, long size, String fileHash,
                      List<Section> sections, List<String> warnings) {
            this(title, format, source, modified, size, fileHash, sections, warnings, "");
        }

        public String sourceKind() {
            return !sourceUrl.isBlank() ? SOURCE_LINK : source != null ? SOURCE_FILE : SOURCE_PASTE;
        }

        /** The same content under another name (the preview lets the learner rename). */
        public Parsed withTitle(String newTitle) {
            return new Parsed(newTitle, format, source, modified, size, fileHash, sections, warnings, sourceUrl);
        }

        public int chars() {
            int n = 0;
            for (Section section : sections) n += section.chars();
            return n;
        }

        public int codeBlocks() {
            int n = 0;
            for (Section section : sections) n += section.codeBlocks.size();
            return n;
        }

        public String contentHash() {
            return HandoutKeys.contentHash(sections);
        }
    }
}
