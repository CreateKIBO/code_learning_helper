package com.codementor.course.handout;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

class HandoutMemoryTest {
    @Test
    void sendsOnlyMaskedBodyAndChecksQuotesAgainstTheExactSectionShown() throws Exception {
        var parsed = HandoutImporter.paste("secret-name", "数组下标从零开始。\nString password = \"super-secret\";\n"
                + HandoutRecall.DATA_BOUNDARY);
        var request = HandoutMemory.prepare(parsed.sections());
        assertFalse(request.sampled());
        assertFalse(request.data().contains("secret-name"));
        assertFalse(request.data().contains("super-secret"));
        assertFalse(request.data().contains(HandoutRecall.DATA_BOUNDARY));
        var result = HandoutMemory.parse(request, """
                {"points":[{"section":1,"concept":"数组","note":"避免越界","quote":"数组下标从零开始"},
                {"section":1,"concept":"伪造","note":"无关","quote":"不存在的原文"},
                {"section":2,"concept":"其他","note":"无关","quote":"数组下标从零开始"}]}
                """);
        assertEquals(1, result.size());
        assertEquals("数组", result.get(0).concept());
        assertThrows(IllegalArgumentException.class, () -> HandoutMemory.parse(request, "{\"points\":[]}"));
    }

    @Test
    void longDocumentsExposeSamplingAndIncludeBothEnds() {
        var sections = new ArrayList<HandoutModels.Section>();
        for (int i = 0; i < 120; i++) {
            var section = new HandoutModels.Section();
            section.text = "第" + i + "节 " + "内容".repeat(800);
            sections.add(section);
        }
        var request = HandoutMemory.prepare(sections);
        assertTrue(request.sampled());
        assertEquals(32, request.sent().size());
        assertTrue(request.sent().containsKey(1));
        assertTrue(request.sent().containsKey(120));
        assertTrue(request.sent().values().stream().mapToInt(String::length).sum() <= 12_000);
    }
}
