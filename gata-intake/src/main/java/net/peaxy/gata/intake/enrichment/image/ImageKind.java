package net.peaxy.gata.intake.enrichment.image;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;

/**
 * What an extracted image shows (gata_images.kind). The constant names are the values in the JSON
 * schema the model must follow, so Jackson maps the model's answer straight to the enum; the code
 * is the constant name for the same reason.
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
 *
 * <p>The labels and descriptions here are for people reading the catalog. They are not sent to the
 * model, so rewording them does not change {@link ImageDescriber#PROMPT_VERSION}; the prompt's
 * definitions are the ones the model sees.
 */
@Catalogued(name = "imageKind", description = "What an image shows, as the vision model classified it.",
        columns = "gata_images.kind")
public enum ImageKind implements CodedValue {

    DIAGRAM("Diagram", "Shapes or boxes joined by lines or arrows: a block diagram, flowchart, or state diagram;"
            + " also an exploded view or assembly illustration."),
    SCHEMATIC("Schematic", "A wiring diagram or circuit schematic."),
    DRAWING("Drawing", "An engineering or arrangement drawing of equipment or a space (plan, elevation, section,"
            + " general arrangement), with or without dimensions."),
    CHART("Chart", "Values plotted on axes."),
    TABLE("Table", "Rows and columns of text or numbers and nothing else. Step 320 reads it as a table."),
    PHOTO("Photo", "A photograph of equipment, a part, or a scene."),
    SCREENSHOT("Screenshot", "A software screen, HMI touchscreen, web page, or device display, including one that"
            + " shows a list or grid."),
    TEXT("Text", "Text with no grid captured as an image, such as a scanned paragraph or a warning label."),
    ICON_OR_LOGO("Icon or logo", "A logo, icon, bullet, or other ornament."),
    OTHER("Other", "An image none of the other kinds fits.");

    private final String label;
    private final String description;

    ImageKind(String label, String description) {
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
