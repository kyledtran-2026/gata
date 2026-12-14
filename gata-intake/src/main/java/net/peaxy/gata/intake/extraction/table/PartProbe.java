package net.peaxy.gata.intake.extraction.table;

import org.jspecify.annotations.Nullable;

/**
 * What the source PDF and the table image say about one page of a table that needs extraction.
 * Together they decide how the page is read: from the PDF's own text, from its OCR layer, or with
 * the vision model, and whether the image must be turned first.
 *
 * @param textLayer   kind of text the source PDF has inside the table's box
 * @param characters  characters of that text found inside the box
 * @param orientation direction of the text lines in the table image
 * @param horizontalPairs glyphs in the image whose nearest neighbour is to the side
 * @param verticalPairs   glyphs whose nearest neighbour is above or below
 * @param error       why a probe could not run; the other fields then say UNKNOWN or 0
 */
public record PartProbe(TextLayer textLayer, int characters, Orientation orientation, int horizontalPairs,
                        int verticalPairs, @Nullable String error) {

    /** Kind of text the source PDF holds in a region. */
    public enum TextLayer {
        /** Visible text drawn by the PDF: exact, and readable by position without a model. */
        NATIVE,
        /** Invisible text over a scanned image, written by an OCR tool; quality unknown. */
        OCR,
        /** No text: a scan without OCR. Only a vision model can read the page. */
        NONE,
        /** The source is not a PDF, or the page could not be read. */
        UNKNOWN
    }

    /**
     * Direction of the text lines in an image. A projection profile cannot tell 0° from 180° or 90°
     * from 270°, so upside-down images are HORIZONTAL; telling those apart needs text recognition.
     */
    public enum Orientation {
        /** Lines run left to right: upright, or upside down. */
        HORIZONTAL,
        /** Lines run top to bottom: the image is turned 90° or 270°. */
        VERTICAL,
        /** Too little text, or no clear direction. */
        UNKNOWN
    }

    public static PartProbe failed(String error) {
        return new PartProbe(TextLayer.UNKNOWN, 0, Orientation.UNKNOWN, 0, 0, error);
    }
}
