package com.codementor.course.handout;

import com.codementor.course.handout.PdfObjects.Stream;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Stream decoding for text extraction: Flate (with PNG predictors), ASCIIHex and ASCII85. Every decoded byte
 * counts against one document-wide budget, so a small file cannot expand into gigabytes.
 */
final class PdfFilters {
    static final int MAX_STREAM_BYTES = 16 * 1024 * 1024;
    static final long MAX_TOTAL_BYTES = 64L * 1024 * 1024;

    /** A filter the extractor does not decode (images, LZW, encryption); the stream is skipped. */
    static final class Unsupported extends Exception {
        Unsupported(String filter) {
            super(filter);
        }
    }

    /** Decoded bytes left for the whole document. */
    static final class Budget {
        private long left;
        private final BooleanSupplier cancelled;

        Budget(long total) {
            this(total, () -> false);
        }

        Budget(long total, BooleanSupplier cancelled) {
            left = total;
            this.cancelled = cancelled;
        }

        void checkCancelled() throws HandoutException {
            if (cancelled.getAsBoolean()) throw new HandoutException("已取消。");
        }

        void spend(long bytes) throws HandoutException {
            left -= bytes;
            if (left < 0) throw new HandoutException(HandoutException.PDF_LIMIT);
        }
    }

    private PdfFilters() {}

    /** Decodes {@code stream}; {@code resolver} reads indirect filter parameters. */
    static byte[] decode(Stream stream, java.util.function.Function<Object, Object> resolver, Budget budget)
            throws HandoutException, Unsupported {
        Object filter = resolver.apply(stream.dict().get("Filter"));
        Object parms = resolver.apply(stream.dict().get("DecodeParms"));
        if (parms == null) parms = resolver.apply(stream.dict().get("DP"));
        List<Object> filters = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        if (filter instanceof PdfObjects.Name) {
            filters.add(filter);
            params.add(parms);
        } else if (PdfObjects.array(filter) != null) {
            filters.addAll(PdfObjects.array(filter));
            List<Object> list = PdfObjects.array(parms);
            for (int i = 0; i < filters.size(); i++) params.add(list != null && i < list.size() ? list.get(i) : null);
        }
        byte[] data = stream.raw();
        if (filters.isEmpty()) {
            if (data.length > MAX_STREAM_BYTES) throw new HandoutException(HandoutException.PDF_LIMIT);
            budget.spend(data.length);
        }
        for (int i = 0; i < filters.size(); i++) {
            budget.checkCancelled();
            String name = PdfObjects.name(resolver.apply(filters.get(i)));
            Map<String, Object> param = PdfObjects.dict(resolver.apply(params.get(i)));
            if (name == null) throw new Unsupported("invalid filter");
            data = switch (name) {
                case "FlateDecode", "Fl" -> predict(inflate(data, budget), param);
                case "ASCIIHexDecode", "AHx" -> asciiHex(data);
                case "ASCII85Decode", "A85" -> ascii85(data, budget);
                default -> throw new Unsupported(name);
            };
            if (name.equals("ASCIIHexDecode") || name.equals("AHx")) budget.spend(data.length);
            if (data.length > MAX_STREAM_BYTES) throw new HandoutException(HandoutException.PDF_LIMIT);
        }
        return data;
    }

    static byte[] inflate(byte[] data, Budget budget) throws HandoutException {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(data);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(Math.max(data.length * 3, 256), 1 << 20));
            byte[] buffer = new byte[65_536];
            int idle = 0;
            while (!inflater.finished()) {
                budget.checkCancelled();
                int n;
                try {
                    n = inflater.inflate(buffer);
                } catch (DataFormatException broken) {
                    // Keep what was decoded before the damage; many writers leave junk at the end.
                    break;
                }
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary() || ++idle > 16) break;
                    continue;
                }
                budget.spend(n);
                if (out.size() + n > MAX_STREAM_BYTES) throw new HandoutException(HandoutException.PDF_LIMIT);
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        } finally {
            inflater.end();
        }
    }

    /** PNG predictors (10–15), as used by xref and object streams. Other predictors are left as decoded. */
    static byte[] predict(byte[] data, Map<String, Object> param) throws Unsupported {
        if (param == null) return data;
        int predictor = (int) PdfObjects.number(param.get("Predictor"), 1);
        if (predictor < 10) return data;
        int colors = Math.max(1, (int) PdfObjects.number(param.get("Colors"), 1));
        int bits = Math.max(1, (int) PdfObjects.number(param.get("BitsPerComponent"), 8));
        int columns = Math.max(1, (int) PdfObjects.number(param.get("Columns"), 1));
        if (predictor > 15 || colors > 32 || bits > 16) throw new Unsupported("PNG predictor");
        int bpp = (colors * bits + 7) / 8;
        long rowBytes = ((long) columns * colors * bits + 7) / 8;
        if (rowBytes >= data.length || data.length % (rowBytes + 1) != 0) throw new Unsupported("PNG row");
        int rowLength = (int) rowBytes;
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length);
        byte[] previous = new byte[rowLength];
        byte[] row = new byte[rowLength];
        int pos = 0;
        while (pos + 1 + rowLength <= data.length) {
            int type = data[pos++] & 0xFF;
            if (type > 4) throw new Unsupported("PNG filter");
            System.arraycopy(data, pos, row, 0, rowLength);
            pos += rowLength;
            for (int i = 0; i < rowLength; i++) {
                int left = i >= bpp ? row[i - bpp] & 0xFF : 0;
                int up = previous[i] & 0xFF;
                int upLeft = i >= bpp ? previous[i - bpp] & 0xFF : 0;
                int value = row[i] & 0xFF;
                value = switch (type) {
                    case 1 -> value + left;
                    case 2 -> value + up;
                    case 3 -> value + (left + up) / 2;
                    case 4 -> value + paeth(left, up, upLeft);
                    default -> value;
                };
                row[i] = (byte) value;
            }
            out.write(row, 0, rowLength);
            byte[] swap = previous;
            previous = row;
            row = swap;
        }
        return out.toByteArray();
    }

    private static int paeth(int a, int b, int c) {
        int p = a + b - c;
        int pa = Math.abs(p - a);
        int pb = Math.abs(p - b);
        int pc = Math.abs(p - c);
        return pa <= pb && pa <= pc ? a : pb <= pc ? b : c;
    }

    static byte[] asciiHex(byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length / 2 + 1);
        int high = -1;
        for (byte b : data) {
            if (b == '>') break;
            int digit = Character.digit(b, 16);
            if (digit < 0) continue;
            if (high < 0) {
                high = digit;
            } else {
                out.write(high * 16 + digit);
                high = -1;
            }
        }
        if (high >= 0) out.write(high * 16);
        return out.toByteArray();
    }

    static byte[] ascii85(byte[] data, Budget budget) throws HandoutException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length);
        long tuple = 0;
        int count = 0;
        int start = 0;
        if (data.length >= 2 && data[0] == '<' && data[1] == '~') start = 2;
        for (int i = start; i < data.length; i++) {
            if (out.size() > MAX_STREAM_BYTES) throw new HandoutException(HandoutException.PDF_LIMIT);
            int b = data[i] & 0xFF;
            if (b == '~') break;
            if (PdfLexer.isSpace(b)) continue;
            if (b == 'z' && count == 0) {
                budget.spend(4);
                out.write(0);
                out.write(0);
                out.write(0);
                out.write(0);
                continue;
            }
            if (b < '!' || b > 'u') continue;
            tuple = tuple * 85 + (b - '!');
            if (++count == 5) {
                budget.spend(4);
                for (int shift = 24; shift >= 0; shift -= 8) out.write((int) (tuple >> shift) & 0xFF);
                tuple = 0;
                count = 0;
            }
        }
        if (count > 1) {
            budget.spend(count - 1);
            for (int i = count; i < 5; i++) tuple = tuple * 85 + 84;
            for (int k = 0; k < count - 1; k++) out.write((int) (tuple >> (24 - 8 * k)) & 0xFF);
        }
        return out.toByteArray();
    }
}
