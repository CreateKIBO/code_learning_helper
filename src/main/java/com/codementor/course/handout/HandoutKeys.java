package com.codementor.course.handout;

import com.codementor.course.CourseIds;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Names and fingerprints of stored handouts. File names are digests, never learner text. */
public final class HandoutKeys {
    private static final Pattern DOC_KEY = Pattern.compile("h[a-f0-9]{32}");

    private HandoutKeys() {}

    public static String newDocKey(String seed) {
        return "h" + CourseIds.digest("handout\u0000" + seed);
    }

    /** Only these names are ever read, written or deleted inside {@code handouts/}. */
    public static boolean isDocKey(String name) {
        return name != null && DOC_KEY.matcher(name).matches();
    }

    public static boolean isDocFileName(String name) {
        return name != null && name.endsWith(".json") && isDocKey(name.substring(0, name.length() - 5));
    }

    static String sectionId(String docSeed, String locator, int order) {
        return "s" + CourseIds.digest("section\u0000" + docSeed + "\u0000" + locator + "\u0000" + order).substring(0, 16);
    }

    /** Digest of what the tutor can see of a document: locators, headings, text and code. */
    public static String contentHash(List<HandoutModels.Section> sections) {
        StringBuilder all = new StringBuilder();
        for (HandoutModels.Section section : sections) {
            all.append(section.locator).append('\u0001').append(section.heading).append('\u0001')
                    .append(section.text).append('\u0001');
            for (HandoutModels.CodeBlock block : section.codeBlocks) all.append(block.code).append('\u0002');
            all.append('\u0003');
        }
        return CourseIds.digest("handout-content\u0000" + all);
    }

    /**
     * Fingerprint of the handouts that cover one lesson (bound to it or to the whole course), or {@code ""}
     * when none do, so a lesson without handouts keeps exactly its previous material fingerprint.
     */
    public static String lessonHash(HandoutModels.Index index, String lessonId) {
        List<String> parts = new ArrayList<>();
        for (HandoutModels.DocEntry doc : index.docs) {
            if (doc.binding.covers(lessonId)) {
                parts.add(doc.docKey + ":" + doc.contentHash + (doc.pointsHash.isEmpty() ? "" : ":" + doc.pointsHash));
            }
        }
        if (parts.isEmpty()) return "";
        parts.sort(null);
        return CourseIds.digest("handouts\u0000" + String.join("\u0000", parts));
    }
}
