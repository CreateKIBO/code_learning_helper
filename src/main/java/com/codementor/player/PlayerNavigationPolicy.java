package com.codementor.player;

import com.codementor.course.CourseIds;

import java.net.URI;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Top-level navigation rules for the player page and its login popups. */
public final class PlayerNavigationPolicy {
    public enum Decision { ALLOW, DENY, RETURN_TO_COURSE }

    public record WatchPage(String video, int part) {}

    private static final Pattern WATCH = Pattern.compile("/video/(BV[a-zA-Z0-9]{10})/?");
    private static final Set<String> SITE = Set.of("www.bilibili.com", "bilibili.com", "m.bilibili.com");
    private static final Set<String> LOGIN = Set.of("passport.bilibili.com", "account.bilibili.com");

    private PlayerNavigationPolicy() {}

    /** Main player frame: only the intended video, the Bilibili login pages, or a return to the course. */
    public static Decision mainFrame(String intendedVideo, String location) {
        if ("about:blank".equals(location)) return Decision.ALLOW;
        URI uri = https(location);
        if (uri == null) return Decision.DENY;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (LOGIN.contains(host)) return Decision.ALLOW;
        if (!SITE.contains(host)) return Decision.DENY;
        WatchPage page = watchPage(location);
        if (page == null) return Decision.RETURN_TO_COURSE;
        return page.video().equals(intendedVideo) ? Decision.ALLOW : Decision.DENY;
    }

    /** Login popup: Bilibili's own login hosts; reaching the main site means the flow is finished. */
    public static Decision popup(String location) {
        if ("about:blank".equals(location)) return Decision.ALLOW;
        URI uri = https(location);
        if (uri == null) return Decision.DENY;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (LOGIN.contains(host)) return Decision.ALLOW;
        return SITE.contains(host) ? Decision.RETURN_TO_COURSE : Decision.DENY;
    }

    /** Video and part of a Bilibili watch URL, or {@code null}. */
    public static WatchPage watchPage(String location) {
        URI uri = https(location);
        if (uri == null || !SITE.contains(uri.getHost().toLowerCase(Locale.ROOT))) return null;
        Matcher matcher = WATCH.matcher(uri.getPath() == null ? "" : uri.getPath());
        if (!matcher.matches()) return null;
        int part = 1;
        String query = uri.getRawQuery();
        if (query != null) {
            for (String piece : query.split("&")) {
                if (piece.startsWith("p=")) {
                    try {
                        part = Math.max(1, Math.min(9_999, Integer.parseInt(piece.substring(2))));
                    } catch (NumberFormatException ignored) {
                        part = 1;
                    }
                }
            }
        }
        return new WatchPage(matcher.group(1), part);
    }

    private static URI https(String location) {
        try {
            URI uri = URI.create(location);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                    || uri.getPort() != -1 && uri.getPort() != 443) return null;
            return uri;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    public static boolean isVideo(String video) {
        return video != null && CourseIds.VIDEO.matcher(video).matches();
    }
}
