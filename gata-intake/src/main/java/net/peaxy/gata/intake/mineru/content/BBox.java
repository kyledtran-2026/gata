package net.peaxy.gata.intake.mineru.content;

import java.util.List;

/**
 * A block's position on its page, as MinerU reports it in {@code content_list_v2.json}.
 *
 * <p>MinerU scales every page to 0..1000 on both axes (origin top left), so values can be compared
 * across pages of different sizes, such as a letter page and a foldout. GATA relies on that for
 * layout rules like "the admonition body is indented" and "the table starts at the top of the page".
 */
public record BBox(int x0, int y0, int x1, int y1) {

    public static final BBox NONE = new BBox(0, 0, 0, 0);

    public int width() {
        return x1 - x0;
    }

    public int height() {
        return y1 - y0;
    }

    /** Share of the page the box covers, 0.0 to 1.0. */
    public double pageFraction() {
        return (double) Math.max(width(), 0) * Math.max(height(), 0) / 1_000_000d;
    }

    /** The form stored in JSONB columns such as {@code gata_images.bbox}. */
    public List<Integer> toList() {
        return List.of(x0, y0, x1, y1);
    }
}
