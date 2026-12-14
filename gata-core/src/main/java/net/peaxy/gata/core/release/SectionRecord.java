package net.peaxy.gata.core.release;

import org.jspecify.annotations.Nullable;

import java.util.UUID;

/**
 * A line of {@code data/sections.ndjson}: one section of a document's tree (gata_sections).
 * A hit expands to its section through first/last ordinal, or to the section with its
 * descendants through the subtree ordinals, which always form one run of chunks.
 *
 * @param kind     what opened the section (ROOT, CHAPTER, APPENDIX, SECTION, NUMBERED, TITLED,
 *                 NAVIGATION); a string, because a reader only displays it and new kinds may come
 * @param heading  the heading as a reader quotes it; empty for the root
 * @param depth    0 for the root, 1 for chapters and appendices
 */
public record SectionRecord(UUID documentId, int sectionNo, @Nullable Integer parentNo, String kind,
                            @Nullable String number, String title, String heading, String sectionPath, int depth,
                            @Nullable Integer firstOrdinal, @Nullable Integer lastOrdinal,
                            @Nullable Integer subtreeFirstOrdinal, @Nullable Integer subtreeLastOrdinal,
                            @Nullable Integer firstPageIdx, @Nullable Integer lastPageIdx) {

    public SectionRecord {
        Require.nonNull(documentId, "documentId");
        Require.nonNegative(sectionNo, "sectionNo");
        if ((sectionNo == 0) != (parentNo == null)) {
            throw new IllegalArgumentException("Section 0 is the root and only it has no parent (section "
                    + sectionNo + ", parent " + parentNo + ")");
        }
        if (parentNo != null && (parentNo < 0 || parentNo >= sectionNo)) {
            throw new IllegalArgumentException("Parent " + parentNo + " must come before section " + sectionNo);
        }
        Require.text(kind, "kind");
        Require.present(title, "title");
        Require.present(heading, "heading");
        Require.present(sectionPath, "sectionPath");
        Require.nonNegative(depth, "depth");
        range(firstOrdinal, lastOrdinal, "ordinal");
        range(subtreeFirstOrdinal, subtreeLastOrdinal, "subtree ordinal");
        if (firstOrdinal != null && (subtreeFirstOrdinal == null || subtreeFirstOrdinal > firstOrdinal
                || subtreeLastOrdinal < lastOrdinal)) {
            throw new IllegalArgumentException("Section " + sectionNo + "'s chunks lie outside its subtree");
        }
        range(firstPageIdx, lastPageIdx, "page");
    }

    private static void range(@Nullable Integer first, @Nullable Integer last, String what) {
        if ((first == null) != (last == null)) {
            throw new IllegalArgumentException("First and last " + what + " must both be set or both be absent");
        }
        if (first != null && (first < 0 || last < first)) {
            throw new IllegalArgumentException("Invalid " + what + " range " + first + ".." + last);
        }
    }
}
