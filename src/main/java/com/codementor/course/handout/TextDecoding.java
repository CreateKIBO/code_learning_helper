package com.codementor.course.handout;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * Decodes learner-supplied text files (subtitles, {@code .md}/{@code .txt} handouts): a UTF-8 or UTF-16 BOM
 * wins, then strict UTF-8, then GB18030, a superset of GBK that Chinese Windows editors save by default.
 */
public final class TextDecoding {
    private TextDecoding() {}

    public static String decode(byte[] bytes) {
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
        }
        try {
            CharsetDecoder utf8 = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            return utf8.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException notUtf8) {
            Charset fallback = Charset.isSupported("GB18030") ? Charset.forName("GB18030") : StandardCharsets.UTF_8;
            return new String(bytes, fallback);
        }
    }

    /** Share of U+FFFD replacement characters; above 1% the preview warns that the encoding may be wrong. */
    public static double replacementRatio(String text) {
        if (text == null || text.isEmpty()) return 0;
        int bad = 0;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '�') bad++;
        return (double) bad / text.length();
    }
}
