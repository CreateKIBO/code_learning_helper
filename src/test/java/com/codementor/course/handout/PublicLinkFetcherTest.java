package com.codementor.course.handout;

import com.sun.net.httpserver.HttpServer;
import org.apache.http.HttpHost;
import org.apache.http.conn.routing.HttpRoute;
import org.apache.http.impl.client.CloseableHttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PublicLinkFetcherTest {
    private HttpServer server;
    private final AtomicInteger hits = new AtomicInteger();
    private final AtomicBoolean sentCredentials = new AtomicBoolean();

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            hits.incrementAndGet();
            var headers = exchange.getRequestHeaders();
            if (headers.containsKey("Cookie") || headers.containsKey("Authorization") || headers.containsKey("Referer")) {
                sentCredentials.set(true);
            }
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                if (path.equals("/ok")) {
                    byte[] data = "# 数组下标\n\n从零开始".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "text/markdown");
                    exchange.sendResponseHeaders(200, data.length);
                    exchange.getResponseBody().write(data);
                } else if (path.equals("/large")) {
                    exchange.sendResponseHeaders(200, PublicLinkFetcher.LIMIT + 1);
                } else {
                    String location = switch (path) {
                        case "/private" -> "https://127.0.0.1/no";
                        case "/login" -> "https://accounts.example.org/login";
                        case "/loop" -> "/loop";
                        default -> "/ok";
                    };
                    exchange.getResponseHeaders().add("Set-Cookie", "sid=private; Path=/");
                    exchange.getResponseHeaders().set("Location", location);
                    exchange.sendResponseHeaders(302, -1);
                }
            }
        });
        server.start();
    }

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    // Route only these test requests to the fixture. The production URL checks stay active on every hop.
    private CloseableHttpClient fixture() {
        var local = new HttpHost("127.0.0.1", server.getAddress().getPort(), "http");
        return PublicLinkFetcher.client().setRoutePlanner((host, request, context) -> new HttpRoute(local))
                .setDnsResolver(InetAddress::getAllByName).build();
    }

    private PublicLinkFetcher.Response fetch(String path) throws HandoutException {
        return PublicLinkFetcher.fetch(URI.create("https://lecture.example.org/" + path), () -> false, this::fixture);
    }

    @Test
    void redirectRechecksEveryTargetWithoutSendingCookies() throws Exception {
        var result = fetch("start");
        assertEquals("text/markdown", result.type());
        assertEquals("/ok", result.uri().getPath());
        assertFalse(sentCredentials.get());
        assertEquals(2, hits.get());
        assertEquals(HandoutLinkException.Kind.REDIRECTS, assertThrows(HandoutLinkException.class, () -> fetch("private")).kind());
        assertEquals(3, hits.get());
        assertEquals(HandoutLinkException.Kind.LOGIN, assertThrows(HandoutLinkException.class, () -> fetch("login")).kind());
        assertEquals(4, hits.get());
    }

    @Test
    void oversizedResponsesAndRedirectLoopsAreBounded() {
        assertEquals(HandoutLinkException.Kind.TOO_LARGE, assertThrows(HandoutLinkException.class, () -> fetch("large")).kind());
        assertEquals(HandoutLinkException.Kind.REDIRECTS, assertThrows(HandoutLinkException.class, () -> fetch("loop")).kind());
        assertEquals(5, hits.get());
    }
}
