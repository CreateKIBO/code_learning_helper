package com.codementor.player;

import com.codementor.course.CourseData;
import com.codementor.course.CourseIds;
import com.codementor.course.CourseLibraryCore;
import com.codementor.course.LocalCourseSource;
import com.codementor.course.LocalSubtitleParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalCourseAndMediaTest {

    @Test
    void scansNestedChaptersWithNaturalEpisodeOrderAndOptionalRecursion(@TempDir Path temp) throws Exception {
        Path courseDir = temp.resolve("JavaWeb精品课");
        Path day2 = courseDir.resolve("Day2-Servlet");
        Path day10 = courseDir.resolve("Day10-SpringBoot");
        Path hidden = courseDir.resolve(".git");
        Files.createDirectories(day2);
        Files.createDirectories(day10);
        Files.createDirectories(hidden);

        Files.writeString(courseDir.resolve("00-课程导学.mp4"), "fake0");
        Files.writeString(courseDir.resolve("readme.txt"), "ignored");
        Files.writeString(hidden.resolve("01-secret.mp4"), "ignored");
        Files.writeString(day2.resolve("P10 请求与响应.mp4"), "fake10");
        Files.writeString(day2.resolve("P2 生命周期.mp4"), "fake2");
        Files.writeString(day2.resolve("P2 生命周期.srt"), "1\n00:00:05,000 --> 00:00:08,000\nServlet 生命周期\n");
        Files.writeString(day2.resolve("P1 简介.mp4"), "fake1");
        Files.writeString(day10.resolve("第2讲 自动装配.mp4"), "fake12");
        Files.writeString(day10.resolve("第10讲 实战部署.mp4"), "fake20");

        LocalCourseSource.ScanResult nonRecursive = LocalCourseSource.scan(List.of(courseDir), false);
        assertEquals("JavaWeb精品课", nonRecursive.suggestedTitle());
        assertEquals(1, nonRecursive.lessons().size());
        assertEquals("00-课程导学", nonRecursive.lessons().get(0).title());

        LocalCourseSource.ScanResult recursive = LocalCourseSource.scan(List.of(courseDir), true);
        assertEquals(6, recursive.lessons().size());
        assertEquals(List.of(
                "00-课程导学",
                "Day2-Servlet / P1 简介",
                "Day2-Servlet / P2 生命周期",
                "Day2-Servlet / P10 请求与响应",
                "Day10-SpringBoot / 第2讲 自动装配",
                "Day10-SpringBoot / 第10讲 实战部署"),
                recursive.lessons().stream().map(LocalCourseSource.ScannedLesson::title).toList());
        assertNotNull(recursive.lessons().get(2).subtitlePath());
        assertNull(recursive.lessons().get(1).subtitlePath());
    }

    @Test
    void detectsChineseAndNumericEpisodesAndPreservesProgressOnRefresh(@TempDir Path temp) throws Exception {
        assertEquals(1, LocalCourseSource.detectEpisodeNumber("第一集 环境搭建"));
        assertEquals(12, LocalCourseSource.detectEpisodeNumber("第十二讲 事务控制"));
        assertEquals(3, LocalCourseSource.detectEpisodeNumber("EP03_MyBatis入门"));
        assertEquals(25, LocalCourseSource.detectEpisodeNumber("025-拦截器"));

        Path dir = temp.resolve("Spring课程");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("01-IOC.mp4"), "a");
        Files.writeString(dir.resolve("02-AOP.mp4"), "b");

        CourseLibraryCore library = new CourseLibraryCore(temp.resolve("store"), Runnable::run, Runnable::run,
                () -> 1_000L, err -> { throw new AssertionError(err); });
        library.load().get(5, TimeUnit.SECONDS);

        var scan1 = LocalCourseSource.scan(List.of(dir), true);
        CourseData.CourseView first = library.importCourse(LocalCourseSource.buildCourse(
                scan1.suggestedTitle(), scan1.sourceRoot(), true, scan1.lessons()));
        assertTrue(first.isLocal());
        assertEquals(2, first.lessons().size());
        String firstLessonId = first.lessons().get(0).id();
        library.recordResume(first.id(), firstLessonId, 185);
        library.setWatched(first.id(), firstLessonId, true);
        library.updateNotes(first.id(), firstLessonId, "[03:05] IOC 容器要点").get(5, TimeUnit.SECONDS);

        Files.writeString(dir.resolve("03-MVC.mp4"), "c");
        var scan2 = LocalCourseSource.scan(List.of(dir), true);
        CourseData.CourseView refreshed = library.importCourse(LocalCourseSource.buildCourse(
                scan2.suggestedTitle(), scan2.sourceRoot(), true, scan2.lessons()));
        assertEquals(first.id(), refreshed.id(), "refreshing same folder keeps the same course ID");
        assertEquals(3, refreshed.lessons().size());
        assertEquals(185, refreshed.lesson(firstLessonId).seconds());
        assertTrue(refreshed.lesson(firstLessonId).watched());
        assertEquals("[03:05] IOC 容器要点", library.content(refreshed.id(), firstLessonId).get(5, TimeUnit.SECONDS).notes());
    }

    @Test
    void refreshKeepsAnExplicitlyChosenSubtitleAndOnlyImportsNewOnes(@TempDir Path temp) throws Exception {
        Path dir = temp.resolve("JavaWeb");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("01-Servlet.mp4"), "a");
        Files.writeString(dir.resolve("01-Servlet.srt"), "1\n00:00:01,000 --> 00:00:02,000\n自动字幕\n");
        Files.writeString(dir.resolve("02-Filter.mp4"), "b");
        Path chosen = Files.writeString(temp.resolve("01-修正版.srt"), "1\n00:00:01,000 --> 00:00:02,000\n修正字幕\n");

        CourseLibraryCore library = new CourseLibraryCore(temp.resolve("store"), Runnable::run, Runnable::run,
                () -> 1_000L, err -> { throw new AssertionError(err); });
        library.load().get(5, TimeUnit.SECONDS);
        var scan1 = LocalCourseSource.scan(List.of(dir), true);
        CourseData.CourseView first = library.importCourse(LocalCourseSource.buildCourse(
                scan1.suggestedTitle(), scan1.sourceRoot(), true, scan1.lessons()));
        String servlet = first.lessons().get(0).id();
        String filter = first.lessons().get(1).id();
        assertTrue(first.lesson(servlet).subtitlePath().endsWith("01-Servlet.srt"));
        assertEquals("", first.lesson(filter).subtitlePath());

        // The learner picks a corrected subtitle for lesson 1; later a subtitle appears for lesson 2.
        library.setSubtitlePath(first.id(), servlet, chosen.toString());
        Files.writeString(dir.resolve("02-Filter.srt"), "1\n00:00:03,000 --> 00:00:04,000\n过滤器\n");
        Files.writeString(dir.resolve("03-Listener.mp4"), "c");
        Files.writeString(dir.resolve("03-Listener.vtt"), "WEBVTT\n\n00:05.000 --> 00:06.000\n监听器\n");
        CourseData.CourseView before = library.course(first.id());
        var scan2 = LocalCourseSource.scan(List.of(dir), true);
        CourseData.CourseView refreshed = library.importCourse(LocalCourseSource.buildCourse(
                scan2.suggestedTitle(), scan2.sourceRoot(), true, scan2.lessons()));

        assertEquals(chosen.toString(), refreshed.lesson(servlet).subtitlePath(), "the chosen subtitle survives a rescan");
        assertTrue(refreshed.lesson(filter).subtitlePath().endsWith("02-Filter.srt"), "a missing subtitle is filled in");
        List<String> toImport = LocalCourseSource.subtitlesToImportOnRefresh(before, scan2.lessons()).stream()
                .map(LocalCourseSource.ScannedLesson::fileName).toList();
        assertEquals(List.of("02-Filter.mp4", "03-Listener.mp4"), toImport,
                "only lessons that had no subtitle (or are new) get the sibling transcript");
        assertEquals(3, LocalCourseSource.subtitlesToImportOnRefresh(null, scan2.lessons()).size());
    }

    @Test
    void parsesUtf8BomGb18030SrtAndWebVttSubtitles(@TempDir Path temp) throws Exception {
        Path gbkSrt = temp.resolve("demo.srt");
        String srt = "1\r\n00:01:05,500 --> 00:01:09,000\r\n<i>第一行</i>\r\n中文说明\r\n\r\n"
                + "2\r\n01:02:03,200 --> 01:02:06,000\r\n第二句字幕\r\n";
        Files.write(gbkSrt, srt.getBytes(Charset.forName("GB18030")));

        String transcript = LocalSubtitleParser.toTranscript(gbkSrt);
        assertEquals("[01:05] 第一行 中文说明\n[62:03] 第二句字幕", transcript);
        String vtt = LocalSubtitleParser.toWebVtt(gbkSrt);
        assertTrue(vtt.startsWith("WEBVTT\n\n"));
        assertTrue(vtt.contains("00:01:05.500 --> 00:01:09.000"));
        assertTrue(vtt.contains("01:02:03.200 --> 01:02:06.000"));
        assertFalse(vtt.contains("<i>"));

        String rawVtt = "WEBVTT\n\nNOTE ignored comment\n\n00:12.000 --> 00:15.500\nHello VTT\n";
        assertEquals("[00:12] Hello VTT", LocalSubtitleParser.toTranscript(rawVtt));
    }

    @Test
    void preparingChecksFilesWhileRegisteringOnlyRecordsAToken(@TempDir Path temp) throws Exception {
        Path video = Files.write(temp.resolve("lesson.mp4"), new byte[]{1, 2, 3});
        LocalMediaServer server = new LocalMediaServer();
        String bridge = "__codementor_PrepareTest01";
        try {
            assertThrows(java.io.IOException.class, () -> server.prepare(temp.resolve("missing.mp4"), null));
            LocalMediaServer.Prepared prepared = server.prepare(video, temp.resolve("missing.srt"));
            assertEquals(video.toAbsolutePath().normalize(), prepared.videoFile());
            assertNull(prepared.subtitleFile(), "a missing subtitle is dropped while preparing");

            // The file disappearing after preparation does not make registration touch the disk.
            Files.delete(video);
            URI first = server.register(prepared, bridge, 1, CourseIds.localVideoId("lesson"), 1, 0);
            URI second = server.register(prepared, bridge, 2, CourseIds.localVideoId("lesson"), 1, 0);
            assertNotEquals(first, second, "each registration gets its own token");
            assertTrue(server.isOwnPlayerUrl(first.toASCIIString()));
            assertThrows(IllegalArgumentException.class,
                    () -> server.register(prepared, "x'];alert(1)//", 1, CourseIds.localVideoId("lesson"), 1, 0));
            assertThrows(IllegalArgumentException.class,
                    () -> server.register(prepared, bridge, 1, "local:x'];alert(1)//", 1, 0),
                    "a tampered catalog cannot inject script into the local player page");
        } finally {
            server.dispose();
        }
        LocalMediaServer.Prepared stale = new LocalMediaServer.Prepared(video, null);
        assertThrows(java.io.IOException.class, () -> server.register(stale, bridge, 3, CourseIds.localVideoId("lesson"), 1, 0),
                "a disposed server refuses new registrations");
    }

    @Test
    void missingOrUnreadableVideosAreReportedDistinctlyFromUnsupportedFormats(@TempDir Path temp) throws Exception {
        Path video = Files.write(temp.resolve("01.mp4"), new byte[]{1, 2, 3, 4});
        LocalMediaServer server = new LocalMediaServer();
        try {
            URI player = server.register(video, null, "__codementor_ProblemTest01", 4, CourseIds.localVideoId("01"), 1, 0);
            URI videoUri = URI.create(player.toASCIIString().replace("/player/", "/video/"));
            HttpClient client = HttpClient.newHttpClient();
            String html = client.send(HttpRequest.newBuilder(player).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)).body();
            assertTrue(html.contains("method: 'HEAD'"), "the page asks the server why playback failed");
            assertTrue(html.contains("r.status === 404 ? 'missing' : r.status === 403 ? 'unreadable' : 'unsupported'"));
            assertTrue(html.contains("找不到这个视频文件"));
            assertEquals(206, client.send(HttpRequest.newBuilder(videoUri).header("Range", "bytes=0-1").GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray()).statusCode());

            if (video.toFile().setReadable(false) && !Files.isReadable(video)) {
                assertEquals(403, client.send(HttpRequest.newBuilder(videoUri).GET().build(),
                        HttpResponse.BodyHandlers.discarding()).statusCode(), "no read permission");
                assertTrue(video.toFile().setReadable(true));
            }

            Files.delete(video);
            assertEquals(404, client.send(HttpRequest.newBuilder(videoUri).GET().build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode(), "moved or deleted while playing");
            assertEquals(404, client.send(HttpRequest.newBuilder(videoUri).method("HEAD", HttpRequest.BodyPublishers.noBody())
                    .build(), HttpResponse.BodyHandlers.discarding()).statusCode());
        } finally {
            server.dispose();
        }
    }

    @Test
    void localMediaServerStreamsRangesSubtitlesAndBlocksUnauthorizedUrls(@TempDir Path temp) throws Exception {
        Path video = temp.resolve("01-test.mp4");
        byte[] payload = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ".getBytes(StandardCharsets.US_ASCII);
        Files.write(video, payload);
        Path sub = temp.resolve("01-test.srt");
        Files.writeString(sub, "1\n00:00:02,000 --> 00:00:04,000\n测试字幕\n");

        LocalMediaServer server = new LocalMediaServer();
        String bridge = "__codementor_LocalTest12345";
        String videoId = CourseIds.localVideoId("01-test.mp4");
        try {
            URI playerUri = server.register(video, sub, bridge, 3, videoId, 1, 42);
            assertTrue(server.isOwnPlayerUrl(playerUri.toASCIIString()));
            assertTrue(PlayerNavigationPolicy.isLocalPlayerUrl(playerUri.toASCIIString(), playerUri));
            assertFalse(PlayerNavigationPolicy.isLocalPlayerUrl("http://127.0.0.1:" + playerUri.getPort() + "/wrong/player/x", playerUri));
            assertFalse(PlayerNavigationPolicy.isLocalPlayerUrl("https://evil.test/player", playerUri));
            assertTrue(PlayerNavigationPolicy.isVideo(videoId));

            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> html = client.send(HttpRequest.newBuilder(playerUri).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, html.statusCode());
            assertTrue(html.body().contains("<video id=\"cm-video\""));
            assertTrue(html.body().contains("startSec = 42"));
            assertTrue(html.body().contains("<track kind=\"subtitles\""));

            URI videoUri = URI.create(playerUri.toASCIIString().replace("/player/", "/video/"));
            HttpResponse<byte[]> range = client.send(HttpRequest.newBuilder(videoUri)
                    .header("Range", "bytes=4-9").GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(206, range.statusCode());
            assertEquals("bytes 4-9/" + payload.length, range.headers().firstValue("Content-Range").orElse(""));
            assertEquals("456789", new String(range.body(), StandardCharsets.US_ASCII));

            HttpResponse<byte[]> invalidRange = client.send(HttpRequest.newBuilder(videoUri)
                    .header("Range", "bytes=999-1000").GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(416, invalidRange.statusCode());

            URI subUri = URI.create(playerUri.toASCIIString().replace("/player/", "/subtitle/"));
            HttpResponse<String> vtt = client.send(HttpRequest.newBuilder(subUri).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, vtt.statusCode());
            assertTrue(vtt.body().contains("WEBVTT"));
            assertTrue(vtt.body().contains("测试字幕"));

            URI badToken = URI.create(playerUri.toASCIIString().substring(0, playerUri.toASCIIString().lastIndexOf('/') + 1) + "unknown");
            HttpResponse<Void> missing = client.send(HttpRequest.newBuilder(badToken).GET().build(),
                    HttpResponse.BodyHandlers.discarding());
            assertEquals(404, missing.statusCode());

            // Verify PlaybackTracker accepts local video IDs and saves on pause.
            PlaybackTracker tracker = new PlaybackTracker();
            long gen = tracker.begin(new PlaybackTracker.Target("local:c1", CourseIds.lessonId(videoId, 1),
                    videoId, 1, PlaybackTracker.Mode.RESUME, 0), 0);
            assertEquals(PlaybackTracker.Outcome.ACCEPTED, tracker.accept(gen, "playing", 20, videoId, 1, 1_000).outcome());
            var saved = tracker.accept(gen, "paused", 25, videoId, 1, 2_000).persist();
            assertNotNull(saved);
            assertEquals(25, saved.seconds());
        } finally {
            server.dispose();
        }
    }
}
