package net.peaxy.gata.intake.extraction.table;

import org.jspecify.annotations.Nullable;

/**
 * What step 300 stored for one image element (a row of gata_images), as far as table
 * classification needs it.
 *
 * @param elementIndex the image's position in the content list, as for every element reference
 * @param kind         the vision model's category (DIAGRAM, TABLE, ...); null when the image was skipped or failed
 * @param decorative   the model judged the image to carry no technical information
 * @param callouts     callout labels the model found ("7: brake solenoid"); a table has none, so an
 *                     uncaptioned "table" with callouts is a drawing with a legend
 */
public record ImageHint(int elementIndex, @Nullable String kind, boolean decorative, int callouts) {

    static final String TABLE = "TABLE";

    boolean isTable() {
        return TABLE.equals(kind) && !decorative;
    }
}