package com.codementor.course.handout;

import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Text with positions from a PDF, page by page. The JDK-only {@link MiniPdfTextSource} is used today; a library
 * such as PDFBox could implement the same interface later without changing layout, scanned-page detection or
 * slicing.
 */
interface PdfTextSource {

    /** One shown string: where it starts and ends on the page (PDF points, y up) and in which font. */
    record Run(String text, double x, double endX, double y, double fontSize, String fontName, boolean monospace,
               double charWidth) {}

    /**
     * @param glyphs        codes shown on the page
     * @param unknownGlyphs codes whose text could not be determined (no ToUnicode, unknown encoding)
     * @param hasImage      the page draws at least one image
     * @param warnings      problems on this page that did not stop it (an undecodable stream)
     */
    record Page(int number, double width, double height, List<Run> runs, int glyphs, int unknownGlyphs,
                boolean hasImage, List<String> warnings) {}

    /** Reads every page; throws {@link HandoutException} with a learner-facing message when it cannot. */
    List<Page> read(byte[] pdf, BooleanSupplier cancelled) throws HandoutException;
}
