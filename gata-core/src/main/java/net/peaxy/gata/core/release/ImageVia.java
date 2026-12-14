package net.peaxy.gata.core.release;

/** How a chunk reaches an image (gata_chunk_images.via), strongest first. */
public enum ImageVia {
    /** The figure the chunk describes. */
    DESCRIBES(1),
    /** An image among the chunk's elements: its caption is in the text, or its rows are. */
    CONTAINS(2),
    /** The drawing a DRAWING chunk's table belongs to. */
    DRAWING(2),
    /** A figure of the same document that the text names. */
    REFERENCES(3);

    private final int strength;

    ImageVia(int strength) {
        this.strength = strength;
    }

    /** 1 is strongest. An image reached several ways is listed once, at its strongest link. */
    public int strength() {
        return strength;
    }

    /** Shown with the passage; {@link #REFERENCES} images are shown as related instead. */
    public boolean withPassage() {
        return this != REFERENCES;
    }
}
