package com.codementor.course.handout;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure parsing for the form. DNS and the actual connection are always done on the worker. */
public final class HandoutLink {
    private static final Pattern URL = Pattern.compile("(?i)https?://[^\\s\"'<>（）【】，。、\\u3000]+");
    private static final Pattern IDENTIFIER = Pattern.compile(
            "(?i)(id|article_id|doc_id|page|p|v|lang|version|chapter|file_id)=[a-z0-9_.-]{1,96}");

    private HandoutLink() {}

    public static URI parse(String input) throws HandoutLinkException {
        Matcher match = URL.matcher(input == null ? "" : input.strip());
        if (!match.find()) throw invalid();
        String value = match.group().replaceFirst("[.,;，。]+$", "");
        if (value.endsWith(")") && !value.contains("(")) value = value.substring(0, value.length() - 1);
        if (match.find()) throw new HandoutLinkException(HandoutLinkException.Kind.INVALID, "请一次粘贴一个讲义链接。");
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException malformed) {
            throw invalid();
        }
        if (!safeAddress(uri)) throw invalid();
        if (FeishuLink.allowedHost(uri.getHost()) && uri.getPath().matches("(?i)^/(wiki|docs|docx)/.*")) {
            return FeishuLink.parse(value);
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        String path = uri.getRawPath();
        if (path.isEmpty()) path = "/";
        // Only non-secret public identifiers survive a refresh. Never persist signed download URLs.
        List<String> ids = new ArrayList<>();
        if (uri.getRawQuery() != null) {
            for (String pair : uri.getRawQuery().split("&")) {
                if (IDENTIFIER.matcher(pair).matches()) ids.add(pair);
                else if (!pair.isEmpty() && !pair.matches("(?i)(utm_\\w+|from|source|ref|share|spm|raw)=.*")) {
                    throw new HandoutLinkException(HandoutLinkException.Kind.INVALID,
                            "链接包含无法安全保存的参数。请使用公开页面的永久链接，或下载后从文件导入。");
                }
            }
        }
        if (host.equals("github.com") && path.matches("/[^/]+/[^/]+/blob/[^/]+/.+")) {
            host = "raw.githubusercontent.com";
            path = path.replaceFirst("/blob/", "/");
        }
        return URI.create("https://" + host + path + (ids.isEmpty() ? "" : "?" + String.join("&", ids)));
    }

    static boolean safeAddress(URI uri) {
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                || uri.getPort() != -1 && uri.getPort() != 443 || uri.toString().length() > 2048) return false;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        return host.matches("[a-z0-9-]+(\\.[a-z0-9-]+)*\\.[a-z]{2,63}")
                && !host.endsWith(".localhost") && !host.endsWith(".local") && !host.endsWith(".internal")
                && !host.endsWith(".home.arpa");
    }

    static boolean isSpace(URI uri) {
        return FeishuLink.allowedHost(uri.getHost()) && uri.getPath().startsWith("/wiki/space/");
    }

    private static HandoutLinkException invalid() {
        return new HandoutLinkException(HandoutLinkException.Kind.INVALID,
                "请粘贴公开的 HTTPS 网页或讲义文件链接，不支持内网、IP 地址、自定义端口或带账号的链接。");
    }
}
