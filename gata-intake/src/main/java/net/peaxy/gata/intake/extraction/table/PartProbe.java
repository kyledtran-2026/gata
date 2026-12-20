package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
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
    @Catalogued(name = "textLayer", description = "Kind of text a source PDF holds inside a table's box.")
    public enum TextLayer implements CodedValue {

        /** Visible text drawn by the PDF: exact, and readable by position without a model. */
        NATIVE("Native text",
                "Visible text drawn by the PDF: exact, and readable by position without a model."),
        /** Invisible text over a scanned image, written by an OCR tool; quality unknown. */
        OCR("OCR layer",
                "Invisible text an OCR tool wrote over a scanned image; quality unknown."),
        /** No text: a scan without OCR. Only a vision model can read the page. */
        NONE("No text",
                "A scan without OCR; only the vision model can read the page."),
        /** The source is not a PDF, or the page could not be read. */
        UNKNOWN("Unknown",
                "The source is not a PDF, or the page could not be read.");

        private final String label;
        private final String description;

        TextLayer(String label, String description) {
            this.label = label;
            this.description = description;
        }

        @Override
        public String code() {
            return name();
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String description() {
            return description;
        }
    }

    /**
     * Direction of the text lines in an image. A projection profile cannot tell 0° from 180° or 90°
     * from 270°, so upside-down images are HORIZONTAL; telling those apart needs text recognition.
     */
    @Catalogued(name = "textOrientation", description = "Direction of the text lines in a table image.")
    public enum Orientation implements CodedValue {

        /** Lines run left to right: upright, or upside down. */
        HORIZONTAL("Horizontal",
                "Lines run left to right: the image is upright, or upside down."),
        /** Lines run top to bottom: the image is turned 90° or 270°. */
        VERTICAL("Vertical",
                "Lines run top to bottom: the image is turned 90 or 270 degrees."),
        /** Too little text, or no clear direction. */
        UNKNOWN("Unknown",
                "Too little text, or no clear direction.");

        private final String label;
        private final String description;

        Orientation(String label, String description) {
            this.label = label;
            this.description = description;
        }

        @Override
        public String code() {
            return name();
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String description() {
            return description;
        }
    }

    public static PartProbe failed(String error) {
        return new PartProbe(TextLayer.UNKNOWN, 0, Orientation.UNKNOWN, 0, 0, error);
    }
}
