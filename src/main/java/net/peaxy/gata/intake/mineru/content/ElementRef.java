package net.peaxy.gata.intake.mineru.content;

/**
 * Where a block came from.
 *
 * <p>{@code elementIndex} counts every block of every page in file order, page furniture included,
 * starting at 0. It is the key other steps use to point at a block ({@code gata_images.element_index},
 * chunk provenance), so it is assigned only by {@link ContentListReader}: two steps that read the
 * same file always agree on it, and dropping headers or merging blocks later never shifts it.
 *
 * @param pageIdx      page as MinerU counts it, 0-based (the printed page label is separate)
 * @param elementIndex position in the whole content list, 0-based
 * @param bbox         position on the page
 */
public record ElementRef(int pageIdx, int elementIndex, BBox bbox) {
}
