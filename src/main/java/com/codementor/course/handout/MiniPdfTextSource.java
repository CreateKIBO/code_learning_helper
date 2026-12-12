package com.codementor.course.handout;

import com.codementor.course.handout.PdfObjects.Keyword;
import com.codementor.course.handout.PdfObjects.Name;
import com.codementor.course.handout.PdfObjects.Ref;
import com.codementor.course.handout.PdfObjects.Str;
import com.codementor.course.handout.PdfObjects.Stream;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * A small PDF text extractor using only the JDK: walks each page's content streams (and form XObjects), tracks
 * the text and graphics matrices and records every shown string with its position and font. It does not render,
 * does not decode images and does not decrypt.
 */
final class MiniPdfTextSource implements PdfTextSource {
    static final int MAX_FORM_DEPTH = 8;
    static final int MAX_OPERATIONS_PER_PAGE = 2_000_000;

    @Override
    public List<Page> read(byte[] pdf, BooleanSupplier cancelled) throws HandoutException {
        try {
            PdfFilters.Budget budget = new PdfFilters.Budget(PdfFilters.MAX_TOTAL_BYTES, cancelled);
            budget.checkCancelled();
            PdfDocument document = PdfDocument.open(pdf, budget);
            List<PdfDocument.Page> pages = document.pages();
            Map<Object, PdfFont> fonts = new IdentityHashMap<>();
            List<Page> result = new ArrayList<>();
            int totalGlyphs = 0;
            int totalChars = 0;
            for (PdfDocument.Page page : pages) {
                if (cancelled.getAsBoolean()) throw new HandoutException("已取消。");
                PageReader reader = new PageReader(document, page, fonts);
                result.add(reader.read());
                totalGlyphs += reader.glyphs;
                totalChars += reader.chars;
                if (totalGlyphs > 2_000_000 || totalChars > 2 * HandoutSlicer.MAX_DOCUMENT_CHARS) {
                    throw new HandoutException(HandoutException.PDF_LIMIT);
                }
            }
            return result;
        } catch (PdfDocument.ParseAborted stopped) {
            throw (HandoutException) stopped.getCause();
        } catch (StackOverflowError | OutOfMemoryError exhausted) {
            throw new HandoutException(HandoutException.PDF_LIMIT);
        } catch (RuntimeException broken) {
            throw new HandoutException(HandoutException.PDF_BROKEN, broken);
        }
    }

    /** Matrix [a b c d e f] in PDF's row-vector convention. */
    record Matrix(double a, double b, double c, double d, double e, double f) {
        static final Matrix IDENTITY = new Matrix(1, 0, 0, 1, 0, 0);

        /** {@code this × other}. */
        Matrix times(Matrix o) {
            return new Matrix(a * o.a + b * o.c, a * o.b + b * o.d, c * o.a + d * o.c, c * o.b + d * o.d,
                    e * o.a + f * o.c + o.e, e * o.b + f * o.d + o.f);
        }

        static Matrix translate(double x, double y) {
            return new Matrix(1, 0, 0, 1, x, y);
        }

        static Matrix of(List<Object> operands) {
            double[] v = new double[6];
            for (int i = 0; i < 6; i++) v[i] = i < operands.size() ? PdfObjects.number(operands.get(i), i == 0 || i == 3 ? 1 : 0) : 0;
            return new Matrix(v[0], v[1], v[2], v[3], v[4], v[5]);
        }

        double scaleY() {
            return Math.hypot(c, d);
        }

        double scaleX() {
            return Math.hypot(a, b);
        }
    }

    private static final class PageReader {
        private final PdfDocument document;
        private final PdfDocument.Page page;
        private final Map<Object, PdfFont> fonts;
        private final List<Run> runs = new ArrayList<>();
        private final List<String> warnings = new ArrayList<>();
        private final Set<Object> formsInProgress = new HashSet<>();
        private int glyphs;
        private int chars;
        private int unknown;
        private boolean hasImage;
        private int operations;

        PageReader(PdfDocument document, PdfDocument.Page page, Map<Object, PdfFont> fonts) {
            this.document = document;
            this.page = page;
            this.fonts = fonts;
        }

        Page read() throws HandoutException {
            byte[] content = contents(page.dict().get("Contents"));
            run(content, page.resources(), Matrix.IDENTITY, 0);
            double[] box = page.mediaBox();
            return new Page(page.number(), Math.abs(box[2] - box[0]), Math.abs(box[3] - box[1]), runs, glyphs, unknown,
                    hasImage, warnings);
        }

        private byte[] contents(Object value) throws HandoutException {
            Object resolved = document.resolve(value);
            if (resolved instanceof Stream stream) {
                byte[] bytes = decodeContent(stream, 0);
                return bytes == null ? new byte[0] : bytes;
            }
            List<Object> parts = PdfObjects.array(resolved);
            if (parts == null) return new byte[0];
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (Object part : parts) {
                if (document.resolve(part) instanceof Stream stream) {
                    byte[] bytes = decodeContent(stream, out.size());
                    if (bytes == null) continue;
                    out.write(bytes, 0, bytes.length);
                    out.write('\n');
                }
            }
            return out.toByteArray();
        }

        private byte[] decodeContent(Stream stream, int used) throws HandoutException {
            byte[] bytes = document.decode(stream);
            if (bytes == null) warn();
            else if (used + bytes.length >= PdfFilters.MAX_STREAM_BYTES) {
                throw new HandoutException(HandoutException.PDF_LIMIT);
            }
            return bytes;
        }

        private void warn() {
            String message = "第 " + page.number() + " 页有无法解码的内容，已跳过。";
            if (!warnings.contains(message)) warnings.add(message);
        }

        /** Interprets one content stream with its own resources under {@code base}. */
        private void run(byte[] content, Map<String, Object> resources, Matrix base, int depth) throws HandoutException {
            PdfLexer lexer = new PdfLexer(content, true);
            List<Object> operands = new ArrayList<>();
            Deque<Matrix> stack = new ArrayDeque<>();
            Matrix ctm = base;
            Matrix tm = Matrix.IDENTITY;
            Matrix tlm = Matrix.IDENTITY;
            PdfFont font = PdfFont.unknown();
            double size = 0;
            double charSpace = 0;
            double wordSpace = 0;
            double scale = 1;
            double leading = 0;
            record TextState(double charSpace, double wordSpace, double scale, double leading, double size, PdfFont font) {}
            Deque<TextState> textStates = new ArrayDeque<>();
            while (true) {
                Object token = lexer.next();
                if (token == null) break;
                if (!(token instanceof Keyword keyword)) {
                    if (operands.size() < 64) operands.add(token);
                    continue;
                }
                if ((operations & 1023) == 0) document.checkCancelled();
                if (++operations > MAX_OPERATIONS_PER_PAGE) throw new HandoutException(HandoutException.PDF_LIMIT);
                switch (keyword.value()) {
                    case "q" -> {
                        if (stack.size() < 256) {
                            stack.push(ctm);
                            textStates.push(new TextState(charSpace, wordSpace, scale, leading, size, font));
                        }
                    }
                    case "Q" -> {
                        if (!stack.isEmpty()) {
                            ctm = stack.pop();
                            TextState state = textStates.pop();
                            charSpace = state.charSpace();
                            wordSpace = state.wordSpace();
                            scale = state.scale();
                            leading = state.leading();
                            size = state.size();
                            font = state.font();
                        }
                    }
                    case "cm" -> ctm = Matrix.of(operands).times(ctm);
                    case "BT" -> {
                        tm = Matrix.IDENTITY;
                        tlm = Matrix.IDENTITY;
                    }
                    case "Tf" -> {
                        if (operands.size() >= 2) {
                            font = font(resources, operands.get(0));
                            size = PdfObjects.number(operands.get(1), 0);
                        }
                    }
                    case "Tc" -> charSpace = first(operands, 0);
                    case "Tw" -> wordSpace = first(operands, 0);
                    case "Tz" -> scale = first(operands, 100) / 100.0;
                    case "TL" -> leading = first(operands, 0);
                    case "Td", "TD" -> {
                        double tx = operands.size() >= 2 ? PdfObjects.number(operands.get(0), 0) : 0;
                        double ty = operands.size() >= 2 ? PdfObjects.number(operands.get(1), 0) : 0;
                        if (keyword.value().equals("TD")) leading = -ty;
                        tlm = Matrix.translate(tx, ty).times(tlm);
                        tm = tlm;
                    }
                    case "Tm" -> {
                        tlm = Matrix.of(operands);
                        tm = tlm;
                    }
                    case "T*" -> {
                        tlm = Matrix.translate(0, -leading).times(tlm);
                        tm = tlm;
                    }
                    case "Tj", "'", "\"" -> {
                        if (keyword.value().equals("\"") && operands.size() >= 3) {
                            wordSpace = PdfObjects.number(operands.get(0), wordSpace);
                            charSpace = PdfObjects.number(operands.get(1), charSpace);
                        }
                        if (!keyword.value().equals("Tj")) {
                            tlm = Matrix.translate(0, -leading).times(tlm);
                            tm = tlm;
                        }
                        Object string = operands.isEmpty() ? null : operands.get(operands.size() - 1);
                        if (string instanceof Str str) {
                            tm = show(List.of(str), font, size, charSpace, wordSpace, scale, tm, ctm);
                        }
                    }
                    case "TJ" -> {
                        List<Object> items = operands.isEmpty() ? null : PdfObjects.array(operands.get(0));
                        if (items != null) tm = show(items, font, size, charSpace, wordSpace, scale, tm, ctm);
                    }
                    case "Do" -> {
                        if (!operands.isEmpty() && operands.get(0) instanceof Name name) xobject(resources, name, ctm, depth);
                    }
                    case "BI" -> hasImage = true;
                    case "ID" -> lexer.skipInlineImage();
                    default -> { }
                }
                operands.clear();
            }
        }

        private static double first(List<Object> operands, double fallback) {
            return operands.isEmpty() ? fallback : PdfObjects.number(operands.get(0), fallback);
        }

        private PdfFont font(Map<String, Object> resources, Object nameValue) throws HandoutException {
            String name = PdfObjects.name(nameValue);
            Map<String, Object> fontsDict = PdfObjects.dict(document.resolve(resources.get("Font")));
            Object reference = fontsDict == null || name == null ? null : fontsDict.get(name);
            var key = PdfObjects.dict(document.resolve(reference));
            if (key == null) return PdfFont.unknown();
            PdfFont cached = fonts.get(key);
            if (cached != null) return cached;
            if (fonts.size() >= 4096) throw new HandoutException(HandoutException.PDF_LIMIT);
            PdfFont loaded = PdfFont.load(document, key);
            fonts.put(key, loaded);
            return loaded;
        }

        /** Shows strings (and TJ adjustments); returns the text matrix after them. */
        private Matrix show(List<Object> items, PdfFont font, double size, double charSpace, double wordSpace,
                            double scale, Matrix tm, Matrix ctm) throws HandoutException {
            Matrix start = tm.times(ctm);
            StringBuilder text = new StringBuilder();
            // Horizontal text only changes the translation components of the text matrix. Keep the
            // original per-glyph rounding (including rotated text) without allocating two matrices per glyph.
            class Cursor implements PdfFont.GlyphConsumer {
                double x = tm.e();
                double y = tm.f();

                void advance(double amount) {
                    x += amount * tm.a();
                    y += amount * tm.b();
                }

                @Override
                public void accept(String mapped, double width, boolean space) throws HandoutException {
                    if (++glyphs > 1_000_000) throw new HandoutException(HandoutException.PDF_LIMIT);
                    if (mapped == null) unknown++;
                    else text.append(mapped);
                    if (text.length() > HandoutSlicer.MAX_DOCUMENT_CHARS) throw new HandoutException(HandoutException.PDF_LIMIT);
                    advance((width / 1000.0 * size + charSpace + (space ? wordSpace : 0)) * scale);
                }
            }
            Cursor cursor = new Cursor();
            for (Object item : items) {
                if (item instanceof Double adjustment) {
                    if (text.length() > HandoutSlicer.MAX_DOCUMENT_CHARS) throw new HandoutException(HandoutException.PDF_LIMIT);
                    // A big gap inside TJ is a word break that was not written as a space.
                    if (font.monospace && adjustment < -0.5 * font.typicalWidth) {
                        int spaces = (int) Math.min(120, Math.round(-adjustment / font.typicalWidth));
                        text.append(" ".repeat(spaces));
                    } else if (adjustment < -250 && text.length() > 0 && text.charAt(text.length() - 1) != ' ') {
                        text.append(' ');
                    }
                    cursor.advance(-adjustment / 1000.0 * size * scale);
                } else if (item instanceof Str str) {
                    font.decode(str.bytes(), cursor);
                }
            }
            Matrix next = new Matrix(tm.a(), tm.b(), tm.c(), tm.d(), cursor.x, cursor.y);
            if (text.length() == 0) return next;
            chars += text.length();
            if (chars > HandoutSlicer.MAX_DOCUMENT_CHARS || runs.size() >= 200_000) {
                throw new HandoutException(HandoutException.PDF_LIMIT);
            }
            Matrix end = next.times(ctm);
            double fontSize = Math.abs(size) * Math.max(start.scaleY(), 1e-6);
            if (fontSize <= 0) fontSize = 1;
            double charWidth = font.typicalWidth / 1000.0 * Math.abs(size) * scale * start.scaleX();
            runs.add(new Run(text.toString(), start.e(), end.e(), start.f(), fontSize, font.baseName, font.monospace,
                    charWidth > 0 ? charWidth : fontSize * 0.6));
            return next;
        }

        private void xobject(Map<String, Object> resources, Name name, Matrix ctm, int depth) throws HandoutException {
            Map<String, Object> xobjects = PdfObjects.dict(document.resolve(resources.get("XObject")));
            Object reference = xobjects == null ? null : xobjects.get(name.value());
            Object resolved = document.resolve(reference);
            if (!(resolved instanceof Stream stream)) return;
            String subtype = PdfObjects.name(stream.dict().get("Subtype"));
            if ("Image".equals(subtype)) {
                hasImage = true;
                return;
            }
            if (!"Form".equals(subtype) || depth >= MAX_FORM_DEPTH) return;
            Object key = reference instanceof Ref ? reference : stream;
            if (!formsInProgress.add(key)) return;
            try {
                byte[] bytes = document.decode(stream);
                if (bytes == null) {
                    warn();
                    return;
                }
                Map<String, Object> own = PdfObjects.dict(document.resolve(stream.dict().get("Resources")));
                List<Object> matrix = PdfObjects.array(document.resolve(stream.dict().get("Matrix")));
                Matrix form = matrix == null ? Matrix.IDENTITY : Matrix.of(matrix);
                run(bytes, own == null ? resources : own, form.times(ctm), depth + 1);
            } finally {
                formsInProgress.remove(key);
            }
        }
    }
}
