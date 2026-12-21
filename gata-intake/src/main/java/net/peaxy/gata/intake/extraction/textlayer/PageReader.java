package net.peaxy.gata.intake.extraction.textlayer;

import net.peaxy.gata.intake.mineru.content.BBox;

import java.io.IOException;
import java.util.Map;

/**
 * Reads the text inside boxes of one page, keyed as given. {@link TextLayerReader} reads the source
 * PDF; tests pass a map, so the block logic is tested without a PDF.
 */
@FunctionalInterface
public interface PageReader {

    /** Text per key; a page outside the document gives an empty map. */
    Map<Integer, String> read(int pageIdx, Map<Integer, BBox> boxes) throws IOException;
}
