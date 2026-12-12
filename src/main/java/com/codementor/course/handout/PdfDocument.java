package com.codementor.course.handout;

import com.codementor.course.handout.PdfObjects.Keyword;
import com.codementor.course.handout.PdfObjects.Ref;
import com.codementor.course.handout.PdfObjects.Stream;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The object structure of one PDF: cross-reference tables or streams (rebuilt by scanning when broken), object
 * streams, the trailer and the page tree. Read-only and bounded; never follows anything outside the file.
 */
final class PdfDocument {
    static final int MAX_OBJECTS = 200_000;
    static final int MAX_PAGES = 2_000;
    private static final int MAX_XREF_SECTIONS = 64;
    private static final Pattern OBJ = Pattern.compile("(?<![0-9])(\\d{1,7})\\s+(\\d{1,5})\\s+obj\\b");

    /** Where an object is: at a file offset, or inside an object stream. */
    private record Location(int offset, int stream, int index) {
        boolean compressed() { return stream >= 0; }
    }

    /** One page with the inherited values it needs. */
    record Page(int number, Map<String, Object> dict, Map<String, Object> resources, double[] mediaBox) {}

    private final byte[] data;
    private long rawBytes;
    // A tiny CID width range can expand to 65,536 boxed entries in each font.
    private int fontEntriesLeft = 1_000_000;

    private final PdfFilters.Budget budget;
    private final Map<Integer, Location> xref = new HashMap<>();
    private final Map<Integer, Object> cache = new HashMap<>();
    private final Map<Integer, List<int[]>> objectStreamIndex = new HashMap<>();
    private final Map<Integer, byte[]> objectStreamData = new HashMap<>();
    private final Set<Integer> resolving = new HashSet<>();
    private Map<String, Object> trailer = new LinkedHashMap<>();

    private PdfDocument(byte[] data, PdfFilters.Budget budget) {
        this.data = data;
        this.budget = budget;
    }

    static PdfDocument open(byte[] data, PdfFilters.Budget budget) throws HandoutException {
        int header = PdfLexer.indexOf(data, "%PDF-".getBytes(StandardCharsets.ISO_8859_1), 0, Math.min(data.length, 1024));
        if (header < 0) throw new HandoutException(HandoutException.PDF_BROKEN);
        PdfDocument document = new PdfDocument(data, budget);
        boolean read;
        try {
            read = document.readXref();
        } catch (ParseAborted aborted) {
            throw aborted;
        } catch (RuntimeException broken) {
            read = false;
        }
        if (!read || document.root() == null) {
            document.xref.clear();
            document.cache.clear();
            document.rawBytes = 0;
            document.objectStreamIndex.clear();
            document.objectStreamData.clear();
            document.rebuild();
        }
        if (document.trailer.containsKey("Encrypt")) throw new HandoutException(HandoutException.PDF_ENCRYPTED);
        if (document.root() == null) throw new HandoutException(HandoutException.PDF_BROKEN);
        return document;
    }

    void reserveFontEntries(int count) throws HandoutException {
        fontEntriesLeft -= count;
        if (fontEntriesLeft < 0) throw new HandoutException(HandoutException.PDF_LIMIT);
    }

    void checkCancelled() throws HandoutException {
        budget.checkCancelled();
    }

    Map<String, Object> root() {
        return PdfObjects.dict(resolve(trailer.get("Root")));
    }

    // ------------------------------------------------------------------ cross references

    private boolean readXref() throws HandoutException {
        int startxref = PdfLexer.lastIndexOf(data, "startxref".getBytes(StandardCharsets.ISO_8859_1), data.length);
        if (startxref < 0) return false;
        PdfLexer lexer = new PdfLexer(data, startxref + 9, data.length, false);
        Object offset = lexer.next();
        if (!(offset instanceof Double number)) return false;
        int next = number.intValue();
        Set<Integer> seen = new HashSet<>();
        int sections = 0;
        while (next > 0 && next < data.length && seen.add(next)) {
            budget.checkCancelled();
            if (++sections > MAX_XREF_SECTIONS) return false;
            Set<Integer> free = new HashSet<>();
            Map<String, Object> sectionTrailer = startsWith(next, "xref")
                    ? readTable(next, free) : readXrefStream(next, Set.of());
            if (sectionTrailer == null) return false;
            for (Map.Entry<String, Object> entry : sectionTrailer.entrySet()) trailer.putIfAbsent(entry.getKey(), entry.getValue());
            Object stm = sectionTrailer.get("XRefStm");
            if (stm instanceof Double hybrid && hybrid.intValue() > 0 && hybrid.intValue() < data.length && seen.add(hybrid.intValue())) {
                readXrefStream(hybrid.intValue(), free);
            }
            Object prev = sectionTrailer.get("Prev");
            next = prev instanceof Double p ? p.intValue() : -1;
        }
        return !xref.isEmpty();
    }

    private boolean startsWith(int offset, String word) {
        int pos = offset;
        while (pos < data.length && PdfLexer.isSpace(data[pos] & 0xFF)) pos++;
        byte[] bytes = word.getBytes(StandardCharsets.ISO_8859_1);
        if (pos + bytes.length > data.length) return false;
        for (int i = 0; i < bytes.length; i++) if (data[pos + i] != bytes[i]) return false;
        return true;
    }

    private Map<String, Object> readTable(int offset, Set<Integer> free) throws HandoutException {
        PdfLexer lexer = new PdfLexer(data, offset, data.length, true);
        lexer.next(); // xref
        while (true) {
            Object first = lexer.next();
            if (first instanceof Keyword keyword && keyword.value().equals("trailer")) {
                return PdfObjects.dict(new PdfLexer(data, lexer.position(), data.length, false).next());
            }
            if (!(first instanceof Double start)) return null;
            Object countValue = lexer.next();
            if (!(countValue instanceof Double count)) return null;
            if (count < 0 || count > MAX_OBJECTS) throw new HandoutException(HandoutException.PDF_LIMIT);
            for (int i = 0; i < count.intValue(); i++) {
                Object entryOffset = lexer.next();
                lexer.next();
                Object type = lexer.next();
                if (!(entryOffset instanceof Double value) || !(type instanceof Keyword kind)) return null;
                int number = start.intValue() + i;
                if (kind.value().equals("n") && !xref.containsKey(number) && value.intValue() > 0) {
                    put(number, new Location(value.intValue(), -1, 0));
                } else if (kind.value().equals("f") && !xref.containsKey(number)) {
                    put(number, null);
                    free.add(number);
                }
            }
        }
    }

    private Map<String, Object> readXrefStream(int offset, Set<Integer> placeholders) throws HandoutException {
        Object object = parseAt(offset);
        if (!(object instanceof Stream stream)) return null;
        if (!"XRef".equals(PdfObjects.name(stream.dict().get("Type")))) return null;
        byte[] bytes;
        try {
            bytes = PdfFilters.decode(stream, this::resolve, budget);
        } catch (PdfFilters.Unsupported unsupported) {
            return null;
        }
        List<Object> widths = PdfObjects.array(resolve(stream.dict().get("W")));
        if (widths == null || widths.size() < 3) return null;
        int[] w = new int[3];
        for (int i = 0; i < 3; i++) {
            w[i] = (int) PdfObjects.number(resolve(widths.get(i)), 0);
            if (w[i] < 0 || w[i] > 8) return null;
        }
        int size = (int) PdfObjects.number(resolve(stream.dict().get("Size")), 0);
        List<Object> index = PdfObjects.array(resolve(stream.dict().get("Index")));
        List<int[]> ranges = new ArrayList<>();
        if (index == null) {
            ranges.add(new int[]{0, size});
        } else {
            for (int i = 0; i + 1 < index.size(); i += 2) {
                ranges.add(new int[]{(int) PdfObjects.number(index.get(i), 0), (int) PdfObjects.number(index.get(i + 1), 0)});
            }
        }
        int rowLength = w[0] + w[1] + w[2];
        if (rowLength == 0) return null;
        int pos = 0;
        for (int[] range : ranges) {
            if (range[1] < 0 || range[1] > MAX_OBJECTS) throw new HandoutException(HandoutException.PDF_LIMIT);
            for (int i = 0; i < range[1] && pos + rowLength <= bytes.length; i++) {
                long type = w[0] == 0 ? 1 : field(bytes, pos, w[0]);
                long second = field(bytes, pos + w[0], w[1]);
                long third = field(bytes, pos + w[0] + w[1], w[2]);
                pos += rowLength;
                int number = range[0] + i;
                // Hybrid tables use free entries as placeholders for compressed objects.
                if (xref.containsKey(number) && !(type == 2 && placeholders.contains(number) && xref.get(number) == null)) continue;
                if (type == 1 && second > 0 && second < data.length) put(number, new Location((int) second, -1, 0));
                else if (type == 2) put(number, new Location(0, (int) second, (int) third));
                else if (type == 0) put(number, null);
            }
        }
        return stream.dict();
    }

    private static long field(byte[] bytes, int pos, int width) {
        long value = 0;
        for (int i = 0; i < width; i++) value = (value << 8) | (bytes[pos + i] & 0xFF);
        return value;
    }

    private void put(int number, Location location) throws HandoutException {
        if (xref.size() >= MAX_OBJECTS && !xref.containsKey(number)) throw new HandoutException(HandoutException.PDF_LIMIT);
        xref.put(number, location);
    }

    /** Broken or missing cross references: find every "n g obj" in the file. */
    private void rebuild() throws HandoutException {
        String text = new String(data, StandardCharsets.ISO_8859_1);
        Matcher matcher = OBJ.matcher(text);
        while (matcher.find()) {
            budget.checkCancelled();
            int number = Integer.parseInt(matcher.group(1));
            if (!xref.containsKey(number) && xref.size() >= MAX_OBJECTS) throw new HandoutException(HandoutException.PDF_LIMIT);
            xref.put(number, new Location(matcher.start(), -1, 0));
        }
        // Objects kept inside object streams.
        List<Integer> streams = new ArrayList<>();
        for (Map.Entry<Integer, Location> entry : xref.entrySet()) {
            budget.checkCancelled();
            Object object = object(entry.getKey());
            if (object instanceof Stream stream && "ObjStm".equals(PdfObjects.name(stream.dict().get("Type")))) {
                streams.add(entry.getKey());
            }
        }
        for (int stream : streams) {
            List<int[]> index = objectStreamIndex(stream);
            if (index == null) continue;
            for (int i = 0; i < index.size(); i++) {
                int number = index.get(i)[0];
                if (!xref.containsKey(number)) put(number, new Location(0, stream, i));
            }
        }
        int trailerAt = PdfLexer.lastIndexOf(data, "trailer".getBytes(StandardCharsets.ISO_8859_1), data.length);
        while (trailerAt >= 0) {
            Map<String, Object> dict = PdfObjects.dict(new PdfLexer(data, trailerAt + 7, data.length, false).next());
            if (dict != null) for (Map.Entry<String, Object> entry : dict.entrySet()) trailer.putIfAbsent(entry.getKey(), entry.getValue());
            if (trailer.containsKey("Root")) break;
            trailerAt = PdfLexer.lastIndexOf(data, "trailer".getBytes(StandardCharsets.ISO_8859_1), trailerAt - 1);
        }
        boolean needRoot = !trailer.containsKey("Root") || root() == null;
        for (Map.Entry<Integer, Location> entry : new ArrayList<>(xref.entrySet())) {
            if (entry.getValue() == null || (entry.getValue().compressed() && !needRoot)) continue;
            Object object = resolve(new Ref(entry.getKey(), 0));
            Map<String, Object> dict = object instanceof Stream stream ? stream.dict() : PdfObjects.dict(object);
            if (dict == null) continue;
            String type = PdfObjects.name(dict.get("Type"));
            if (needRoot && "Catalog".equals(type)) trailer.put("Root", new Ref(entry.getKey(), 0));
            // A file whose trailer was lost still says it is encrypted in its xref stream.
            if ("XRef".equals(type) && dict.containsKey("Encrypt")) trailer.putIfAbsent("Encrypt", dict.get("Encrypt"));
        }
    }

    // ------------------------------------------------------------------ objects

    /** Follows a reference (repeatedly); anything else is returned as is. Missing objects are {@code null}. */
    Object resolve(Object value) {
        int hops = 0;
        while (value instanceof Ref ref) {
            if (++hops > 32) return null;
            value = object(ref.number());
        }
        return value instanceof PdfObjects.Null ? null : value;
    }

    private Object object(int number) {
        if (cache.containsKey(number)) return cache.get(number);
        Location location = xref.get(number);
        if (resolving.size() >= PdfLexer.MAX_DEPTH) {
            throw new ParseAborted(new HandoutException(HandoutException.PDF_LIMIT));
        }
        if (location == null || !resolving.add(number)) return null;
        Object value;
        try {
            value = location.compressed() ? fromObjectStream(location) : parseAt(location.offset());
        } catch (HandoutException stopped) {
            // The resolver cannot declare checked exceptions. Never swallow budgets or cancellation.
            throw new ParseAborted(stopped);
        } catch (IllegalArgumentException | IndexOutOfBoundsException broken) {
            value = null;
        } finally {
            resolving.remove(number);
        }
        cache.put(number, value);
        return value;
    }

    static final class ParseAborted extends RuntimeException {
        ParseAborted(HandoutException cause) {
            super(cause);
        }
    }

    /** Parses "n g obj value [stream … endstream]" at {@code offset}. */
    private Object parseAt(int offset) throws HandoutException {
        if (offset < 0 || offset >= data.length) return null;
        PdfLexer lexer = new PdfLexer(data, offset, data.length, false);
        Object number = lexer.next();
        Object generation = lexer.next();
        Object keyword = lexer.next();
        if (!(number instanceof Double) || !(generation instanceof Double)
                || !(keyword instanceof Keyword obj && obj.value().equals("obj"))) {
            return null;
        }
        Object value = lexer.next();
        Map<String, Object> dict = PdfObjects.dict(value);
        if (dict == null) return value;
        Object next = lexer.next();
        if (!(next instanceof Keyword stream && stream.value().equals("stream"))) return value;
        int start = lexer.position();
        if (start < data.length && data[start] == '\r') start++;
        if (start < data.length && data[start] == '\n') start++;
        int length = -1;
        Object declared = dict.get("Length");
        if (declared instanceof Double direct) {
            length = direct.intValue();
        } else if (declared instanceof Ref ref && !resolving.contains(ref.number())) {
            Object resolved = resolve(ref);
            if (resolved instanceof Double indirect) length = indirect.intValue();
        }
        int end = length >= 0 && start + (long) length <= data.length ? start + length : -1;
        if (end < 0 || !startsWith(end, "endstream")) {
            int found = PdfLexer.indexOf(data, "endstream".getBytes(StandardCharsets.ISO_8859_1), start, data.length);
            if (found < 0) found = data.length;
            end = found;
            while (end > start && (data[end - 1] == '\n' || data[end - 1] == '\r')) end--;
        }
        if (end - start > PdfFilters.MAX_STREAM_BYTES * 4L) throw new HandoutException(HandoutException.PDF_LIMIT);
        // Damaged objects may overlap, so file size alone cannot bound these copies.
        rawBytes += end - start;
        if (rawBytes > PdfFilters.MAX_TOTAL_BYTES) throw new HandoutException(HandoutException.PDF_LIMIT);
        byte[] raw = new byte[Math.max(0, end - start)];
        System.arraycopy(data, start, raw, 0, raw.length);
        return new Stream(dict, raw);
    }

    private Object fromObjectStream(Location location) throws HandoutException {
        List<int[]> index = objectStreamIndex(location.stream());
        byte[] bytes = objectStreamData.get(location.stream());
        if (index == null || bytes == null || location.index() < 0 || location.index() >= index.size()) return null;
        int start = index.get(location.index())[1];
        if (start < 0 || start >= bytes.length) return null;
        int end = location.index() + 1 < index.size() ? index.get(location.index() + 1)[1] : bytes.length;
        if (end <= start || end > bytes.length) return null;
        return new PdfLexer(bytes, start, end, false).next();
    }

    private List<int[]> objectStreamIndex(int number) throws HandoutException {
        if (objectStreamIndex.containsKey(number)) return objectStreamIndex.get(number);
        objectStreamIndex.put(number, null);
        Object object = resolve(new Ref(number, 0));
        if (!(object instanceof Stream stream)) return null;
        byte[] bytes;
        try {
            bytes = PdfFilters.decode(stream, this::resolve, budget);
        } catch (PdfFilters.Unsupported unsupported) {
            return null;
        }
        int count = (int) PdfObjects.number(resolve(stream.dict().get("N")), 0);
        int first = (int) PdfObjects.number(resolve(stream.dict().get("First")), 0);
        if (count < 0 || count > MAX_OBJECTS || first < 0 || first > bytes.length) return null;
        PdfLexer lexer = new PdfLexer(bytes, 0, first, true);
        List<int[]> index = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Object objectNumber = lexer.next();
            Object offset = lexer.next();
            if (!(objectNumber instanceof Double n) || !(offset instanceof Double o)) break;
            if (o < 0 || o >= bytes.length - first) return null;
            index.add(new int[]{n.intValue(), first + o.intValue()});
        }
        objectStreamIndex.put(number, index);
        objectStreamData.put(number, bytes);
        return index;
    }

    /** Decoded bytes of a stream, or {@code null} when its filter is not supported. */
    byte[] decode(Stream stream) throws HandoutException {
        try {
            return PdfFilters.decode(stream, this::resolve, budget);
        } catch (PdfFilters.Unsupported unsupported) {
            return null;
        }
    }

    // ------------------------------------------------------------------ pages

    List<Page> pages() throws HandoutException {
        List<Page> pages = new ArrayList<>();
        Map<String, Object> root = root();
        Map<String, Object> tree = root == null ? null : PdfObjects.dict(resolve(root.get("Pages")));
        if (tree == null) throw new HandoutException(HandoutException.PDF_BROKEN);
        walk(tree, null, null, pages, java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()), 0);
        return pages;
    }

    private void walk(Map<String, Object> node, Map<String, Object> resources, double[] mediaBox, List<Page> pages,
                      Set<Map<String, Object>> seen, int depth) throws HandoutException {
        budget.checkCancelled();
        if (depth > PdfLexer.MAX_DEPTH) throw new HandoutException(HandoutException.PDF_LIMIT);
        if (!seen.add(node)) return;
        Map<String, Object> ownResources = PdfObjects.dict(resolve(node.get("Resources")));
        if (ownResources != null) resources = ownResources;
        double[] ownBox = box(resolve(node.get("MediaBox")));
        if (ownBox != null) mediaBox = ownBox;
        List<Object> kids = PdfObjects.array(resolve(node.get("Kids")));
        String type = PdfObjects.name(node.get("Type"));
        if (kids == null || "Page".equals(type)) {
            if (pages.size() >= MAX_PAGES) throw new HandoutException(HandoutException.PDF_PAGES);
            pages.add(new Page(pages.size() + 1, node, resources == null ? Map.of() : resources,
                    mediaBox == null ? new double[]{0, 0, 612, 792} : mediaBox));
            return;
        }
        for (Object kid : kids) {
            Map<String, Object> child = PdfObjects.dict(resolve(kid));
            if (child != null) walk(child, resources, mediaBox, pages, seen, depth + 1);
        }
    }

    double[] box(Object value) {
        List<Object> list = PdfObjects.array(value);
        if (list == null || list.size() < 4) return null;
        double[] box = new double[4];
        for (int i = 0; i < 4; i++) box[i] = PdfObjects.number(resolve(list.get(i)), 0);
        return box;
    }
}
