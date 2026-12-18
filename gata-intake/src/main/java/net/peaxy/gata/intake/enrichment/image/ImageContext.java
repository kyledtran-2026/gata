package net.peaxy.gata.intake.enrichment.image;

import org.jspecify.annotations.Nullable;

/**
 * What the document says around an image. The model uses it to pick the document's own terms
 * ("feed pump" instead of "cylinder with pipes"); the prompt tells it not to add facts from here
 * that the image does not show.
 *
 * <p>Every field is optional. Step 500 fills them from the MinerU content list (caption, the text
 * blocks before and after the image, the heading path); the test endpoint takes them as parameters.
 *
 * @param documentTitle title of the document
 * @param sectionPath   heading path, for example "4 Installation > 4.2 Wiring"
 * @param caption       the image's caption, if MinerU linked one
 * @param nearbyText    text blocks just before and after the image
 * @param page          page number as readers see it (1-based; MinerU's page_idx is 0-based)
 */
public record ImageContext(@Nullable String documentTitle, @Nullable String sectionPath,
                           @Nullable String caption, @Nullable String nearbyText, @Nullable Integer page) {

    private static final ImageContext NONE = new ImageContext(null, null, null, null, null);

    public static ImageContext none() {
        return NONE;
    }
}