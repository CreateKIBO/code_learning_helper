package com.codementor.course.handout;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A Feishu / Lark document link: found in pasted share text, checked against the allowed hosts and document
 * types, and reduced to its canonical public form (https, no account, no query or fragment). The canonical form
 * is the only part that is stored.
 */
public final class FeishuLink {
    public static final List<String> HOST_SUFFIXES = List.of("feishu.cn", "larksuite.com", "larkoffice.com");
    private static final List<String> DOCUMENT_PATHS = List.of("docx", "docs", "wiki");
    private static final List<String> OTHER_PATHS = List.of("sheets", "sheet", "base", "bitable", "mindnotes",
            "mindnote", "file", "slides", "minutes", "drive", "board");
    private static final Pattern URL = Pattern.compile("https?://[^\\s\"'<>（）()【】，。、]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{6,128}");

    private FeishuLink() {}

    /** The canonical document URL in {@code text} (a bare link or share text around one). */
    public static URI parse(String text) throws HandoutLinkException {
        if (text == null) throw new HandoutLinkException(HandoutLinkException.Kind.INVALID);
        Matcher matcher = URL.matcher(text.strip());
        if (!matcher.find()) throw new HandoutLinkException(HandoutLinkException.Kind.INVALID);
        URI uri;
        try {
            uri = new URI(matcher.group());
        } catch (URISyntaxException bad) {
            throw new HandoutLinkException(HandoutLinkException.Kind.INVALID);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw new HandoutLinkException(HandoutLinkException.Kind.INVALID, "只支持 https 开头的飞书链接。");
        }
        if (!allowedHost(uri.getHost()) || uri.getRawUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443)) {
            throw new HandoutLinkException(HandoutLinkException.Kind.NOT_ALLOWED);
        }
        String path = uri.getPath() == null ? "" : uri.getPath();
        String[] parts = path.replaceAll("^/+", "").split("/");
        String type = parts.length > 0 ? parts[0].toLowerCase(Locale.ROOT) : "";
        if (OTHER_PATHS.contains(type)) throw new HandoutLinkException(HandoutLinkException.Kind.UNSUPPORTED_TYPE);
        if (type.equals("wiki") && parts.length == 3 && parts[1].equals("space") && parts[2].matches("[0-9]{1,32}")) {
            return canonical(uri.getHost(), "/wiki/space/" + parts[2]);
        }
        if (!DOCUMENT_PATHS.contains(type) || parts.length != 2 || !TOKEN.matcher(parts[1]).matches()) {
            throw new HandoutLinkException(HandoutLinkException.Kind.INVALID);
        }
        return canonical(uri.getHost(), "/" + type + "/" + parts[1]);
    }

    private static URI canonical(String host, String path) throws HandoutLinkException {
        try {
            return new URI("https", null, host.toLowerCase(Locale.ROOT), -1, path, null, null);
        } catch (URISyntaxException bad) {
            throw new HandoutLinkException(HandoutLinkException.Kind.INVALID);
        }
    }

    /** {@code feishu.cn}, {@code larksuite.com}, {@code larkoffice.com} and their subdomains. */
    public static boolean allowedHost(String host) {
        if (host == null || host.isBlank()) return false;
        String lower = host.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".")) lower = lower.substring(0, lower.length() - 1);
        for (String suffix : HOST_SUFFIXES) {
            if (lower.equals(suffix) || lower.endsWith("." + suffix)) return true;
        }
        return false;
    }

    /** A redirect to a sign-in page rather than to the document. */
    static boolean isLoginRedirect(URI target) {
        String host = target.getHost() == null ? "" : target.getHost().toLowerCase(Locale.ROOT);
        String path = target.getPath() == null ? "" : target.getPath().toLowerCase(Locale.ROOT);
        return host.startsWith("accounts.") || host.startsWith("passport.") || host.startsWith("login.")
                || path.contains("/login") || path.contains("/signin") || path.contains("/accounts/page");
    }
}
