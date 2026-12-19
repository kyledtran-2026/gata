package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.intake.extraction.structure.Section;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument.SectionPath;
import net.peaxy.gata.intake.extraction.structure.Unit;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * The section tree of a run as rows for gata_sections: one per section of
 * {@code StructuredDocument.sections()}, numbered as the chunker numbers them, with its parent and
 * where its chunks and pages are.
 *
 * <p>Pure, so the numbering is tested against the chunker's own output.
 *
 * <p><b>Chunk ranges.</b> A section's own chunks are those with its {@code section_no}. Its subtree's
 * chunks (its own and every descendant's) form one run of ordinals, because the chunker emits a
 * section's units, then its children, depth first, with table chunks right after the chunk that
 * names them. A small leaf joined with its siblings has no chunks of its own: its text is in the
 * chunks of the parent's section number, under its own heading.
 */
public final class SectionRows {

    /**
     * One section.
     *
     * @param sectionNo         index in {@code sections()}, as {@code gata_chunks.section_no}; 0 is the root
     * @param parentNo          the parent's section number; null for the root
     * @param kind              the section's {@code SectionKind} code
     * @param heading           as quoted: "6-4.3 Platform Maintenance Extension", "APPENDIX K ..."
     * @param path              breadcrumb, as {@code gata_chunks.section_path}; empty for the root
     * @param chunks            chunks with this section number
     * @param firstOrdinal      first of them; null when there are none
     * @param subtreeFirst      first chunk of the section and its descendants; null when none has chunks
     * @param firstPageIdx      first page of the subtree's content; null without content
     */
    public record Row(int sectionNo, @Nullable Integer parentNo, String kind, @Nullable String number, String title,
                      String heading, String path, int depth, boolean synthetic, int chunks,
                      @Nullable Integer firstOrdinal, @Nullable Integer lastOrdinal, @Nullable Integer subtreeFirst,
                      @Nullable Integer subtreeLast, @Nullable Integer firstPageIdx, @Nullable Integer lastPageIdx) {
    }

    private SectionRows() {
    }

    public static List<Row> of(StructuredDocument doc, List<ChunkDraft> chunks) {
        List<SectionPath> paths = doc.sections();
        Map<Section, Integer> numbers = new IdentityHashMap<>();
        for (int i = 0; i < paths.size(); i++) {
            numbers.put(paths.get(i).section(), i);
        }

        int n = paths.size();
        int[] count = new int[n];
        int[] first = filled(n);
        int[] last = filled(n);
        for (ChunkDraft c : chunks) {
            int s = c.sectionNo();
            if (s < 0 || s >= n) {
                throw new IllegalStateException("Chunk " + c.ordinal() + " has section " + s + " of " + n);
            }
            count[s]++;
            first[s] = first[s] < 0 ? c.ordinal() : Math.min(first[s], c.ordinal());
            last[s] = Math.max(last[s], c.ordinal());
        }

        int[] subFirst = first.clone();
        int[] subLast = last.clone();
        int[] firstPage = filled(n);
        int[] lastPage = filled(n);
        // Children come after their parent in sections(), so a backward pass folds each subtree into its parent.
        for (int i = n - 1; i >= 0; i--) {
            Section s = paths.get(i).section();
            for (Unit u : s.units()) {
                for (var r : u.refs()) {
                    firstPage[i] = minOf(firstPage[i], r.pageIdx());
                    lastPage[i] = Math.max(lastPage[i], r.pageIdx());
                }
            }
            for (Section child : s.children()) {
                int c = numbers.get(child);
                subFirst[i] = minOf(subFirst[i], subFirst[c]);
                subLast[i] = Math.max(subLast[i], subLast[c]);
                firstPage[i] = minOf(firstPage[i], firstPage[c]);
                lastPage[i] = Math.max(lastPage[i], lastPage[c]);
            }
        }

        List<Row> rows = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            SectionPath p = paths.get(i);
            Section s = p.section();
            Integer parent = i == 0 ? null : p.ancestors().isEmpty() ? Integer.valueOf(0) : numbers.get(p.ancestors().getLast());
            rows.add(new Row(i, parent, s.kind().code(), s.number(), s.title(), i == 0 ? "" : s.heading(),
                    i == 0 ? "" : p.breadcrumb(), s.depth(), s.synthetic(), count[i], value(first[i]), value(last[i]),
                    value(subFirst[i]), value(subLast[i]), value(firstPage[i]), value(lastPage[i])));
        }
        return rows;
    }

    private static int[] filled(int n) {
        int[] a = new int[n];
        Arrays.fill(a, -1);
        return a;
    }

    private static int minOf(int a, int b) {
        if (a < 0) {
            return b;
        }
        return b < 0 ? a : Math.min(a, b);
    }

    private static @Nullable Integer value(int v) {
        return v < 0 ? null : v;
    }
}
