package net.peaxy.gata.intake.extraction.structure;

import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.HtmlTable;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * A piece of section content after MinerU's blocks have been interpreted: the smallest thing the
 * chunker places. One unit can come from several blocks (a paragraph split across a page break,
 * an admonition label and its text, a table and its continuation pages), and {@link #refs()} lists
 * them all so every chunk can be traced back to pages and element indexes.
 */
public sealed interface Unit {

    List<ElementRef> refs();

    default int firstPage() {
        return refs().getFirst().pageIdx();
    }

    default int lastPage() {
        return refs().getLast().pageIdx();
    }

    /** Body text: one paragraph, a procedure step, or a run-in heading's text. */
    record Prose(String text, List<ElementRef> refs) implements Unit {
        public Prose {
            refs = List.copyOf(refs);
        }
    }

    /**
     * DANGER, WARNING, CAUTION, NOTE, ... with its text. In procedures it precedes the step it
     * applies to, so a chunker must keep it with the unit that follows it.
     */
    record Admonition(AdmonitionKind kind, String text, List<ElementRef> refs) implements Unit {
        public Admonition {
            refs = List.copyOf(refs);
        }
    }

    /** Bulleted list or bibliography. */
    record ListUnit(List<String> items, boolean references, ElementRef ref) implements Unit {
        public ListUnit {
            items = List.copyOf(items);
        }

        @Override
        public List<ElementRef> refs() {
            return List.of(ref);
        }
    }

    /**
     * A table, with the pages it continues onto. {@code table} holds every row that was extracted,
     * joined for rendering; {@link #parts()} says per page whether its rows were extracted, already
     * included in the first part by MinerU, or not extracted at all (only the page image exists),
     * and keeps each page's own rows so they can be traced to their page.
     */
    record Table(Caption caption, String footnote, HtmlTable table, List<TablePart> parts) implements Unit {
        public Table {
            parts = List.copyOf(parts);
        }

        @Override
        public List<ElementRef> refs() {
            return parts.stream().map(TablePart::ref).toList();
        }

        public boolean complete() {
            return parts.stream().noneMatch(p -> p.status() == TablePart.Status.NOT_EXTRACTED);
        }
    }

    /**
     * One page of a table.
     *
     * @param imagePath the page's table image under {@code mineru/images/}, for re-extraction with a vision model
     * @param grid      this page's rows exactly as MinerU delivered them, repeated header included; empty unless
     *                  the status is EXTRACTED. The joined {@link Table#table()} cannot say which page a row came
     *                  from, and table normalization needs the page boundaries to repair rows split by them.
     */
    record TablePart(ElementRef ref, @Nullable String imagePath, Status status, HtmlTable grid) {
        public enum Status {
            /** MinerU produced HTML for this page. */
            EXTRACTED,
            /** MinerU produced no HTML here because it moved these rows into the first part. */
            MERGED_INTO_FIRST,
            /** MinerU produced no HTML and the rows are not in any other part. */
            NOT_EXTRACTED
        }
    }

    /**
     * Image, drawing, or seal.
     *
     * @param decorativeCandidate small and uncaptioned, such as a warning icon; step 300 makes the final call
     * @param text                text MinerU read from the element (seals), else empty
     */
    record Figure(FigureKind kind, Caption caption, String footnote, @Nullable String imagePath, String text,
                  boolean decorativeCandidate, ElementRef ref) implements Unit {
        @Override
        public List<ElementRef> refs() {
            return List.of(ref);
        }
    }

    enum FigureKind {
        IMAGE,
        CHART,
        SEAL
    }

    /** Display formula as LaTeX. */
    record Equation(String latex, @Nullable String imagePath, ElementRef ref) implements Unit {
        @Override
        public List<ElementRef> refs() {
            return List.of(ref);
        }
    }

    /** Code, menu listing, or algorithm text, kept preformatted. */
    record Code(@Nullable String language, String caption, String text, ElementRef ref) implements Unit {
        @Override
        public List<ElementRef> refs() {
            return List.of(ref);
        }
    }

    /** Table-of-contents or list-of-figures lines; useful to check headings, not to embed. */
    record Navigation(List<String> entries, ElementRef ref) implements Unit {
        public Navigation {
            entries = List.copyOf(entries);
        }

        @Override
        public List<ElementRef> refs() {
            return List.of(ref);
        }
    }
}
