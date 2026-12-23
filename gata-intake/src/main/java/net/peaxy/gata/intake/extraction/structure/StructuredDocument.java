package net.peaxy.gata.intake.extraction.structure;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * A document as a tree of sections holding units, built from a content list. This is the input of
 * table extraction (step 320), chunking (step 400), and the context for image descriptions (step 300's
 * section path).
 *
 * @param title         the document's title, from the first title block
 * @param documentId    the identifier printed in the page header on most pages ("SG818-SZ-MMM-030"), if any
 * @param conventions   name of the {@link DocumentConventions} that were applied
 * @param pageLabels    printed page label per 0-based page index
 * @param paginated     whether the document has pages: true for MinerU output, false for a Markdown,
 *                      text, CSV, or spreadsheet file, which step 210 puts on page 0 because it has none
 * @param splitWords    hyphenated word forms found by {@link TextRepair} and what was done with each;
 *                      empty for a document without line breaks (authored files, MinerU's native
 *                      reading of Word, HTML, and slide files)
 * @param spacedClauses letter-spaced clauses {@link LetterSpacingRepair} repaired, found ambiguous, or
 *                      could not read; empty when the repair did not run (no line breaks, or no word test)
 * @param letterSpacing the letter-spacing repair's counts; {@link LetterSpacingRepair.Summary#NONE}
 *                      when it did not run
 * @param language      what {@link LanguageFilter} left out; {@link LanguageFilter.Summary#NONE} when
 *                      the structure was built without one
 */
public record StructuredDocument(@Nullable String title, @Nullable String documentId, String conventions,
                                 Section root, Map<Integer, String> pageLabels, List<Diagnostic> diagnostics,
                                 boolean paginated, List<SplitWord> splitWords, List<SpacedClause> spacedClauses,
                                 LetterSpacingRepair.Summary letterSpacing, LanguageFilter.Summary language) {

    public StructuredDocument {
        pageLabels = Map.copyOf(pageLabels);
        diagnostics = List.copyOf(diagnostics);
        splitWords = List.copyOf(splitWords);
        spacedClauses = List.copyOf(spacedClauses);
    }

    /** A document no language filter ran on. */
    public StructuredDocument(@Nullable String title, @Nullable String documentId, String conventions,
                              Section root, Map<Integer, String> pageLabels, List<Diagnostic> diagnostics,
                              boolean paginated, List<SplitWord> splitWords, List<SpacedClause> spacedClauses,
                              LetterSpacingRepair.Summary letterSpacing) {
        this(title, documentId, conventions, root, pageLabels, diagnostics, paginated, splitWords, spacedClauses,
                letterSpacing, LanguageFilter.Summary.NONE);
    }

    /** A document the letter-spacing repair did not run on. */
    public StructuredDocument(@Nullable String title, @Nullable String documentId, String conventions,
                              Section root, Map<Integer, String> pageLabels, List<Diagnostic> diagnostics,
                              boolean paginated, List<SplitWord> splitWords) {
        this(title, documentId, conventions, root, pageLabels, diagnostics, paginated, splitWords, List.of(),
                LetterSpacingRepair.Summary.NONE);
    }

    /** A document without repaired words. */
    public StructuredDocument(@Nullable String title, @Nullable String documentId, String conventions,
                              Section root, Map<Integer, String> pageLabels, List<Diagnostic> diagnostics,
                              boolean paginated) {
        this(title, documentId, conventions, root, pageLabels, diagnostics, paginated, List.of());
    }

    /** A paginated document: what MinerU produces and what tests build unless they say otherwise. */
    public StructuredDocument(@Nullable String title, @Nullable String documentId, String conventions,
                              Section root, Map<Integer, String> pageLabels, List<Diagnostic> diagnostics) {
        this(title, documentId, conventions, root, pageLabels, diagnostics, true, List.of());
    }

    /** A section together with the sections above it, root excluded. */
    public record SectionPath(List<Section> ancestors, Section section) {

        /** "CHAPTER 6 CORRECTIVE MAINTENANCE > 6-4 GENERAL PROCEDURES > 6-4.3 Platform ...". */
        public String breadcrumb() {
            List<Section> all = new ArrayList<>(ancestors);
            all.add(section);
            return all.stream().map(Section::heading).collect(Collectors.joining(" > "));
        }
    }

    /** Every section, root included, depth first in document order. */
    public List<SectionPath> sections() {
        List<SectionPath> out = new ArrayList<>();
        walk(root, new ArrayList<>(), out);
        return out;
    }

    private static void walk(Section s, List<Section> ancestors, List<SectionPath> out) {
        out.add(new SectionPath(List.copyOf(ancestors), s));
        if (s.kind() != SectionKind.ROOT) {
            ancestors.add(s);
        }
        for (Section child : s.children()) {
            walk(child, ancestors, out);
        }
        if (s.kind() != SectionKind.ROOT) {
            ancestors.removeLast();
        }
    }

    /**
     * The printed label of a page, or its 1-based number when the page has no label. Empty for a
     * document without pages: "page 1" of a spreadsheet or a README would be a citation that points
     * nowhere, so callers leave empty labels out of text and page lists.
     */
    public String pageLabel(int pageIdx) {
        if (!paginated) {
            return "";
        }
        return pageLabels.getOrDefault(pageIdx, String.valueOf(pageIdx + 1));
    }
}
