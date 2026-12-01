package com.codementor.course;

import com.codementor.course.CourseLibrary.Course;
import com.codementor.course.CourseLibrary.Lesson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Imports public Bilibili metadata and any subtitle track available without account credentials. */
public final class BilibiliCourseSource {
    private static final String API = "https://api.bilibili.com";
    private static final String WATCH = "https://www.bilibili.com";
    private static final Pattern VIDEO = Pattern.compile("BV[a-zA-Z0-9]{10}");
    private static final Pattern WATCH_PATH = Pattern.compile("/video/(BV[a-zA-Z0-9]{10})/?");
    private static final Pattern COLLECTION = Pattern.compile("/(\\d+)/lists/(\\d+)/?");
    private static final Pattern LINK = Pattern.compile("https?://[A-Za-z0-9\\-._~:/?#\\[\\]@!$&'()*+,;=%]+");
    private static final int MAX_RESPONSE = 4 * 1024 * 1024;
    private static final int MAX_LESSONS = 1_000;
    public static final int MAX_MATERIAL_CHARS = 60_000;

    public Course load(String link) throws IOException {
        try {
            URI url = resolveLink(link);
            var collection = COLLECTION.matcher(url.getPath());
            if ("space.bilibili.com".equalsIgnoreCase(url.getHost()) && collection.matches()) {
                if ("series".equals(parameter(url, "type"))) {
                    throw new IOException("请打开系列中的任一视频，或使用 B 站合集链接。");
                }
                return collection(collection.group(1), collection.group(2));
            }
            String path = url.getPath();
            var matcher = WATCH_PATH.matcher(path);
            if (!matcher.matches()) throw new IOException("请输入 B 站 BV 视频、分 P 或合集链接。");
            String video = matcher.group(1);
            Course course;
            try {
                course = parseVideo(data("/x/web-interface/view?bvid=" + video), video);
            } catch (IOException unavailable) {
                // The metadata endpoint and part directory can be available independently.
                JsonArray pages = listData("/x/player/pagelist?bvid=" + video);
                if (pages.isEmpty()) throw unavailable;
                JsonObject basic = new JsonObject();
                String firstTitle = string(pages.get(0).getAsJsonObject(), "part");
                basic.addProperty("title", firstTitle.isBlank() ? video : firstTitle);
                basic.add("pages", pages);
                course = parseVideo(basic, video);
            }
            int part = positiveInt(parameter(url, "p"), 1);
            String requested = video + ":" + part;
            if (course.lessons.stream().anyMatch(lesson -> lesson.id().equals(requested))) {
                course.activeLesson = requested;
            }
            return course;
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new IOException("B 站链接或课程数据格式无法识别。", e);
        }
    }

    public static Course manualCourse(String title, String links, int partCount) {
        if (title.isBlank() || title.length() > 150) {
            throw new IllegalArgumentException("请输入 1 至 150 字的课程名称。");
        }
        List<String> entries = links.lines().map(String::strip).filter(line -> !line.isBlank()).toList();
        if (entries.isEmpty() || entries.size() > MAX_LESSONS || partCount < 0 || partCount > MAX_LESSONS
                || partCount > 0 && entries.size() != 1) {
            throw new IllegalArgumentException("请输入课节链接。展开分 P 时只填写一条视频链接。");
        }
        Course course = new Course();
        course.title = title.strip();
        Map<String, Lesson> lessons = new LinkedHashMap<>();
        for (String link : entries) {
            URI uri = URI.create(link);
            var matcher = WATCH_PATH.matcher(uri.getPath() == null ? "" : uri.getPath());
            if (!safeHttps(uri) || !isWatchHost(uri.getHost()) || !matcher.matches()) {
                throw new IllegalArgumentException("手动导入请使用浏览器地址栏中的 B 站 BV 视频链接。");
            }
            String video = matcher.group(1);
            int selected = positiveInt(parameter(uri, "p"), 1);
            if (partCount > 0) {
                if (selected > partCount) throw new IllegalArgumentException("分 P 总数小于链接中的分 P 编号。");
                for (int part = 1; part <= partCount; part++) {
                    Lesson lesson = new Lesson(video, 0, part, "P" + part);
                    lessons.put(lesson.id(), lesson);
                }
                course.activeLesson = video + ":" + selected;
            } else {
                Lesson lesson = new Lesson(video, 0, selected, "课节 " + (lessons.size() + 1));
                lessons.putIfAbsent(lesson.id(), lesson);
            }
        }
        course.lessons.addAll(lessons.values());
        long videos = course.lessons.stream().map(lesson -> lesson.video).distinct().count();
        String firstVideo = course.lessons.get(0).video;
        course.id = videos == 1 ? firstVideo : "manual:" + firstVideo + ":" + course.title;
        return course;
    }

    static Course parseVideo(JsonObject data, String video) throws IOException {
        Course course = new Course();
        course.id = video;
        course.title = string(data, "title");
        if (course.title.isBlank()) throw new IOException("B 站没有返回课程标题。");
        JsonObject season = object(data, "ugc_season");
        long seasonId = number(season, "id");
        if (seasonId > 0) {
            Map<String, Lesson> episodes = new LinkedHashMap<>();
            for (JsonElement section : array(season, "sections")) {
                for (JsonElement item : array(section.getAsJsonObject(), "episodes")) {
                    JsonObject episode = item.getAsJsonObject();
                    String episodeVideo = string(episode, "bvid");
                    if (!VIDEO.matcher(episodeVideo).matches()) continue;
                    JsonObject page = object(episode, "page");
                    int part = (int) Math.max(1, number(page, "page"));
                    long cid = number(episode, "cid");
                    if (cid == 0) cid = number(page, "cid");
                    Lesson lesson = new Lesson(episodeVideo, cid, part, string(episode, "title"));
                    episodes.putIfAbsent(lesson.id(), lesson);
                    if (episodes.size() >= MAX_LESSONS) break;
                }
                if (episodes.size() >= MAX_LESSONS) break;
            }
            if (!episodes.isEmpty()) {
                course.id = "season:" + seasonId;
                if (!string(season, "title").isBlank()) course.title = string(season, "title");
                course.lessons.addAll(episodes.values());
                // The linked video can itself have multiple parts.
                var ownParts = videoParts(data, video, string(data, "title"));
                for (Lesson part : ownParts) {
                    if (!episodes.containsKey(part.id()) && course.lessons.size() < MAX_LESSONS) {
                        int index = 0;
                        while (index < course.lessons.size()
                                && !course.lessons.get(index).video.equals(video)) index++;
                        while (index < course.lessons.size()
                                && course.lessons.get(index).video.equals(video)
                                && course.lessons.get(index).part < part.part) index++;
                        course.lessons.add(index, part);
                    }
                }
                return course;
            }
        }
        course.lessons.addAll(videoParts(data, video, course.title));
        return course;
    }

    private static List<Lesson> videoParts(JsonObject data, String video, String title) {
        List<Lesson> parts = new ArrayList<>();
        for (JsonElement entry : array(data, "pages")) {
            JsonObject page = entry.getAsJsonObject();
            parts.add(new Lesson(video, number(page, "cid"),
                    (int) Math.max(1, number(page, "page")), string(page, "part")));
            if (parts.size() == MAX_LESSONS) break;
        }
        if (parts.isEmpty()) parts.add(new Lesson(video, number(data, "cid"), 1, title));
        return parts;
    }

    private Course collection(String owner, String id) throws IOException {
        Course result = new Course();
        result.id = "season:" + id;
        Map<String, Lesson> lessons = new LinkedHashMap<>();
        for (int page = 1; page <= 34 && lessons.size() < MAX_LESSONS; page++) {
            JsonObject data = data("/x/polymer/web-space/seasons_archives_list?mid=" + owner
                    + "&season_id=" + id + "&sort_reverse=false&page_size=30&page_num=" + page);
            if (page == 1) result.title = string(object(data, "meta"), "name");
            JsonArray archives = array(data, "archives");
            int previousSize = lessons.size();
            for (JsonElement item : archives) {
                JsonObject archive = item.getAsJsonObject();
                String video = string(archive, "bvid");
                if (VIDEO.matcher(video).matches()) {
                    Lesson lesson = new Lesson(video, 0, 1, string(archive, "title"));
                    lessons.putIfAbsent(lesson.id(), lesson);
                }
                if (lessons.size() == MAX_LESSONS) break;
            }
            long total = number(object(data, "page"), "total");
            if (archives.isEmpty() || lessons.size() == previousSize
                    || total > 0 && page * 30L >= total || total == 0 && archives.size() < 30) break;
        }
        if (lessons.isEmpty()) throw new IOException("这个合集没有返回可读取的课节。");
        result.lessons.addAll(lessons.values());
        if (result.title.isBlank()) result.title = "B 站合集 " + id;
        return result;
    }

    public long resolveCid(String video, int part, long cid) throws IOException {
        if (video == null || !VIDEO.matcher(video).matches() || part < 1) throw new IOException("课节视频标识无效。");
        if (cid <= 0) {
            JsonObject details = new JsonObject();
            details.add("pages", listData("/x/player/pagelist?bvid=" + video));
            cid = videoParts(details, video, "").stream().filter(entry -> entry.part == part)
                    .findFirst().map(entry -> entry.cid).orElse(0L);
        }
        if (cid <= 0) throw new IOException("无法定位这集的视频分 P。");
        return cid;
    }

    public String subtitles(String video, int part, long cid) throws IOException {
        cid = resolveCid(video, part, cid);
        JsonObject player = data("/x/player/v2?bvid=" + video + "&cid=" + cid);
        JsonArray tracks = array(object(player, "subtitle"), "subtitles");
        String selected = "";
        for (JsonElement entry : tracks) {
            JsonObject track = entry.getAsJsonObject();
            String candidate = string(track, "subtitle_url");
            if (candidate.isBlank()) continue;
            if (selected.isEmpty()) selected = candidate;
            if (string(track, "lan").toLowerCase(Locale.ROOT).contains("zh")) {
                selected = candidate;
                break;
            }
        }
        if (selected.isBlank()) throw new IOException("B 站未返回可公开读取的字幕，可以粘贴讲义或笔记。");
        URI subtitleUrl = URI.create(selected.startsWith("//") ? "https:" + selected : selected);
        if (!safeHttps(subtitleUrl) || !("aisubtitle.hdslb.com".equalsIgnoreCase(subtitleUrl.getHost())
                || subtitleUrl.getHost().matches("(?i)i[0-9]+\\.hdslb\\.com"))) {
            throw new IOException("B 站字幕地址不受支持。");
        }
        String transcript = transcript(readJson(subtitleUrl));
        if (transcript.isBlank()) throw new IOException("该字幕轨道没有可用内容。");
        return transcript;
    }

    static String transcript(JsonObject json) {
        StringBuilder result = new StringBuilder();
        for (JsonElement entry : array(json, "body")) {
            JsonObject cue = entry.getAsJsonObject();
            String caption = string(cue, "content").replaceAll("\\s+", " ").strip();
            if (caption.isBlank()) continue;
            int seconds = (int) Math.max(0, number(cue, "from"));
            String line = String.format(Locale.ROOT, "[%02d:%02d] %s%n",
                    seconds / 60, seconds % 60, caption);
            if (result.length() + line.length() > MAX_MATERIAL_CHARS - 24) {
                result.append("（字幕过长，后续片段已省略）");
                break;
            }
            result.append(line);
        }
        return result.toString().strip();
    }

    public static URI watchUrl(Lesson lesson, int seconds) {
        validateVideo(lesson);
        return URI.create(WATCH + "/video/" + lesson.video + "/?p=" + lesson.part
                + (seconds > 0 ? "&t=" + seconds : ""));
    }

    public static URI playerUrl(Lesson lesson, int seconds) {
        validateVideo(lesson);
        String part = lesson.cid > 0 ? "&cid=" + lesson.cid : "&p=" + lesson.part;
        return URI.create("https://player.bilibili.com/player.html?bvid=" + lesson.video + part
                + "&t=" + Math.max(0, seconds) + "&autoplay=1&danmaku=0");
    }

    private static void validateVideo(Lesson lesson) {
        if (lesson.video == null || !VIDEO.matcher(lesson.video).matches() || lesson.part < 1) {
            throw new IllegalArgumentException("课节视频标识无效。");
        }
    }

    private static URI resolveLink(String input) throws IOException {
        URI url = URI.create(extractLink(input));
        for (int i = 0; i < 4; i++) {
            if (!safeHttps(url)) throw new IOException("请输入 https 开头的 B 站链接。");
            String host = url.getHost().toLowerCase(Locale.ROOT);
            if (isWatchHost(host) || host.equals("space.bilibili.com")) return url;
            if (!host.equals("b23.tv")) throw new IOException("仅支持 B 站视频或合集链接。");
            HttpURLConnection connection = connection(url);
            try {
                int status = connection.getResponseCode();
                String location = connection.getHeaderField("Location");
                if (status < 300 || status >= 400 || location == null) break;
                url = url.resolve(location);
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("B 站短链接无法展开，请使用浏览器地址栏中的视频链接。");
    }

    /** Bilibili's share command copies "【title】https://…"; only the link itself is a URI. */
    static String extractLink(String input) {
        var matcher = LINK.matcher(input);
        return matcher.find() ? matcher.group() : input.strip();
    }

    private static boolean isWatchHost(String host) {
        return "www.bilibili.com".equalsIgnoreCase(host) || "bilibili.com".equalsIgnoreCase(host)
                || "m.bilibili.com".equalsIgnoreCase(host);
    }

    private static boolean safeHttps(URI uri) {
        return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                && uri.getUserInfo() == null && (uri.getPort() == -1 || uri.getPort() == 443);
    }

    private static HttpURLConnection connection(URI uri) throws IOException {
        var connection = (HttpURLConnection) uri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(8_000);
        connection.setReadTimeout(12_000);
        connection.setRequestProperty("Referer", WATCH + "/");
        connection.setRequestProperty("User-Agent", "Mozilla/5.0 CodeMentor");
        return connection;
    }

    private static JsonObject data(String path) throws IOException {
        return object(apiResponse(path), "data");
    }

    private static JsonArray listData(String path) throws IOException {
        return array(apiResponse(path), "data");
    }

    private static JsonObject apiResponse(String path) throws IOException {
        JsonObject result = readJson(URI.create(API + path));
        if (!result.has("code") || number(result, "code") != 0) {
            throw new IOException("B 站暂时未返回所需数据（代码 " + number(result, "code") + "）。");
        }
        return result;
    }

    private static JsonObject readJson(URI uri) throws IOException {
        HttpURLConnection connection = connection(uri);
        try {
            int status = connection.getResponseCode();
            if (status != 200) throw new IOException("B 站请求失败（HTTP " + status + "）。");
            try (var stream = connection.getInputStream()) {
                byte[] bytes = stream.readNBytes(MAX_RESPONSE + 1);
                if (bytes.length > MAX_RESPONSE) throw new IOException("B 站返回内容超过大小限制。");
                return JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            }
        } catch (IllegalStateException | com.google.gson.JsonParseException e) {
            throw new IOException("B 站返回了无法读取的数据。", e);
        } finally {
            connection.disconnect();
        }
    }

    private static JsonObject object(JsonObject parent, String name) {
        JsonElement value = parent.get(name);
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : new JsonObject();
    }

    private static JsonArray array(JsonObject parent, String name) {
        JsonElement value = parent.get(name);
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : new JsonArray();
    }

    private static String string(JsonObject parent, String name) {
        JsonElement value = parent.get(name);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }

    private static long number(JsonObject parent, String name) {
        JsonElement value = parent.get(name);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()
                ? value.getAsLong() : 0;
    }

    private static String parameter(URI url, String name) {
        if (url.getRawQuery() == null) return "";
        for (String piece : url.getRawQuery().split("&")) {
            if (piece.startsWith(name + "=")) return piece.substring(name.length() + 1);
        }
        return "";
    }

    private static int positiveInt(String value, int fallback) {
        try {
            return Math.max(1, Integer.parseInt(value));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}

