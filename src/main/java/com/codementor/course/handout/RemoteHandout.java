package com.codementor.course.handout;

import com.codementor.course.handout.HandoutLinkException.Kind;
import com.codementor.course.handout.HandoutModels.Parsed;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/** Parse untrusted response bytes without opening a browser, loading subresources or writing a temporary file. */
final class RemoteHandout {
    private RemoteHandout() {}

    static Parsed parse(URI source, PublicLinkFetcher.Response response, BooleanSupplier cancelled) throws HandoutException {
        byte[] bytes = response.bytes();
        if (cancelled.getAsBoolean()) throw new HandoutException("已取消。");
        if (bytes.length == 0) throw new HandoutException(HandoutException.EMPTY);
        String path = response.uri().getPath();
        String name = path.substring(path.lastIndexOf('/') + 1);
        String title = name.isBlank() ? source.getHost() : name;
        String type = response.type().toLowerCase(Locale.ROOT).split(";", 2)[0].strip();
        String head = new String(bytes, 0, Math.min(512, bytes.length), StandardCharsets.ISO_8859_1);
        String format;
        List<String> warnings = new ArrayList<>();
        List<HandoutSlicer.Draft> drafts;
        if (head.startsWith("%PDF-")) {
            format = "pdf";
            drafts = PdfParser.parse(bytes, warnings, cancelled);
        } else if (head.startsWith("PK\u0003\u0004")) {
            try (SafeZip zip = SafeZip.fromBytes(bytes, cancelled)) {
                if (zip.has("word/document.xml")) {
                    format = "docx";
                    drafts = DocxParser.parse(zip, warnings);
                } else if (zip.has("ppt/presentation.xml")) {
                    format = "pptx";
                    drafts = PptxParser.parse(zip, warnings);
                } else throw unsupported();
            }
        } else if (type.equals("text/html") || type.equals("application/xhtml+xml")
                || head.stripLeading().toLowerCase(Locale.ROOT).matches("(?s)^(<!doctype html|<html|<article|<main).*")) {
            format = "html";
            var page = article(new String(bytes, FeishuFetcher.charset(response.type().toLowerCase(Locale.ROOT), bytes)));
            if (!page.title().isBlank()) title = page.title();
            drafts = PlainTextParser.parse(page.text(), true);
        } else {
            String suffix = name.toLowerCase(Locale.ROOT);
            boolean md = type.equals("text/markdown") || type.equals("text/x-markdown")
                    || suffix.endsWith(".md") || suffix.endsWith(".markdown");
            boolean file = (type.isEmpty() || type.equals("application/octet-stream")) && (md || suffix.endsWith(".txt"));
            if (!file && !type.equals("text/plain") && !type.equals("text/markdown") && !type.equals("text/x-markdown")) {
                throw unsupported();
            }
            String text = TextDecoding.decode(bytes);
            if (text.indexOf('\0') >= 0 || TextDecoding.replacementRatio(text) > 0.01 || head.startsWith("MZ")) throw unsupported();
            format = md ? "md" : "txt";
            drafts = PlainTextParser.parse(text, md);
        }
        if (cancelled.getAsBoolean()) throw new HandoutException("已取消。");
        var sections = HandoutSlicer.slice(source.toASCIIString(), drafts);
        title = HtmlTextParser.cleanTitle(title);
        return new Parsed(title.isEmpty() ? source.getHost() : title, format, null, 0, bytes.length,
                HandoutImporter.digest(bytes), List.copyOf(sections), List.copyOf(warnings), source.toASCIIString());
    }

    private static HtmlTextParser.Page article(String html) throws HandoutException {
        // Bound the DOM as well as the response size. No Jsoup network API is used.
        if (html.chars().filter(c -> c == '<').limit(100_001).count() > 100_000) {
            throw PublicLinkFetcher.error(Kind.TOO_LARGE, "网页结构过于复杂，请粘贴正文。");
        }
        var doc = Jsoup.parse(html);
        doc.outputSettings().prettyPrint(false);
        doc.select("script, style, noscript, template, iframe, svg, nav, aside, footer, [hidden], [aria-hidden=true], "
                + ".advertisement, .comments, #comments, .sidebar, .related, [style*=display:none], [style*=display: none]").remove();
        Element main = doc.selectFirst("article, #article_content, .markdown-body, .post-content, .entry-content");
        if (main == null) main = doc.selectFirst("main, [role=main]");
        if (main == null) main = doc.body();
        if (main.selectFirst("input[type=password]") != null) throw PublicLinkFetcher.login();
        String title = doc.title();
        if (title.isBlank() && main.selectFirst("h1") != null) title = main.selectFirst("h1").text();
        var page = HtmlTextParser.parse(main.html());
        if (page.hasForm() && page.text().matches("(?is).*(登录|sign in|log in).*")) throw PublicLinkFetcher.login();
        if (page.visibleChars() < 24 || page.text().length() > HandoutSlicer.MAX_DOCUMENT_CHARS) {
            throw PublicLinkFetcher.error(Kind.SHELL, "没有识别到完整正文，页面可能过短、过长或依赖脚本。请粘贴正文或导入文件。");
        }
        return new HtmlTextParser.Page(title, page.text(), page.visibleChars(), false, false, "");
    }

    private static HandoutLinkException unsupported() {
        return PublicLinkFetcher.error(Kind.NOT_HTML, "未识别到支持的网页、文本、PDF、DOCX 或 PPTX 内容。");
    }
}
