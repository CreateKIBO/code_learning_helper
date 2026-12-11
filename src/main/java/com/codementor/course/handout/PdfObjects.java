package com.codementor.course.handout;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * The few PDF object shapes the text extractor needs. Dictionaries are {@code Map<String, Object>} keyed by name
 * without the slash, arrays are {@code List<Object>}, numbers are {@link Double}, booleans {@link Boolean}.
 */
final class PdfObjects {
    private PdfObjects() {}

    /** {@code /Name}. */
    record Name(String value) {
        @Override
        public String toString() { return "/" + value; }
    }

    /** {@code 12 0 R}. */
    record Ref(int number, int generation) {}

    /** A literal or hex string, as raw bytes. */
    record Str(byte[] bytes) {
        String latin1() { return new String(bytes, StandardCharsets.ISO_8859_1); }
    }

    /** An operator inside a content stream or CMap. */
    record Keyword(String value) {}

    /** {@code null}. */
    enum Null { INSTANCE }

    /** A stream: its dictionary and its still-encoded bytes. */
    record Stream(Map<String, Object> dict, byte[] raw) {}

    @SuppressWarnings("unchecked")
    static Map<String, Object> dict(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    @SuppressWarnings("unchecked")
    static List<Object> array(Object value) {
        return value instanceof List<?> list ? (List<Object>) list : null;
    }

    static String name(Object value) {
        return value instanceof Name name ? name.value() : null;
    }

    static double number(Object value, double fallback) {
        return value instanceof Double number ? number : fallback;
    }
}
