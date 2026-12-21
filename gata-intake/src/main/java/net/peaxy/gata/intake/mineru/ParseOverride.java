package net.peaxy.gata.intake.mineru;

import net.peaxy.gata.intake.mineru.MineruProperties.OcrMode;
import net.peaxy.gata.intake.mineru.MineruProperties.Tier;
import org.jspecify.annotations.Nullable;

/**
 * A document's own MinerU parse options (gata_documents.parse_ocr_mode, .parse_tier). A null field
 * leaves the configured value ({@code gata.mineru.parse-options}) in force, so a document can
 * change its OCR mode alone and still follow a tier set for the deployment.
 *
 * <p>It is also the request body of {@code PUT /api/v1/documents/{id}/parse-options}, so the field
 * names are the API's.
 *
 * @param ocrMode MinerU's {@code ocr_mode} for this document; OCR reads the rendered pages and
 *                ignores a PDF text layer that spreads letters apart
 * @param tier    MinerU tier for this document
 */
public record ParseOverride(@Nullable OcrMode ocrMode, @Nullable Tier tier) {

    /** No override: every value comes from the configuration. */
    public static final ParseOverride NONE = new ParseOverride(null, null);

    public boolean isEmpty() {
        return ocrMode == null && tier == null;
    }
}
