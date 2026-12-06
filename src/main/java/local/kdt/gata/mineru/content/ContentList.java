package local.kdt.gata.mineru.content;

import java.util.List;
import java.util.stream.Stream;

/**
 * A whole {@code content_list_v2.json}: one entry per page of the source document, including pages
 * that produced no blocks (blank and many foldout pages), so the list index equals {@code page_idx}.
 */
public record ContentList(List<Page> pages) {

    public ContentList {
        pages = List.copyOf(pages);
    }

    public record Page(int pageIdx, List<Block> blocks) {
        public Page {
            blocks = List.copyOf(blocks);
        }
    }

    /** Every block in file order, which is also {@link ElementRef#elementIndex()} order. */
    public Stream<Block> blocks() {
        return pages.stream().flatMap(p -> p.blocks().stream());
    }

    public int blockCount() {
        return pages.stream().mapToInt(p -> p.blocks().size()).sum();
    }
}
