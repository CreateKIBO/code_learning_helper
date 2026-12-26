package com.codementor.course.handout;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fetches one public Feishu page as an anonymous visitor: no cookie store, no credentials, no Referer, redirects
 * followed by hand only to https hosts on the allow list, bounded time and body size, plain (identity) encoding.
 * Response cookies are ignored. The HTML stays in memory and is never written anywhere.
 */
public final class FeishuFetcher {
    public static final int MAX_BODY_BYTES = 5 * 1024 * 1024;
    public static final int MAX_REDIRECTS = 3;
    static final String USER_AGENT = "Mozilla/5.0 CodeMentor";
    private static final Pattern META_CHARSET = Pattern.compile("(?i)<meta[^>]+charset\\s*=\\s*[\"']?([A-Za-z0-9_-]+)");

    /** Where requests may go and how long they may take; tests may allow a local http server. */
    public record Policy(Predicate<URI> allowed, Duration connectTimeout, Duration totalTimeout, int maxBytes,
                         int maxRedirects) {
        public static final Policy DEFAULT = new Policy(
                uri -> "https".equalsIgnoreCase(uri.getScheme()) && uri.getRawUserInfo() == null
                        && (uri.getPort() == -1 || uri.getPort() == 443) && FeishuLink.allowedHost(uri.getHost()),
                Duration.ofSeconds(8), Duration.ofSeconds(20), MAX_BODY_BYTES, MAX_REDIRECTS);
    }

    /** The page as received: final address, status, decoded HTML, its byte count and Last-Modified (or 0). */
    public record Fetched(URI uri, int status, String html, int bytes, long lastModified) {}

    private static volatile HttpClient sharedDefaultClient;

    private final Policy policy;
    private final HttpClient client;

    public FeishuFetcher() {
        this(Policy.DEFAULT);
    }

    public FeishuFetcher(Policy policy) {
        this.policy = policy;
        // Share one anonymous client for default connect timeout so repeated imports do not leak
        // JDK 17 SelectorManager threads and keep-alive pools.
        this.client = Policy.DEFAULT.connectTimeout().equals(policy.connectTimeout())
                ? defaultClient()
                : newClient(policy.connectTimeout());
    }

    private static HttpClient defaultClient() {
        HttpClient existing = sharedDefaultClient;
        if (existing != null) return existing;
        synchronized (FeishuFetcher.class) {
            if (sharedDefaultClient == null) {
                sharedDefaultClient = newClient(Policy.DEFAULT.connectTimeout());
            }
            return sharedDefaultClient;
        }
    }

    private static HttpClient newClient(Duration connectTimeout) {
        // Deliberately no cookieHandler and no authenticator: the visit is anonymous.
        return HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    HttpClient clientForTests() {
        return client;
    }

    static HttpRequest request(URI uri, Duration timeout) {
        return HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml")
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .header("Accept-Encoding", "identity")
                .GET()
                .build();
    }

    public Fetched fetch(URI start, BooleanSupplier cancelled) throws HandoutException {
        if (!policy.allowed().test(start)) throw new HandoutLinkException(HandoutLinkException.Kind.NOT_ALLOWED);
        long deadline = System.nanoTime() + policy.totalTimeout().toNanos();
        URI uri = start;
        for (int hop = 0; ; hop++) {
            if (cancelled.getAsBoolean()) throw new HandoutException("已取消。");
            Fetched fetched = once(uri, deadline, cancelled);
            int status = fetched.status();
            if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                if (fetched.html() == null || hop >= policy.maxRedirects()) {
                    throw new HandoutLinkException(HandoutLinkException.Kind.REDIRECTS);
                }
                URI target;
                try {
                    target = uri.resolve(fetched.html().strip());
                } catch (IllegalArgumentException bad) {
                    throw new HandoutLinkException(HandoutLinkException.Kind.REDIRECTS);
                }
                if (FeishuLink.isLoginRedirect(target)) throw new HandoutLinkException(HandoutLinkException.Kind.LOGIN);
                if (!policy.allowed().test(target)) throw new HandoutLinkException(HandoutLinkException.Kind.REDIRECTS);
                uri = target;
                continue;
            }
            return fetched;
        }
    }

    /** One request. For a redirect, {@code html} carries the Location header instead of a body. */
    private Fetched once(URI uri, long deadline, BooleanSupplier cancelled) throws HandoutException {
        long left = deadline - System.nanoTime();
        if (left <= 0) throw new HandoutLinkException(HandoutLinkException.Kind.TIMEOUT);
        AtomicBoolean tooLarge = new AtomicBoolean();
        CompletableFuture<HttpResponse<byte[]>> future = client.sendAsync(request(uri, Duration.ofNanos(left)),
                info -> new Bounded(policy.maxBytes(), tooLarge, redirect(info.statusCode())
                        || info.headers().firstValueAsLong("Content-Length").orElse(-1) > policy.maxBytes()));
        HttpResponse<byte[]> response;
        try {
            while (true) {
                if (cancelled.getAsBoolean()) {
                    future.cancel(true);
                    throw new HandoutException("已取消。");
                }
                long wait = deadline - System.nanoTime();
                if (wait <= 0) {
                    future.cancel(true);
                    throw new HandoutLinkException(HandoutLinkException.Kind.TIMEOUT);
                }
                try {
                    response = future.get(Math.min(TimeUnit.NANOSECONDS.toMillis(wait) + 1, 200), TimeUnit.MILLISECONDS);
                    break;
                } catch (TimeoutException tick) {
                    // keep waiting until the deadline or cancellation
                }
            }
        } catch (RuntimeException | Error stopped) {
            // The IDE's cancellation arrives as an unchecked exception: stop the request before passing it on.
            future.cancel(true);
            throw stopped;
        } catch (InterruptedException interrupted) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new HandoutException("已取消。");
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof HttpTimeoutException || cause instanceof HttpConnectTimeoutException) {
                throw new HandoutLinkException(HandoutLinkException.Kind.TIMEOUT);
            }
            throw new HandoutLinkException(HandoutLinkException.Kind.NETWORK);
        }
        int status = response.statusCode();
        if (redirect(status)) {
            String location = response.headers().firstValue("Location").orElse(null);
            return new Fetched(uri, status, location, 0, 0);
        }
        long declared = response.headers().firstValueAsLong("Content-Length").orElse(-1);
        if (tooLarge.get() || declared > policy.maxBytes()) throw new HandoutLinkException(HandoutLinkException.Kind.TOO_LARGE);
        byte[] body = response.body() == null ? new byte[0] : response.body();
        String type = response.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT);
        if (status >= 200 && status < 300 && !type.isEmpty() && !type.contains("text/html") && !type.contains("xhtml")) {
            throw new HandoutLinkException(HandoutLinkException.Kind.NOT_HTML);
        }
        String html = new String(body, charset(type, body));
        long modified = response.headers().firstValue("Last-Modified").map(FeishuFetcher::httpDate).orElse(0L);
        return new Fetched(uri, status, html, body.length, modified);
    }

    private static boolean redirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static long httpDate(String value) {
        try {
            return ZonedDateTime.parse(value.strip(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
        } catch (RuntimeException unreadable) {
            return 0;
        }
    }

    static Charset charset(String contentType, byte[] body) {
        String name = null;
        int at = contentType.indexOf("charset=");
        if (at >= 0) name = contentType.substring(at + 8).replaceAll("[\";\\s].*$", "").replace("\"", "");
        if (name == null || name.isBlank()) {
            Matcher matcher = META_CHARSET.matcher(new String(body, 0, Math.min(body.length, 4096), StandardCharsets.ISO_8859_1));
            if (matcher.find()) name = matcher.group(1);
        }
        try {
            return name == null || name.isBlank() ? StandardCharsets.UTF_8 : Charset.forName(name);
        } catch (RuntimeException unknown) {
            return StandardCharsets.UTF_8;
        }
    }

    /** Collects at most {@code max} bytes; beyond that it stops reading and flags the body as too large. */
    private static final class Bounded implements HttpResponse.BodySubscriber<byte[]> {
        private final int max;
        private final AtomicBoolean tooLarge;
        private final boolean skip;
        private final ByteArrayOutputStream out = new ByteArrayOutputStream(16 * 1024);
        private final CompletableFuture<byte[]> body = new CompletableFuture<>();
        private volatile Flow.Subscription subscription;

        Bounded(int max, AtomicBoolean tooLarge, boolean skip) {
            this.max = max;
            this.tooLarge = tooLarge;
            this.skip = skip;
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return body;
        }

        @Override
        public void onSubscribe(Flow.Subscription newSubscription) {
            subscription = newSubscription;
            if (skip) {
                // Redirects and declared-oversized bodies are not read at all.
                newSubscription.cancel();
                body.complete(new byte[0]);
            } else {
                newSubscription.request(1);
            }
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            if (body.isDone()) return;
            for (ByteBuffer buffer : buffers) {
                int size = buffer.remaining();
                if (out.size() > max - size) {
                    tooLarge.set(true);
                    subscription.cancel();
                    body.complete(new byte[0]);
                    return;
                }
                byte[] chunk = new byte[size];
                buffer.get(chunk);
                out.writeBytes(chunk);
            }
            subscription.request(1);
        }

        @Override
        public void onError(Throwable error) {
            body.completeExceptionally(error);
        }

        @Override
        public void onComplete() {
            body.complete(out.toByteArray());
        }
    }
}
