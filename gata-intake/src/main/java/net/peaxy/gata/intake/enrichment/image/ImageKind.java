package net.peaxy.gata.intake.enrichment.image;

/**
 * What an extracted image shows. The constant names are the values in the JSON schema the model
 * must follow, so Jackson maps the model's answer straight to the enum.
 *
 * <p>Kept short on purpose: every extra category is one more choice the model can get wrong, and
 * these are the distinctions retrieval and step 500 actually use (skip decorative images, read
 * labels on diagrams and schematics, treat tables and charts as data).
 *
 * <p>The model chooses from the definitions in {@link ImageDescriber}'s prompt, which go through
 * the kinds in a fixed order and take the first that fits. Most images in a manual mix kinds (a
 * drawing with a parts list, a screen showing a grid), and step 320 sends a TABLE image to table
 * extraction, so TABLE comes late in that order and only fits an image that is a grid and nothing
 * else.
 */
public enum ImageKind {
    /** Shapes or boxes joined by lines or arrows: block diagram, flowchart, state diagram; also an exploded view or assembly illustration. */
    DIAGRAM,
    /** Wiring diagram or circuit schematic. */
    SCHEMATIC,
    /** Engineering or arrangement drawing of equipment or a space (plan, elevation, section, general arrangement), with or without dimensions. */
    DRAWING,
    /** Values plotted on axes. */
    CHART,
    /** Rows and columns of text or numbers and nothing else. A drawing, diagram, or screen with a table on it takes that kind instead. */
    TABLE,
    /** Photograph of equipment, a part, or a scene. */
    PHOTO,
    /** Software screen, HMI touchscreen, web page, or device display, including one that shows a list or grid. */
    SCREENSHOT,
    /** Text with no grid captured as an image, such as a scanned paragraph or warning label. */
    TEXT,
    /** Logo, icon, bullet, or other ornament. */
    ICON_OR_LOGO,
    OTHER
}
