package net.peaxy.gata.intake.enrichment.image;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * One image to describe in a run: where its file is, where it sits in the document, and the
 * context sent to the model. Built by the step from the MinerU content list, or from the source
 * file when the upload itself is an image.
 *
 * @param elementIndex position in the content list (0 for an uploaded image)
 * @param imageKey     bucket-relative key of the image file
 * @param contentType  for example image/jpeg
 * @param pageIdx      MinerU page index (0-based); null for an uploaded image
 * @param bbox         MinerU bounding box; null for an uploaded image
 */
public record ImageElement(int elementIndex, String imageKey, String contentType, @Nullable Integer pageIdx,
                           @Nullable List<Double> bbox, @Nullable String caption, @Nullable String footnote,
                           @Nullable String sectionPath, ImageContext context) {
}