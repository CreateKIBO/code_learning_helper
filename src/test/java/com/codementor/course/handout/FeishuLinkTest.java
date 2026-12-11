package com.codementor.course.handout;

import com.codementor.course.handout.HandoutLinkException.Kind;
import com.codementor.course.handout.HandoutModels.Parsed;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FeishuLinkTest {
    private HttpServer server;
    private ExecutorService executor;
    private final List<Map<String, List<String>>> requests = new CopyOnWriteArrayList<>();
    private final Map<String, Handler> routes = new ConcurrentHashMap<>();

    private interface Handler {
        void handle(HttpExchange exchange) throws Exception;
    }

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
        if (executor != null) executor.shutdownNow();
    }

    // ------------------------------------------------------------------ fixtures

    static final String PUBLIC = """
            <!DOCTYPE html>
            <html><head><title>Java 集合讲义 - 飞书云文档</title>
            <meta property="og:title" content="Java 集合讲义">
            <script>window.__DATA__ = {"secret": "不应出现在正文里"};</script>
            <style>.x { color: red }</style></head>
            <body><div class="doc">
            <h1>第3章 集合</h1>
            <p>ArrayList 底层是动态数组，按下标访问很快；在中间插入或删除元素需要移动后面的元素，所以比较慢。</p>
            <h2>3.1 遍历</h2>
            <ul><li>for-each 写法最简洁</li><li><p>需要删除时使用 <code>Iterator.remove()</code></p></li></ul>
            <pre><code>for (String name : names) {
                System.out.println(name);
            }</code></pre>
            <p>遍历时直接调用 list.remove 会抛出 ConcurrentModificationException，这是很多同学第一次写删除逻辑时遇到的问题。
            如果确实需要边遍历边删除，请使用迭代器，或者先收集要删除的元素再统一删除。</p>
            <noscript>请开启 JavaScript</noscript>
            </div></body></html>
            """;

    static final String LOGIN = """
            <html><head><title>登录 - 飞书</title></head><body>
            <div>欢迎使用飞书</div><form action="/accounts/login"><input name="mobile"><input type="password" name="pwd">
            <button>登录</button></form><a>扫码登录</a></body></html>
            """;

    static final String NO_PERMISSION = """
            <html><head><title>飞书云文档</title></head><body>
            <div>你没有权限访问该文档</div><div>可以向文档所有者申请权限</div><button>申请权限</button></body></html>
            """;

    static final String NOT_FOUND = """
            <html><head><title>飞书云文档</title></head><body><div>文档已删除或不存在</div></body></html>
            """;

    static final String SHELL = """
            <html><head><title>Java 集合讲义 - 飞书云文档</title>
            <meta property="og:title" content="Java 集合讲义"><meta name="description" content="一份讲义">
            <script src="/static/app.js"></script><script>render(document.getElementById('root'))</script>
            </head><body><div id="root"></div><noscript>请开启 JavaScript 后查看</noscript></body></html>
            """;

    private static FeishuPageClassifier.Kind classify(int status, String html) throws HandoutException {
        return FeishuPageClassifier.classify(status, HtmlTextParser.parse(html));
    }

    // ------------------------------------------------------------------ links

    @Test
    void linksAreFoundInShareTextAndReducedToTheirPublicForm() throws Exception {
        assertEquals(URI.create("https://abc.feishu.cn/docx/AbCdEf123456"),
                FeishuLink.parse("https://abc.feishu.cn/docx/AbCdEf123456?from=from_copylink&sheet=x#part-3"));
        assertEquals(URI.create("https://team.larksuite.com/wiki/Wk12345678"),
                FeishuLink.parse("张三邀请你查看「集合讲义」 https://team.larksuite.com/wiki/Wk12345678?from=share 点击打开"));
        assertEquals(URI.create("https://x.larkoffice.com/docs/doccnAbcdef"), FeishuLink.parse("https://X.LarkOffice.com/docs/doccnAbcdef"));
        assertEquals(URI.create("https://feishu.cn/docx/AbCdEf123456"), FeishuLink.parse("https://feishu.cn/docx/AbCdEf123456/"));
        assertTrue(FeishuLink.allowedHost("a.b.feishu.cn"));
        assertFalse(FeishuLink.allowedHost("feishu.cn.evil.com"));
        assertFalse(FeishuLink.allowedHost("evilfeishu.cn"));

        assertEquals(Kind.INVALID, kind(() -> FeishuLink.parse("http://abc.feishu.cn/docx/AbCdEf123456")));
        assertEquals(Kind.INVALID, kind(() -> FeishuLink.parse("没有链接")));
        assertEquals(Kind.INVALID, kind(() -> FeishuLink.parse("https://abc.feishu.cn/hc/zh-CN/articles")));
        assertEquals(Kind.NOT_ALLOWED, kind(() -> FeishuLink.parse("https://docs.example.com/docx/AbCdEf123456")));
        assertEquals(Kind.NOT_ALLOWED, kind(() -> FeishuLink.parse("https://user:pw@abc.feishu.cn/docx/AbCdEf123456")));
        assertEquals(Kind.NOT_ALLOWED, kind(() -> FeishuLink.parse("https://abc.feishu.cn:8443/docx/AbCdEf123456")));
        for (String type : List.of("sheets", "base", "mindnotes", "file", "slides", "minutes", "drive")) {
            assertEquals(Kind.UNSUPPORTED_TYPE, kind(() -> FeishuLink.parse("https://abc.feishu.cn/" + type + "/AbCdEf123456")), type);
        }
        assertTrue(Kind.UNSUPPORTED_TYPE.message.contains("表格"));
    }

    private interface Call {
        void run() throws Exception;
    }

    private static Kind kind(Call call) {
        return assertThrows(HandoutLinkException.class, call::run).kind();
    }

    @Test
    void fallbackMessagesLeadWithDocxAndPdfAndKeepPasting() {
        for (Kind kind : List.of(Kind.LOGIN, Kind.NO_PERMISSION, Kind.SHELL, Kind.TIMEOUT)) {
            String message = kind.message;
            assertTrue(message.contains(".docx") || message.contains("Word"), message);
            assertTrue(message.contains("PDF"), message);
            int md = message.indexOf("Markdown");
            if (md >= 0) assertTrue(md > message.indexOf("PDF"), "Markdown is only mentioned after .docx / PDF");
        }
        assertTrue(Kind.LOGIN.message.contains("不保存账号或 Cookie"));
        assertTrue(Kind.LOGIN.message.contains("粘贴"));
        assertTrue(Kind.TOO_LARGE.message.contains("5 MB"));
        assertTrue(HandoutException.UNSUPPORTED.contains(".pdf") && HandoutException.UNSUPPORTED.contains("飞书公开链接"));
    }

    // ------------------------------------------------------------------ pages

    @Test
    void publicPagesBecomeMarkdownSectionsWithoutScripts() throws Exception {
        HtmlTextParser.Page page = HtmlTextParser.parse(PUBLIC);
        assertEquals("Java 集合讲义", page.title());
        assertEquals(FeishuPageClassifier.Kind.PUBLIC, FeishuPageClassifier.classify(200, page));
        assertFalse(page.text().contains("secret") || page.text().contains("color") || page.text().contains("JavaScript"), page.text());
        assertTrue(page.text().contains("# 第3章 集合"), page.text());
        assertTrue(page.text().contains("## 3.1 遍历"), page.text());
        assertTrue(page.text().contains("- for-each 写法最简洁"), page.text());
        assertTrue(page.text().contains("`Iterator.remove()`"), page.text());
        assertTrue(page.text().contains("```\nfor (String name : names) {\n    System.out.println(name);\n}\n```"), page.text());
    }

    @Test
    void loginPermissionMissingAndEmptyShellPagesAreRecognised() throws Exception {
        assertEquals(FeishuPageClassifier.Kind.LOGIN, classify(200, LOGIN));
        assertEquals(FeishuPageClassifier.Kind.NO_PERMISSION, classify(200, NO_PERMISSION));
        assertEquals(FeishuPageClassifier.Kind.NOT_FOUND, classify(200, NOT_FOUND));
        assertEquals(FeishuPageClassifier.Kind.SHELL, classify(200, SHELL));
        assertEquals(FeishuPageClassifier.Kind.LOGIN, classify(401, PUBLIC));
        assertEquals(FeishuPageClassifier.Kind.NO_PERMISSION, classify(403, PUBLIC));
        assertEquals(FeishuPageClassifier.Kind.NOT_FOUND, classify(404, PUBLIC));
        assertEquals(FeishuPageClassifier.Kind.NOT_FOUND, classify(410, PUBLIC));
        assertEquals(FeishuPageClassifier.Kind.ERROR, classify(500, PUBLIC));
        // A real document that merely talks about permissions is still a document.
        String long_ = PUBLIC.replace("<h2>", "<p>" + "没有权限时请联系老师，申请权限后再看。这一段是正文的一部分。".repeat(60) + "</p><h2>");
        assertEquals(FeishuPageClassifier.Kind.PUBLIC, classify(200, long_));
    }

    @Test
    void htmlEntitiesNeverReachOutside() throws Exception {
        String html = "<!DOCTYPE html [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><html><body><p>前&x;后 &amp; 完</p></body></html>";
        HtmlTextParser.Page page = HtmlTextParser.parse(html);
        assertFalse(page.text().contains("root:"), page.text());
        assertTrue(page.text().contains("&"), page.text());
    }

    // ------------------------------------------------------------------ fetching

    private URI serve() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            requests.add(Map.copyOf(exchange.getRequestHeaders()));
            Handler handler = routes.get(exchange.getRequestURI().getPath());
            try {
                if (handler == null) {
                    send(exchange, 404, "text/html", "<p>no</p>");
                } else {
                    handler.handle(exchange);
                }
            } catch (Exception ignored) {
                // the client went away
            } finally {
                exchange.close();
            }
        });
        server.start();
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    private static void send(HttpExchange exchange, int status, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }
    }

    private static void redirect(HttpExchange exchange, String location) throws IOException {
        exchange.getResponseHeaders().set("Location", location);
        exchange.sendResponseHeaders(302, -1);
    }

    private static FeishuFetcher local(Duration total, int maxBytes) {
        return new FeishuFetcher(new FeishuFetcher.Policy(
                uri -> "http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost()),
                Duration.ofSeconds(2), total, maxBytes, FeishuFetcher.MAX_REDIRECTS));
    }

    @Test
    void aPublicPageIsReadAnonymouslyAndOnlyItsTextIsKept() throws Exception {
        URI base = serve();
        routes.put("/docx/AbCdEf123456", exchange -> {
            exchange.getResponseHeaders().add("Set-Cookie", "session=abc; Path=/");
            exchange.getResponseHeaders().set("Last-Modified", "Wed, 09 Dec 2026 08:00:00 GMT");
            send(exchange, 200, "text/html; charset=utf-8", PUBLIC);
        });
        routes.put("/start", exchange -> redirect(exchange, "/docx/AbCdEf123456"));
        FeishuFetcher fetcher = local(Duration.ofSeconds(10), FeishuFetcher.MAX_BODY_BYTES);
        URI link = base.resolve("/start");
        Parsed parsed = HandoutImporter.readLink(link, fetcher, () -> false);
        Parsed again = HandoutImporter.readLink(link, fetcher, () -> false);

        assertEquals("feishu", parsed.format());
        assertEquals("Java 集合讲义", parsed.title());
        assertNull(parsed.source());
        assertEquals(link.toString(), parsed.sourceUrl());
        assertEquals(HandoutModels.SOURCE_LINK, parsed.sourceKind());
        assertEquals(java.time.Instant.parse("2026-12-09T08:00:00Z").toEpochMilli(), parsed.modified());
        assertEquals(PUBLIC.getBytes(StandardCharsets.UTF_8).length, parsed.size());
        assertEquals(parsed.fileHash(), again.fileHash(), "the hash is of the extracted text, stable across fetches");
        assertEquals(parsed.sections().stream().map(s -> s.id).toList(), again.sections().stream().map(s -> s.id).toList());
        assertTrue(parsed.sections().get(0).locator.startsWith("§ "), parsed.sections().get(0).locator);
        assertTrue(parsed.sections().stream().anyMatch(s -> s.codeBlocks.stream()
                .anyMatch(b -> b.code.equals("for (String name : names) {\n    System.out.println(name);\n}"))));

        assertEquals(4, requests.size(), "two requests per read: the redirect and the page");
        for (Map<String, List<String>> headers : requests) {
            for (String name : headers.keySet()) {
                String lower = name.toLowerCase(java.util.Locale.ROOT);
                assertFalse(lower.equals("cookie") || lower.equals("authorization") || lower.equals("referer")
                        || lower.equals("proxy-authorization"), "sent " + name);
            }
            assertEquals(List.of(FeishuFetcher.USER_AGENT), headers.get("User-agent"));
            assertEquals(List.of("identity"), headers.get("Accept-encoding"));
        }
    }

    @Test
    void problemPagesAndStatusesBecomeFallbacks() throws Exception {
        URI base = serve();
        routes.put("/login", exchange -> send(exchange, 200, "text/html", LOGIN));
        routes.put("/denied", exchange -> send(exchange, 200, "text/html", NO_PERMISSION));
        routes.put("/shell", exchange -> send(exchange, 200, "text/html", SHELL));
        routes.put("/forbidden", exchange -> send(exchange, 403, "text/html", "<p>403</p>"));
        routes.put("/redirect-login", exchange -> redirect(exchange, "/accounts/page/login?redirect_uri=x"));
        routes.put("/json", exchange -> send(exchange, 200, "application/json", "{\"a\":1}"));
        FeishuFetcher fetcher = local(Duration.ofSeconds(10), FeishuFetcher.MAX_BODY_BYTES);
        assertEquals(Kind.LOGIN, kind(() -> HandoutImporter.readLink(base.resolve("/login"), fetcher, () -> false)));
        assertEquals(Kind.NO_PERMISSION, kind(() -> HandoutImporter.readLink(base.resolve("/denied"), fetcher, () -> false)));
        assertEquals(Kind.SHELL, kind(() -> HandoutImporter.readLink(base.resolve("/shell"), fetcher, () -> false)));
        assertEquals(Kind.NO_PERMISSION, kind(() -> HandoutImporter.readLink(base.resolve("/forbidden"), fetcher, () -> false)));
        assertEquals(Kind.NOT_FOUND, kind(() -> HandoutImporter.readLink(base.resolve("/missing"), fetcher, () -> false)));
        assertEquals(Kind.LOGIN, kind(() -> HandoutImporter.readLink(base.resolve("/redirect-login"), fetcher, () -> false)));
        assertEquals(Kind.NOT_HTML, kind(() -> HandoutImporter.readLink(base.resolve("/json"), fetcher, () -> false)));
    }

    @Test
    void redirectsAreLimitedAndEveryHopMustStayAllowed() throws Exception {
        URI base = serve();
        for (int i = 0; i < 6; i++) {
            int next = i + 1;
            routes.put("/hop" + i, exchange -> redirect(exchange, "/hop" + next));
        }
        routes.put("/hop6", exchange -> send(exchange, 200, "text/html", PUBLIC));
        routes.put("/away", exchange -> redirect(exchange, "https://evil.example.com/docx/AbCdEf123456"));
        routes.put("/plain", exchange -> redirect(exchange, "http://abc.feishu.cn/docx/AbCdEf123456"));
        FeishuFetcher fetcher = local(Duration.ofSeconds(10), FeishuFetcher.MAX_BODY_BYTES);
        assertEquals(Kind.REDIRECTS, kind(() -> fetcher.fetch(base.resolve("/hop0"), () -> false)));
        assertEquals(FeishuFetcher.MAX_REDIRECTS + 1, requests.size(), "stops after " + FeishuFetcher.MAX_REDIRECTS + " redirects");
        assertEquals(200, fetcher.fetch(base.resolve("/hop3"), () -> false).status(), "three hops are fine");
        assertEquals(Kind.REDIRECTS, kind(() -> fetcher.fetch(base.resolve("/away"), () -> false)));
        assertEquals(Kind.REDIRECTS, kind(() -> fetcher.fetch(base.resolve("/plain"), () -> false)));

        // The real policy: https only, allowed hosts only, checked before anything is sent.
        FeishuFetcher real = new FeishuFetcher();
        int before = requests.size();
        assertEquals(Kind.NOT_ALLOWED, kind(() -> real.fetch(base.resolve("/hop6"), () -> false)));
        assertEquals(Kind.NOT_ALLOWED, kind(() -> real.fetch(URI.create("https://example.com/docx/x"), () -> false)));
        assertEquals(before, requests.size());
        assertTrue(FeishuFetcher.Policy.DEFAULT.allowed().test(URI.create("https://abc.larkoffice.com/wiki/AbCdEf123456")));
        assertFalse(FeishuFetcher.Policy.DEFAULT.allowed().test(URI.create("http://abc.feishu.cn/wiki/AbCdEf123456")));
    }

    @Test
    void slowAndOversizedPagesStopEarly() throws Exception {
        URI base = serve();
        AtomicBoolean released = new AtomicBoolean();
        routes.put("/slow", exchange -> {
            for (int i = 0; i < 50 && !released.get(); i++) Thread.sleep(100);
            send(exchange, 200, "text/html", PUBLIC);
        });
        routes.put("/declared", exchange -> send(exchange, 200, "text/html", "x".repeat(4096)));
        routes.put("/chunked", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                for (int i = 0; i < 64; i++) out.write("y".repeat(1024).getBytes(StandardCharsets.UTF_8));
            }
        });
        FeishuFetcher quick = local(Duration.ofMillis(400), FeishuFetcher.MAX_BODY_BYTES);
        long start = System.nanoTime();
        assertEquals(Kind.TIMEOUT, kind(() -> quick.fetch(base.resolve("/slow"), () -> false)));
        assertTrue(System.nanoTime() - start < 3_000_000_000L, "the overall timeout ends the wait");
        released.set(true);

        FeishuFetcher small = local(Duration.ofSeconds(10), 1024);
        assertEquals(Kind.TOO_LARGE, kind(() -> small.fetch(base.resolve("/declared"), () -> false)));
        assertEquals(Kind.TOO_LARGE, kind(() -> small.fetch(base.resolve("/chunked"), () -> false)));

        AtomicBoolean cancel = new AtomicBoolean();
        routes.put("/slow2", exchange -> {
            cancel.set(true);
            for (int i = 0; i < 50; i++) Thread.sleep(100);
            send(exchange, 200, "text/html", PUBLIC);
        });
        HandoutException cancelled = assertThrows(HandoutException.class,
                () -> local(Duration.ofSeconds(10), 1024).fetch(base.resolve("/slow2"), cancel::get));
        assertEquals("已取消。", cancelled.getMessage());
    }
}
