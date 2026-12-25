package com.codementor.course.handout;

import com.intellij.util.concurrency.AppExecutorUtil;
import org.apache.http.Header;
import org.apache.http.HttpResponse;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.config.ConnectionConfig;
import org.apache.http.config.MessageConstraints;
import org.apache.http.impl.client.HttpClientBuilder;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;

import java.io.IOException;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static com.codementor.course.handout.HandoutLinkException.Kind;

/** Uses the IDE's bundled HTTP client so the socket connects to the exact addresses that passed validation. */
final class PublicLinkFetcher {
    static final int LIMIT = 5 * 1024 * 1024;
    record Response(URI uri, String type, byte[] bytes) {}

    private PublicLinkFetcher() {}

    static Response fetch(URI start, BooleanSupplier cancelled) throws HandoutException {
        return fetch(start, cancelled, () -> client().build());
    }

    static Response fetch(URI start, BooleanSupplier cancelled, Supplier<CloseableHttpClient> clients) throws HandoutException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        URI uri = start;
        for (int hop = 0; ; hop++) {
            check(cancelled, deadline);
            if (hop > 3 || !HandoutLink.safeAddress(uri)) {
                throw error(Kind.REDIRECTS, "链接跳转次数过多或目标地址不安全，已停止读取。");
            }
            HttpGet request = new HttpGet(uri.toASCIIString());
            request.setHeader("Accept-Encoding", "identity");
            request.setHeader("User-Agent", FeishuFetcher.USER_AGENT);
            var timer = AppExecutorUtil.getAppScheduledExecutorService().scheduleWithFixedDelay(() -> {
                if (cancelled.getAsBoolean() || System.nanoTime() >= deadline) request.abort();
            }, 100, 100, TimeUnit.MILLISECONDS);
            try (CloseableHttpClient client = clients.get();
                 CloseableHttpResponse response = client.execute(request)) {
                check(cancelled, deadline);
                int status = response.getStatusLine().getStatusCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String target = header(response, "Location");
                    if (target.isBlank()) throw error(Kind.REDIRECTS, "网页没有提供跳转地址。");
                    uri = uri.resolve(target);
                    if (FeishuLink.isLoginRedirect(uri)) throw login();
                    continue;
                }
                if (status == 401) throw login();
                if (status == 403) throw error(Kind.NO_PERMISSION, "网站拒绝匿名读取，请使用有权导出的文件或粘贴正文。");
                if (status != 200 || response.getEntity() == null) {
                    throw error(Kind.NETWORK, "网站未返回完整的讲义内容（HTTP " + status + "）。");
                }
                String encoding = header(response, "Content-Encoding");
                if (!encoding.isBlank() && !encoding.equalsIgnoreCase("identity")) {
                    throw error(Kind.NOT_HTML, "网站要求压缩传输，请下载后从文件导入。");
                }
                if (response.getEntity().getContentLength() > LIMIT) throw tooLarge();
                byte[] bytes = response.getEntity().getContent().readNBytes(LIMIT + 1);
                check(cancelled, deadline);
                if (bytes.length > LIMIT) throw tooLarge();
                return new Response(uri, header(response, "Content-Type"), bytes);
            } catch (HandoutException problem) {
                throw problem;
            } catch (IOException | IllegalArgumentException failure) {
                check(cancelled, deadline);
                if (failure instanceof SocketTimeoutException) throw timeout();
                if (failure instanceof BlockedAddress) throw error(Kind.NOT_ALLOWED, "已阻止访问非公网地址。");
                if (failure instanceof java.net.SocketException && failure.getMessage() != null
                        && failure.getMessage().contains("Permission denied")) {
                    throw error(Kind.NETWORK, "当前环境不允许 IDE 直连网站。请在浏览器中下载讲义，或复制正文后粘贴。");
                }
                throw error(Kind.NETWORK, "无法读取这个公开链接，请检查地址和网络，或改用文件导入。");
            } finally {
                timer.cancel(false);
            }
        }
    }

    static HttpClientBuilder client() {
        return HttpClients.custom().disableCookieManagement().disableAuthCaching().disableAutomaticRetries()
                .disableRedirectHandling().disableContentCompression()
                .setDefaultRequestConfig(RequestConfig.custom().setAuthenticationEnabled(false)
                        .setConnectTimeout(8000).setSocketTimeout(12000).build())
                .setDefaultConnectionConfig(ConnectionConfig.custom().setMessageConstraints(MessageConstraints.custom()
                        .setMaxHeaderCount(100).setMaxLineLength(8192).build()).build())
                .setDnsResolver(host -> {
                    InetAddress[] addresses = InetAddress.getAllByName(host);
                    for (InetAddress address : addresses) if (!isPublic(address)) throw new BlockedAddress();
                    return addresses;
                });
    }

    static boolean isPublic(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isSiteLocalAddress()
                || address.isLinkLocalAddress() || address.isMulticastAddress()) return false;
        byte[] ip = address.getAddress();
        int a = ip[0] & 255, b = ip[1] & 255, c = ip[2] & 255;
        if (ip.length == 16) {
            // Only global unicast. Exclude transition, special-purpose and documentation ranges.
            return (a & 0xe0) == 0x20 && !(a == 0x20 && (b == 2 || b == 1 && (c < 2 || c == 13 && ip[3] == (byte) 184)))
                    && !(a == 0x3f && b == 0xff);
        }
        return a != 0 && a < 224 && !(a == 100 && b >= 64 && b <= 127)
                && !(a == 192 && (b == 0 || b == 88 && c == 99))
                && !(a == 198 && (b == 18 || b == 19 || b == 51 && c == 100))
                && !(a == 203 && b == 0 && c == 113) && !(a == 168 && b == 63 && c == 129 && ip[3] == 16);
    }

    private static class BlockedAddress extends UnknownHostException {}

    private static String header(HttpResponse response, String name) {
        Header header = response.getFirstHeader(name);
        return header == null ? "" : header.getValue();
    }

    private static void check(BooleanSupplier cancelled, long deadline) throws HandoutException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new HandoutException("已取消。");
        if (System.nanoTime() >= deadline) throw timeout();
    }

    static HandoutLinkException error(Kind kind, String message) {
        return new HandoutLinkException(kind, message);
    }

    static HandoutLinkException login() {
        return error(Kind.LOGIN, "这个页面需要登录。请使用公开的单篇链接，或在有权限时导出文件、复制正文后导入。");
    }

    private static HandoutLinkException timeout() {
        return error(Kind.TIMEOUT, "读取链接超时，请稍后重试或改用文件导入。");
    }

    private static HandoutLinkException tooLarge() {
        return error(Kind.TOO_LARGE, "在线讲义超过 5 MB，请下载后从文件导入。");
    }
}
