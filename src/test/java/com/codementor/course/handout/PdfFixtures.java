package com.codementor.course.handout;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.Deflater;

/**
 * Small PDFs written in code, only the parts the extractor reads: a page tree, fonts (Helvetica, Courier and a
 * Type0 font with a ToUnicode CMap for Chinese), content streams, optionally Flate-compressed, with a classic
 * xref table or an xref stream plus an object stream.
 */
final class PdfFixtures {
    enum Xref { TABLE, STREAM, NONE }

    /** One page: its content stream and whether it draws an image XObject. */
    record PageSpec(String content, boolean image) {
        static PageSpec text(String content) { return new PageSpec(content, false); }
        static PageSpec image(String extraContent) { return new PageSpec(extraContent, true); }
    }

    private final List<byte[]> bodies = new ArrayList<>();
    private final List<Boolean> streams = new ArrayList<>();

    int add(String body) {
        bodies.add(body.getBytes(StandardCharsets.ISO_8859_1));
        streams.add(false);
        return bodies.size();
    }

    int stream(String dict, byte[] data, boolean flate) {
        byte[] payload = flate ? deflate(data) : data;
        String head = "<<" + dict + (flate ? "/Filter/FlateDecode" : "") + "/Length " + payload.length + ">>\nstream\n";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(head.getBytes(StandardCharsets.ISO_8859_1));
        out.writeBytes(payload);
        out.writeBytes("\nendstream".getBytes(StandardCharsets.ISO_8859_1));
        bodies.add(out.toByteArray());
        streams.add(true);
        return bodies.size();
    }

    void set(int number, String body) {
        bodies.set(number - 1, body.getBytes(StandardCharsets.ISO_8859_1));
    }

    static byte[] deflate(byte[] data) {
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION);
        deflater.setInput(data);
        deflater.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[65_536];
        while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer));
        deflater.end();
        return out.toByteArray();
    }

    /** Writes the file with {@code root} as catalog; {@code trailerExtra} is appended to the trailer. */
    byte[] build(int root, Xref xref, String trailerExtra) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes("%PDF-1.7\n%âãÏÓ\n".getBytes(StandardCharsets.ISO_8859_1));
        int count = bodies.size();
        long[] offsets = new long[count + 3];
        int[] inStream = new int[count + 3];
        int objStm = -1;
        List<Integer> packed = new ArrayList<>();
        if (xref == Xref.STREAM) {
            for (int i = 1; i <= count; i++) if (!streams.get(i - 1)) packed.add(i);
            objStm = count + 1;
        }
        for (int i = 1; i <= count; i++) {
            if (packed.contains(i)) continue;
            offsets[i] = out.size();
            out.writeBytes((i + " 0 obj\n").getBytes(StandardCharsets.ISO_8859_1));
            out.writeBytes(bodies.get(i - 1));
            out.writeBytes("\nendobj\n".getBytes(StandardCharsets.ISO_8859_1));
        }
        if (xref == Xref.STREAM) {
            StringBuilder header = new StringBuilder();
            ByteArrayOutputStream objects = new ByteArrayOutputStream();
            for (int number : packed) {
                header.append(number).append(' ').append(objects.size()).append(' ');
                objects.writeBytes(bodies.get(number - 1));
                objects.write('\n');
            }
            byte[] head = header.toString().getBytes(StandardCharsets.ISO_8859_1);
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            all.writeBytes(head);
            all.writeBytes(objects.toByteArray());
            byte[] packedBytes = deflate(all.toByteArray());
            offsets[objStm] = out.size();
            out.writeBytes((objStm + " 0 obj\n<</Type/ObjStm/N " + packed.size() + "/First " + head.length
                    + "/Filter/FlateDecode/Length " + packedBytes.length + ">>\nstream\n").getBytes(StandardCharsets.ISO_8859_1));
            out.writeBytes(packedBytes);
            out.writeBytes("\nendstream\nendobj\n".getBytes(StandardCharsets.ISO_8859_1));
            for (int i = 0; i < packed.size(); i++) inStream[packed.get(i)] = i;
            int xrefNumber = objStm + 1;
            long xrefOffset = out.size();
            offsets[xrefNumber] = xrefOffset;
            // Rows of W [1 4 2], PNG "Up" predictor (Predictor 12, Columns 7).
            int size = xrefNumber + 1;
            ByteArrayOutputStream rows = new ByteArrayOutputStream();
            byte[] previous = new byte[7];
            for (int i = 0; i < size; i++) {
                byte[] row = new byte[7];
                if (i == 0) {
                    row[0] = 0;
                    row[5] = (byte) 0xFF;
                    row[6] = (byte) 0xFF;
                } else if (packed.contains(i)) {
                    row[0] = 2;
                    putInt(row, 1, objStm);
                    row[5] = (byte) (inStream[i] >> 8);
                    row[6] = (byte) inStream[i];
                } else {
                    row[0] = 1;
                    putInt(row, 1, offsets[i]);
                }
                rows.write(2);
                for (int k = 0; k < 7; k++) rows.write((row[k] - previous[k]) & 0xFF);
                previous = row;
            }
            byte[] xrefBytes = deflate(rows.toByteArray());
            out.writeBytes((xrefNumber + " 0 obj\n<</Type/XRef/Size " + size + "/W[1 4 2]/Root " + root + " 0 R"
                    + trailerExtra + "/DecodeParms<</Predictor 12/Columns 7>>/Filter/FlateDecode/Length "
                    + xrefBytes.length + ">>\nstream\n").getBytes(StandardCharsets.ISO_8859_1));
            out.writeBytes(xrefBytes);
            out.writeBytes(("\nendstream\nendobj\nstartxref\n" + xrefOffset + "\n%%EOF\n").getBytes(StandardCharsets.ISO_8859_1));
            return out.toByteArray();
        }
        if (xref == Xref.NONE) {
            out.writeBytes(("trailer\n<</Size " + (count + 1) + "/Root " + root + " 0 R" + trailerExtra + ">>\n%%EOF\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            return out.toByteArray();
        }
        long xrefOffset = out.size();
        StringBuilder table = new StringBuilder("xref\n0 " + (count + 1) + "\n0000000000 65535 f\r\n");
        for (int i = 1; i <= count; i++) table.append(String.format("%010d 00000 n\r\n", offsets[i]));
        table.append("trailer\n<</Size ").append(count + 1).append("/Root ").append(root).append(" 0 R")
                .append(trailerExtra).append(">>\nstartxref\n").append(xrefOffset).append("\n%%EOF\n");
        out.writeBytes(table.toString().getBytes(StandardCharsets.ISO_8859_1));
        return out.toByteArray();
    }

    private static void putInt(byte[] row, int at, long value) {
        for (int k = 0; k < 4; k++) row[at + k] = (byte) (value >> (24 - 8 * k));
    }

    // ------------------------------------------------------------------ ready-made documents

    /** A document whose pages use fonts F1 (Helvetica), F2 (Courier) and F3 (Type0 Chinese with ToUnicode). */
    static byte[] document(List<PageSpec> pages, Xref xref, boolean flate, boolean cjkToUnicode, String trailerExtra) {
        PdfFixtures pdf = new PdfFixtures();
        int catalog = pdf.add("<</Type/Catalog/Pages 2 0 R>>");
        int tree = pdf.add("placeholder");
        int helvetica = pdf.add("<</Type/Font/Subtype/Type1/BaseFont/Helvetica/Encoding/WinAnsiEncoding>>");
        int courier = pdf.add("<</Type/Font/Subtype/Type1/BaseFont/Courier/Encoding/WinAnsiEncoding>>");
        String cmap = """
                /CIDInit /ProcSet findresource begin
                12 dict begin
                begincmap
                /CMapName /Adobe-Identity-UCS def
                1 begincodespacerange
                <0000> <FFFF>
                endcodespacerange
                1 beginbfchar
                <2160> <2160>
                endbfchar
                5 beginbfrange
                <0020> <007E> <0020>
                <3000> <303F> <3000>
                <4E00> <9FFF> <4E00>
                <FF00> <FFEF> <FF00>
                <2460> <2461> [<2460> <2461>]
                endbfrange
                2 beginbfrange
                <0100> <0101> [<4E2D> <6587>]
                <0102> <0103> [<D840DC00> <00660069>]
                endbfrange
                1 beginbfrange
                <0104> <0105> <D840DFFF>
                endbfrange
                endcmap
                CMapName currentdict /CMap defineresource pop
                end
                end
                """;
        int toUnicode = cjkToUnicode ? pdf.stream("", cmap.getBytes(StandardCharsets.ISO_8859_1), flate) : 0;
        int descendant = pdf.add("<</Type/Font/Subtype/CIDFontType2/BaseFont/NotoSansSC/CIDSystemInfo<</Registry(Adobe)/Ordering(Identity)/Supplement 0>>/DW 1000>>");
        int cjk = pdf.add("<</Type/Font/Subtype/Type0/BaseFont/NotoSansSC/Encoding/Identity-H/DescendantFonts["
                + descendant + " 0 R]" + (cjkToUnicode ? "/ToUnicode " + toUnicode + " 0 R" : "") + ">>");
        int image = pdf.stream("/Type/XObject/Subtype/Image/Width 1/Height 1/ColorSpace/DeviceGray/BitsPerComponent 8",
                new byte[]{0}, false);
        StringBuilder kids = new StringBuilder();
        for (PageSpec page : pages) {
            String content = page.image() ? "q 500 0 0 700 50 50 cm /Im1 Do Q\n" + page.content() : page.content();
            int contents = pdf.stream("", content.getBytes(StandardCharsets.ISO_8859_1), flate);
            int pageObject = pdf.add("<</Type/Page/Parent " + tree + " 0 R/Contents " + contents + " 0 R>>");
            kids.append(pageObject).append(" 0 R ");
        }
        pdf.set(tree, "<</Type/Pages/Kids[" + kids + "]/Count " + pages.size() + "/MediaBox[0 0 595 842]"
                + "/Resources<</Font<</F1 " + helvetica + " 0 R/F2 " + courier + " 0 R/F3 " + cjk + " 0 R>>"
                + "/XObject<</Im1 " + image + " 0 R>>>>>>");
        return pdf.build(catalog, xref, trailerExtra);
    }

    /** Hex string of {@code text} for the Type0 font: one two-byte code per UTF-16 unit. */
    static String cjk(String text) {
        StringBuilder hex = new StringBuilder("<");
        for (int i = 0; i < text.length(); i++) hex.append(String.format("%04X", (int) text.charAt(i)));
        return hex.append('>').toString();
    }

    /** A PDF literal string. */
    static String literal(String text) {
        return "(" + text.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)") + ")";
    }

    /** Content drawing {@code lines} top-down in font {@code font} at {@code size}, starting at x / y. */
    static String lines(String font, double size, double x, double y, List<String> lines) {
        StringBuilder content = new StringBuilder("BT /" + font + " " + size + " Tf " + (size * 1.3) + " TL "
                + x + " " + y + " Td\n");
        for (String line : lines) {
            String shown = font.equals("F3") ? cjk(line) : literal(line);
            content.append(shown).append(" Tj T*\n");
        }
        return content.append("ET\n").toString();
    }
}
