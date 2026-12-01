package com.codementor.course;

import com.codementor.course.CourseData.Course;
import com.codementor.course.CourseTutor.Task;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CourseWorkflowTest {
    private static final String VIDEO = "BV12J41137hu";

    @Test
    void embeddedPlaybackPrefersCidAndUsesThePartForManualCourses() {
        assertEquals("https://player.bilibili.com/player.html?bvid=" + VIDEO + "&cid=71&t=35&autoplay=1&danmaku=0",
                BilibiliCourseSource.playerUrl(VIDEO, 3, 71, 35).toString());
        assertEquals("https://player.bilibili.com/player.html?bvid=" + VIDEO + "&p=3&t=0&autoplay=1&danmaku=0",
                BilibiliCourseSource.playerUrl(VIDEO, 3, 0, -1).toString());
        assertEquals("https://www.bilibili.com/video/" + VIDEO + "/?p=2&t=760",
                BilibiliCourseSource.watchUrl(VIDEO, 2, 760).toString());
        assertEquals("https://www.bilibili.com/video/" + VIDEO + "/?p=2", BilibiliCourseSource.watchUrl(VIDEO, 2, 0).toString());
        assertThrows(IllegalArgumentException.class, () -> BilibiliCourseSource.playerUrl(VIDEO + "&bvid=other", 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> BilibiliCourseSource.watchUrl(VIDEO, 0, 0));
    }

    @Test
    void tutorRequestsUseTheSharedLessonMaterialAndItsRecentConversation() {
        List<LessonContent.ExchangeView> turns = List.of(
                new LessonContent.ExchangeView("1", "旧问题", "旧回答", "项目 A", 1),
                new LessonContent.ExchangeView("2", "问 2", "答 2", "项目 A", 2),
                new LessonContent.ExchangeView("3", "问 3", "答 3", "项目 B", 3),
                new LessonContent.ExchangeView("4", "问 4", "答 4", "项目 B", 4),
                new LessonContent.ExchangeView("5", "问 5", "答 5", "项目 A", 5));
        var request = CourseTutor.request(Task.QUESTION, new CourseTutor.Material("数组", "用 for 循环", "[00:05] 下标",
                turns, ""), null, "为什么从 0 开始？");
        var data = JsonParser.parseString(request.data()).getAsJsonObject();
        assertEquals("用 for 循环", data.get("notes").getAsString());
        assertEquals(4, data.getAsJsonArray("recent_questions").size());
        assertFalse(request.data().contains("旧问题"));
        assertFalse(request.data().contains("项目 A"), "origins stay local");
        assertTrue(request.material().contains("[00:05] 下标"));
    }

    @Test
    void parsedCoursesCarryTheirPartsForTheSharedLibrary() throws Exception {
        Course course = twoParts();
        assertEquals(VIDEO, course.id);
        assertEquals(List.of(VIDEO + ":1", VIDEO + ":2"), course.lessons.stream().map(CourseData.Lesson::id).toList());
        assertEquals(12, course.lessons.get(1).cid);
    }

    @Test
    void readsCollectionEpisodesInOrderAndRetainsTheLinkedVideosParts() throws Exception {
        Course parsed = BilibiliCourseSource.parseVideo(JsonParser.parseString("""
                {"title":"数组","pages":[{"page":1,"cid":11,"part":"数组"},
                  {"page":2,"cid":12,"part":"练习"}],
                 "ugc_season":{"id":88,"title":"Java 基础","sections":[{"episodes":[
                   {"bvid":"BV1uJ411k7wy","title":"变量","cid":9},
                   {"bvid":"BV12J41137hu","title":"数组","cid":11},
                   {"bvid":"BV1aJ411k7wy","title":"对象","cid":15}]}]}}
                """).getAsJsonObject(), VIDEO);
        assertEquals("season:88", parsed.id);
        assertEquals("Java 基础", parsed.title);
        assertEquals(List.of("变量", "数组", "练习", "对象"),
                parsed.lessons.stream().map(lesson -> lesson.title).toList());
        assertEquals(12, parsed.lessons.get(2).cid);
    }

    @Test
    void subtitleImportPreservesSourceTimestamps() {
        var raw = JsonParser.parseString("""
                {"body":[{"from":65.8,"content":"从  0 开始"},{"from":74,"content":"   "},
                         {"from":81,"content":"检查数组长度"}]}
                """).getAsJsonObject();
        assertEquals("[01:05] 从 0 开始\n[01:21] 检查数组长度",
                BilibiliCourseSource.transcript(raw).replace("\r\n", "\n"));
    }

    @Test
    void onlyGroundedCodeContributesToTheReportedProgress() {
        var request = new CourseTutor.Request(Task.ASSESSMENT, "",
                "for (int i = 0; i < scores.length; i++) print(scores[i]);",
                "[01:05] 从 0 开始\n[01:21] 检查数组长度");
        var response = CourseTutor.parse(request, """
                {"goals":[
                  {"name":"从下标 0 开始","source_quote":"[01:05] 从 0 开始",
                   "code_quote":"int i = 0","status":"shown","explanation":"初始值正确"},
                  {"name":"停止条件","source_quote":"[01:21] 检查数组长度",
                   "code_quote":"i < scores.length - 1","status":"shown","explanation":"原地推测"},
                  {"name":"伪造课程要求","source_quote":"使用迭代器",
                   "code_quote":"int i = 0","status":"shown","explanation":"无依据"}],
                 "next_step":"试一个只有一项的数组","self_test":"改为倒着打印"}
                """);
        assertTrue(response.text().contains("1/2 项课内目标已体现"));
        assertTrue(response.text().contains("停止条件 · 证据不足"));
        assertFalse(response.text().contains("伪造课程要求"));
        assertFalse(response.text().contains("原地推测"));
        assertEquals("改为倒着打印", response.selfTest());
        assertThrows(IllegalArgumentException.class, () -> CourseTutor.parse(request,
                """
                {"goals":[{"name":"伪造课程要求","source_quote":"使用迭代器",
                  "code_quote":"int i = 0","status":"shown","explanation":"无依据"}],
                 "next_step":"练习","self_test":"自测"}
                """));
    }

    @Test
    void importsAllManualPartsFromOneLinkAndStartsAtTheLinkedPart() {
        Course course = BilibiliCourseSource.manualCourse("Java 入门",
                "https://www.bilibili.com/video/" + VIDEO + "/?p=4", 200);
        assertEquals(200, course.lessons.size());
        assertEquals(VIDEO + ":4", course.resumeLesson);
        assertEquals(200, course.lessons.get(199).part);
        assertThrows(IllegalArgumentException.class, () -> BilibiliCourseSource.manualCourse(
                "Java 入门", "https://www.bilibili.com.evil.example/video/" + VIDEO, 200));
    }

    @Test
    void shareTextIsReducedToTheLinkItContains() {
        String url = "https://www.bilibili.com/video/" + VIDEO + "/?p=2&vd_source=abc123";
        String link = BilibiliCourseSource.extractLink("【全网首发AI+JavaWeb开发入门，Tlias】" + url);
        assertEquals(url, link);
        assertEquals("www.bilibili.com", java.net.URI.create(link).getHost());
        assertEquals("https://b23.tv/abcDEF", BilibiliCourseSource.extractLink(
                "课程 https://b23.tv/abcDEF 复制此链接打开 App"));
        assertEquals("not a link", BilibiliCourseSource.extractLink("  not a link  "));
    }

    private static Course twoParts() throws Exception {
        return BilibiliCourseSource.parseVideo(JsonParser.parseString("""
                {"title":"Java 基础","pages":[{"page":1,"cid":11,"part":"数组"},
                   {"page":2,"cid":12,"part":"数组练习"}]}
                """).getAsJsonObject(), VIDEO);
    }
}

