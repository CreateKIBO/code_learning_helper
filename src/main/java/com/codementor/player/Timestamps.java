package com.codementor.player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Note timestamps: {@code [mm:ss]} below an hour and {@code [h:mm:ss]} from one hour on. */
public final class Timestamps {
    private static final Pattern TAG = Pattern.compile(
            "\\[(?:(\\d{1,2}):([0-5]\\d):([0-5]\\d)|(\\d{1,4}):([0-5]\\d))]");
    public static final int MAX_SECONDS = 99 * 3600 + 59 * 60 + 59;

    public record Match(int start, int end, int seconds) {}

    private Timestamps() {}

    public static String format(int seconds) {
        if (seconds < 0 || seconds > MAX_SECONDS) throw new IllegalArgumentException("timestamp out of range");
        if (seconds >= 3600) {
            return String.format(Locale.ROOT, "[%d:%02d:%02d]", seconds / 3600, seconds / 60 % 60, seconds % 60);
        }
        return String.format(Locale.ROOT, "[%02d:%02d]", seconds / 60, seconds % 60);
    }

    public static List<Match> find(CharSequence text) {
        List<Match> result = new ArrayList<>();
        Matcher matcher = TAG.matcher(text);
        while (matcher.find()) {
            int seconds = seconds(matcher);
            if (seconds >= 0) result.add(new Match(matcher.start(), matcher.end(), seconds));
        }
        return result;
    }

    /** Seconds of the timestamp covering {@code offset}, or -1. */
    public static int at(CharSequence text, int offset) {
        int from = Math.max(0, offset - 12);
        int to = Math.min(text.length(), offset + 12);
        Matcher matcher = TAG.matcher(text).region(from, to);
        while (matcher.find()) {
            if (matcher.start() <= offset && offset <= matcher.end()) return seconds(matcher);
        }
        return -1;
    }

    private static int seconds(Matcher matcher) {
        if (matcher.group(1) != null) {
            return Integer.parseInt(matcher.group(1)) * 3600 + Integer.parseInt(matcher.group(2)) * 60
                    + Integer.parseInt(matcher.group(3));
        }
        int seconds = Integer.parseInt(matcher.group(4)) * 60 + Integer.parseInt(matcher.group(5));
        return seconds <= MAX_SECONDS ? seconds : -1;
    }
}
