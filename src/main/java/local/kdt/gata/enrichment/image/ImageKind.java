package local.kdt.gata.enrichment.image;

/**
 * What an extracted image shows. The constant names are the values in the JSON schema the model
 * must follow, so Jackson maps the model's answer straight to the enum.
 *
 * <p>Kept short on purpose: every extra category is one more choice the model can get wrong, and
 * these are the distinctions retrieval and step 50 actually use (skip decorative images, read
 * labels on diagrams and schematics, treat tables and charts as data).
 */
public enum ImageKind {
    /** Block diagram, flowchart, exploded view, or assembly illustration. */
    DIAGRAM,
    /** Wiring diagram or circuit schematic. */
    SCHEMATIC,
    /** Engineering drawing with dimensions or tolerances. */
    DRAWING,
    /** Plot or graph of values. */
    CHART,
    /** A table rendered as an image. */
    TABLE,
    /** Photograph of equipment, a part, or a scene. */
    PHOTO,
    /** Screenshot of software, a web page, or a device display. */
    SCREENSHOT,
    /** A block of text captured as an image, such as a scanned paragraph or warning label. */
    TEXT,
    /** Logo, icon, bullet, or other ornament. */
    ICON_OR_LOGO,
    OTHER
}