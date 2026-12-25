package com.codementor.course.handout;

import com.codementor.course.handout.HandoutModels.Parsed;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class HandoutLinkTest {
    @TempDir Path dir;
    private static final URI SOURCE = URI.create("https://learn.example.org/course?id=14");

    private static Parsed read(String type, byte[] bytes) throws Exception {
        return RemoteHandout.parse(SOURCE, new PublicLinkFetcher.Response(SOURCE, type, bytes), () -> false);
    }

    private static Parsed html(String body) throws Exception {
        return read("text/html; charset=UTF-8", body.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void parsesPermanentPublicUrlsAndClassifiesFeishuDirectoriesWithoutFetchingThem() throws Exception {
        assertEquals(SOURCE, HandoutLink.parse("课程 https://LEARN.example.org/course?id=14&utm_source=app#test 查看"));
        assertEquals("https://raw.githubusercontent.com/user/course/main/README.md",
                HandoutLink.parse("https://github.com/user/course/blob/main/README.md").toString());
        URI space = HandoutLink.parse("https://abc.feishu.cn/wiki/space/1234567890123456789?ccm_open_type=lark_wiki_spaceLink");
        assertEquals("/wiki/space/1234567890123456789", space.getPath());
        assertNull(space.getQuery());
        assertTrue(assertThrows(HandoutLinkException.class,
                () -> HandoutImporter.readPublicLink(space, () -> false)).getMessage().contains("知识库目录"));
        assertThrows(HandoutLinkException.class, () -> HandoutLink.parse("https://abc.feishu.cn/wiki/abcdef/extra"));
        assertEquals("https://abc.feishu.cn/docx/Abcd1234",
                HandoutLink.parse("https://abc.feishu.cn/docx/Abcd1234?from=copy").toString());
    }

    @Test
    void rejectsLocalAndCredentialedUrlsAndNonPublicDnsResults() throws Exception {
        for (String candidate : List.of("file:///etc/hosts", "http://learn.example.org/a", "https://localhost/",
                "https://me:pw@example.org", "https://example.org:9000", "https://127.0.0.1/test", "https://[::1]/",
                "https://dev.local/a", "https://example.org/a?access_token=secret", "https://a.com/ https://b.com/")) {
            assertThrows(HandoutLinkException.class, () -> HandoutLink.parse(candidate), candidate);
        }
        for (String address : List.of("::1", "::", "fc00::c", "fe80::1", "2001:db8::a", "2002:7f00:1::1",
                "0.0.0.0", "10.12.1.9", "127.0.0.1", "172.18.0.1", "169.254.169.254", "100.64.0.8",
                "192.168.0.1", "::ffff:127.0.0.1", "198.18.0.2", "224.0.0.1")) {
            assertFalse(PublicLinkFetcher.isPublic(InetAddress.getByName(address)), address);
        }
        assertTrue(PublicLinkFetcher.isPublic(InetAddress.getByName("1.1.1.1")));
        assertTrue(PublicLinkFetcher.isPublic(InetAddress.getByName("2606:4700:4700::1111")));
        assertThrows(HandoutException.class, () -> PublicLinkFetcher.fetch(SOURCE, () -> true));
    }

    @Test
    void extractsOnlyStaticArticleAndKeepsCodeAndSource() throws Exception {
        var parsed = html("""
                <html><head><title>Java 数组</title><script>privateScript</script></head>
                <body>unrelated<article><h1>数组遍历</h1><nav>navigation</nav>
                <p>遍历一个数组的时候，先判断下标是否在有效范围内，然后读取下标对应的元素。</p>
                <pre><code>for (int i = 0; i &lt; n; i++) {
                    sum += scores[i];
                }</code></pre><div hidden>hiddenText</div><aside>adventure</aside>
                <footer>irrelevant</footer></article></body></html>""");
        assertEquals("Java 数组", parsed.title());
        assertEquals("html", parsed.format());
        assertEquals("link", parsed.sourceKind());
        assertEquals(SOURCE.toASCIIString(), parsed.sourceUrl());
        assertNull(parsed.source());
        String result = parsed.sections().stream().map(HandoutModels.Section::rendered).toList().toString();
        assertTrue(result.contains("    sum += scores[i];"), result);
        for (String noise : List.of("unrelated", "privateScript", "navigation", "hiddenText", "adventure", "irrelevant")) {
            assertFalse(result.contains(noise), result);
        }
    }

    @Test
    void loginShellAndUnknownBinariesNeverBecomeLectureMaterial() {
        assertThrows(HandoutLinkException.class, () -> html("<script>window.init()</script>"));
        assertEquals(HandoutLinkException.Kind.LOGIN,
                assertThrows(HandoutLinkException.class, () -> html("<form><input type=password></form>")).kind());
        assertThrows(HandoutLinkException.class, () -> read("application/json", "{}".getBytes(StandardCharsets.UTF_8)));
        assertThrows(HandoutLinkException.class, () -> read("text/plain", new byte[]{0, 1, 2}));
    }

    @Test
    void markdownAndOfficeFilesUseLocalParsersWithNoPersistentSourcePath() throws Exception {
        String text = "# 最大值\n\n先初始化最大值，然后遍历数组。";
        assertEquals("md", read("text/markdown", text.getBytes(StandardCharsets.UTF_8)).format());
        assertEquals("txt", read("text/plain", text.getBytes(StandardCharsets.UTF_8)).format());
        Path word = OfficeFixtures.zip(dir.resolve("example.docx"), OfficeFixtures.docx(OfficeFixtures.paragraph("检查数组下标")));
        var office = read("application/octet-stream", Files.readAllBytes(word));
        assertEquals("docx", office.format());
        assertEquals(HandoutImporter.read(word).contentHash(), office.contentHash());
        assertEquals(SOURCE.toASCIIString(), office.sourceUrl());
        assertNull(office.source());
    }

    @Test
    void presentationIsReadFromMemoryWithoutLosingSlideOrder() throws Exception {
        var parts = Map.of("ppt/presentation.xml", OfficeFixtures.presentation("rId1"),
                "ppt/_rels/presentation.xml.rels", OfficeFixtures.rels("rId1", OfficeFixtures.SLIDE_REL, "slides/slide1.xml"),
                "ppt/slides/slide1.xml", OfficeFixtures.slide(OfficeFixtures.shape("title", OfficeFixtures.p("Java 数组"))
                        + OfficeFixtures.shape("", OfficeFixtures.p("按下标遍历数组"))));
        Path slides = OfficeFixtures.zip(dir.resolve("course.pptx"), parts);
        var parsed = read("application/octet-stream", Files.readAllBytes(slides));
        assertEquals("pptx", parsed.format());
        assertEquals(HandoutImporter.read(slides).contentHash(), parsed.contentHash());
    }

    @Test
    void recognizesPdfByBytesWithoutExtension() throws Exception {
        byte[] pdf = PdfFixtures.document(List.of(PdfFixtures.PageSpec.text(PdfFixtures.lines("F1", 11, 72, 740,
                List.of("Generics let a collection say what it holds. Wildcards make that flexible.".repeat(3))))),
                PdfFixtures.Xref.STREAM, true, true, "");
        assertEquals("pdf", read("application/octet-stream", pdf).format());
    }
}
