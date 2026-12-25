package com.codementor.course.handout;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/**
 * Reads a handout file or pasted text into sections for the preview. Pure and blocking: callers run it on a
 * background thread. Nothing is stored here and the original file is never copied.
 */
public final class HandoutImporter {
    public static final long MAX_TEXT_BYTES = 8L * 1024 * 1024;
    public static final long MAX_PACKAGE_BYTES = 50L * 1024 * 1024;
    public static final int MAX_FOLDER_FILES = 50;
    public static final int MAX_FOLDER_DEPTH = 3;
    private static final List<String> TEXT = List.of("md", "markdown", "txt");
    private static final List<String> PACKAGES = List.of("docx", "pptx", "pdf");
    private static final List<String> OLD = List.of("doc", "ppt");

    private HandoutImporter() {}

    public static String extension(Path file) {
        String name = file.getFileName() == null ? "" : file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /** Files a folder import offers: supported handouts and old Office files (which then explain themselves). */
    public static boolean isCandidate(Path file) {
        String extension = extension(file);
        return TEXT.contains(extension) || PACKAGES.contains(extension) || OLD.contains(extension);
    }

    /**
     * Handout files of the chosen files and folders, folders searched {@link #MAX_FOLDER_DEPTH} levels deep,
     * hidden files skipped, at most {@link #MAX_FOLDER_FILES} in name order.
     */
    public static List<Path> collect(List<Path> chosen) throws IOException {
        return collect(chosen, () -> false);
    }

    public static List<Path> collect(List<Path> chosen, BooleanSupplier cancelled) throws IOException {
        List<Path> files = new ArrayList<>();
        for (Path path : chosen) {
            if (cancelled.getAsBoolean()) throw new HandoutException("已取消。");
            if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                try (Stream<Path> walk = Files.walk(path, MAX_FOLDER_DEPTH)) {
                    var first = new java.util.PriorityQueue<Path>(java.util.Comparator.reverseOrder());
                    var paths = walk.iterator();
                    while (paths.hasNext()) {
                        if (cancelled.getAsBoolean()) throw new HandoutException("已取消。");
                        Path file = paths.next();
                        if (!isCandidate(file) || hidden(path, file)
                                || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                        first.add(file);
                        if (first.size() > MAX_FOLDER_FILES) first.remove();
                    }
                    files.addAll(first.stream().sorted().toList());
                }
            } else if (Files.isRegularFile(path)) {
                files.add(path);
            }
            if (files.size() >= MAX_FOLDER_FILES) break;
        }
        return files.size() > MAX_FOLDER_FILES ? List.copyOf(files.subList(0, MAX_FOLDER_FILES)) : List.copyOf(files);
    }

    private static boolean hidden(Path root, Path file) {
        for (Path part : root.relativize(file)) {
            String name = part.toString();
            if (name.startsWith(".") || name.startsWith("~$")) return true;
        }
        return false;
    }

    public static HandoutModels.Parsed read(Path file) throws HandoutException {
        return read(file, () -> false);
    }

    /** Reads and slices {@code file}; {@code cancelled} is checked between the expensive steps. */
    public static HandoutModels.Parsed read(Path file, BooleanSupplier cancelled) throws HandoutException {
        String extension = extension(file);
        if (OLD.contains(extension)) throw new HandoutException(HandoutException.OLD_FORMAT);
        boolean text = TEXT.contains(extension);
        if (!text && !PACKAGES.contains(extension)) throw new HandoutException(HandoutException.UNSUPPORTED);
        long size;
        long modified;
        try {
            if (!Files.isRegularFile(file)) throw new HandoutException("讲义文件不存在：" + file.getFileName());
            size = Files.size(file);
            modified = Files.getLastModifiedTime(file).toMillis();
        } catch (HandoutException missing) {
            throw missing;
        } catch (IOException unreadable) {
            throw new HandoutException(HandoutException.UNREADABLE, unreadable);
        }
        if (text && size > MAX_TEXT_BYTES) throw HandoutException.tooLarge("8 MB");
        if (!text && size > MAX_PACKAGE_BYTES) throw HandoutException.tooLarge("50 MB");
        String title = title(file);
        String seed = file.toAbsolutePath().normalize().toString();
        List<String> warnings = new ArrayList<>();
        List<HandoutSlicer.Draft> drafts;
        String fileHash;
        if (text) {
            byte[] bytes;
            try (InputStream in = Files.newInputStream(file)) {
                bytes = in.readNBytes((int) MAX_TEXT_BYTES + 1);
            } catch (IOException unreadable) {
                throw new HandoutException(HandoutException.UNREADABLE, unreadable);
            }
            if (bytes.length > MAX_TEXT_BYTES) throw HandoutException.tooLarge("8 MB");
            fileHash = digest(bytes);
            String decoded = TextDecoding.decode(bytes);
            if (TextDecoding.replacementRatio(decoded) > 0.01) warnings.add("部分文字可能乱码，请确认文件编码。");
            drafts = PlainTextParser.parse(decoded, !extension.equals("txt"));
        } else {
            if (extension.equals("pdf")) {
                byte[] bytes;
                try (InputStream in = Files.newInputStream(file)) {
                    bytes = in.readNBytes((int) MAX_PACKAGE_BYTES + 1);
                } catch (IOException unreadable) {
                    throw new HandoutException(HandoutException.UNREADABLE, unreadable);
                }
                if (bytes.length > MAX_PACKAGE_BYTES) throw HandoutException.tooLarge("50 MB");
                fileHash = digest(bytes);
                if (cancelled.getAsBoolean()) throw new HandoutException("已取消。");
                drafts = PdfParser.parse(bytes, warnings, cancelled);
            } else {
                if (isOle(file)) throw new HandoutException(HandoutException.UNREADABLE);
                fileHash = digest(file);
                if (cancelled.getAsBoolean()) throw new HandoutException("已取消。");
                try (SafeZip zip = SafeZip.open(file)) {
                    drafts = extension.equals("docx") ? DocxParser.parse(zip, warnings) : PptxParser.parse(zip, warnings);
                }
            }
        }
        if (cancelled.getAsBoolean()) throw new HandoutException("已取消。");
        List<HandoutModels.Section> sections = HandoutSlicer.slice(seed, drafts);
        return new HandoutModels.Parsed(title, extension.equals("markdown") ? "md" : extension,
                file.toAbsolutePath().normalize(), modified, size, fileHash, List.copyOf(sections), List.copyOf(warnings));
    }

    /** Pasted text or Markdown; Markdown when it has headings or fenced code. It cannot be refreshed later. */
    public static HandoutModels.Parsed paste(String title, String text) throws HandoutException {
        if (text == null || text.isBlank()) throw new HandoutException(HandoutException.EMPTY);
        if (text.length() > HandoutSlicer.MAX_DOCUMENT_CHARS) throw new HandoutException(HandoutException.TOO_LONG);
        boolean markdown = text.contains("```") || text.contains("~~~") || text.lines().anyMatch(line -> line.matches(" {0,3}#{1,6}\\s+\\S.*"));
        String clean = title == null || title.isBlank() ? "粘贴的讲义" : title.strip();
        List<HandoutSlicer.Draft> drafts = PlainTextParser.parse(text, markdown);
        List<HandoutModels.Section> sections = HandoutSlicer.slice("paste\u0000" + UUID.randomUUID(), drafts);
        return new HandoutModels.Parsed(clean.length() > 150 ? clean.substring(0, 150) : clean, "paste", null,
                0, text.length(), "", List.copyOf(sections), List.of());
    }

    /** Import and refresh both revalidate the source, even for old or edited indexes. */
    public static HandoutModels.Parsed readPublicLink(URI input, BooleanSupplier cancelled) throws HandoutException {
        URI link = HandoutLink.parse(input.toASCIIString());
        if (cancelled.getAsBoolean()) throw new HandoutException("已取消。");
        if (HandoutLink.isSpace(link)) {
            throw new HandoutLinkException(HandoutLinkException.Kind.UNSUPPORTED_TYPE,
                    "已识别为飞书知识库目录。请打开其中一篇公开文档，复制页面链接，或将有权导出的讲义作为文件导入。");
        }
        if (FeishuLink.allowedHost(link.getHost()) && link.getPath().matches("^/(wiki|docx|docs)/.*")) {
            return readLink(link, new FeishuFetcher(), cancelled);
        }
        return RemoteHandout.parse(link, PublicLinkFetcher.fetch(link, cancelled), cancelled);
    }

    public static HandoutModels.Parsed readLink(String input, FeishuFetcher fetcher, BooleanSupplier cancelled)
            throws HandoutException {
        URI canonical = FeishuLink.parse(input);
        return readLink(canonical, fetcher, cancelled);
    }

    public static HandoutModels.Parsed readLink(URI canonical, FeishuFetcher fetcher, BooleanSupplier cancelled)
            throws HandoutException {
        FeishuFetcher.Fetched fetched = fetcher.fetch(canonical, cancelled);
        if (cancelled.getAsBoolean()) throw new HandoutException("已取消。");
        HtmlTextParser.Page page = fetched.html() == null || fetched.status() < 200 || fetched.status() >= 300
                ? new HtmlTextParser.Page("", "", 0, false, false, "")
                : HtmlTextParser.parse(fetched.html());
        FeishuPageClassifier.Kind kind = FeishuPageClassifier.classify(fetched.status(), page);
        if (kind != FeishuPageClassifier.Kind.PUBLIC) throw FeishuPageClassifier.problem(kind, fetched.status());
        if (page.text().length() > HandoutSlicer.MAX_DOCUMENT_CHARS) throw new HandoutException(HandoutException.TOO_LONG);
        List<HandoutSlicer.Draft> drafts = PlainTextParser.parse(page.text(), true);
        List<HandoutModels.Section> sections = HandoutSlicer.slice(canonical.toString(), drafts);
        String title = page.title().isBlank() ? "飞书文档" : page.title();
        long modified = fetched.lastModified() > 0 ? fetched.lastModified() : System.currentTimeMillis();
        return new HandoutModels.Parsed(title, HandoutModels.FORMAT_FEISHU, null, modified, fetched.bytes(),
                digest(page.text().getBytes(java.nio.charset.StandardCharsets.UTF_8)), List.copyOf(sections), List.of(),
                canonical.toString());
    }

    static String title(Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String title = dot > 0 ? name.substring(0, dot) : name;
        return title.length() > 150 ? title.substring(0, 150) : title;
    }

    /** OLE compound file: an old .doc/.ppt, or an encrypted Office file saved with a password. */
    static boolean isOle(Path file) throws HandoutException {
        try (InputStream in = Files.newInputStream(file)) {
            byte[] head = in.readNBytes(4);
            return head.length == 4 && (head[0] & 0xFF) == 0xD0 && (head[1] & 0xFF) == 0xCF
                    && (head[2] & 0xFF) == 0x11 && (head[3] & 0xFF) == 0xE0;
        } catch (IOException unreadable) {
            throw new HandoutException(HandoutException.UNREADABLE, unreadable);
        }
    }

    static String digest(byte[] bytes) {
        return HexFormat.of().formatHex(sha256().digest(bytes), 0, 16);
    }

    /** Digest of a file's bytes, streamed so a large package is not held in memory twice. */
    public static String digest(Path file) throws HandoutException {
        MessageDigest digest = sha256();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[65_536];
            for (int n; (n = in.read(buffer)) > 0; ) digest.update(buffer, 0, n);
        } catch (IOException unreadable) {
            throw new HandoutException(HandoutException.UNREADABLE, unreadable);
        }
        return HexFormat.of().formatHex(digest.digest(), 0, 16);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
