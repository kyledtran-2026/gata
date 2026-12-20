package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import net.peaxy.gata.intake.extraction.structure.AdmonitionKind;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import net.peaxy.gata.intake.questions.settings.QuestionOverrides;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The rules for one family of documents: how headings are written, how table columns are named,
 * how the content is chunked, and any question settings of its own. Profiles are written in YAML
 * (see {@code extraction-profiles/*.yaml}), checked by {@link ProfileParser}, and stored in
 * {@code gata_extraction_profiles}.
 *
 * <p>A profile holds only what differs between document families. How MinerU renders any document
 * (headers, admonition labels, continuation titles, split paragraphs and tables) is handled by the
 * structure builder for every profile.
 *
 * <p>The YAML vocabularies ({@link Source}, {@link UnnumberedTitles}, {@link Exclusion}) are
 * catalogued, so a profile editor offers the same words the parser accepts.
 *
 * @param name        identifier, unique per scope: lowercase letters, digits, ".", "_", "-"
 * @param description what kind of documents the profile is for, shown when choosing one
 * @param questions   question settings this family sets; what it leaves out comes from the
 *                    project, then the defaults ({@code QuestionSettings.resolve}). Built-in
 *                    profiles set none, so a project's own settings apply to them.
 */
public record ExtractionProfile(String name, String description, Structure structure, Tables tables,
                                Chunking chunking, QuestionOverrides questions) {

    /** A profile that sets no question settings of its own. */
    public ExtractionProfile(String name, String description, Structure structure, Tables tables, Chunking chunking) {
        this(name, description, structure, tables, chunking, QuestionOverrides.NONE);
    }

    /** A profile without table rules that sets no question settings of its own. */
    public ExtractionProfile(String name, String description, Structure structure, Chunking chunking) {
        this(name, description, structure, Tables.NONE, chunking, QuestionOverrides.NONE);
    }

    /**
     * @param headings         heading rules, tried in order; the first match decides
     * @param bodyTitles       title blocks matching one of these are body text (drawing notes, steps)
     * @param unnumberedTitles what a title block that no rule matches becomes
     * @param admonitions      labels treated as admonitions; others are ordinary text
     * @param noise            extra patterns for text to drop, on top of the built-in ones
     * @param prefixSequence   numbered headings must stay in the open chapter or move to the next one
     *                         ("6-4" may follow "6-3" or start chapter 7, not jump to "10-32")
     * @param pageLabels       how printed page labels mark chapters and appendices; null when they do not
     */
    public record Structure(List<HeadingRule> headings, List<Pattern> bodyTitles, UnnumberedTitles unnumberedTitles,
                            Set<AdmonitionKind> admonitions, List<Pattern> noise, boolean prefixSequence,
                            @Nullable PageLabelRules pageLabels) {
        public Structure {
            headings = List.copyOf(headings);
            bodyTitles = List.copyOf(bodyTitles);
            admonitions = Set.copyOf(admonitions);
            noise = List.copyOf(noise);
        }
    }

    /**
     * One way a heading is written.
     *
     * <p>The pattern's named groups carry the parts: {@code number} (required for every kind but
     * TITLED), {@code parts} (the dotted part that sets the depth, "4.1" of "6-4.1"), {@code title},
     * and {@code rest} (for run-in headings, the text after the number, split into title and body
     * at the first sentence end).
     *
     * @param in          which MinerU blocks the rule applies to
     * @param depth       fixed depth (chapter 1, section 2); null when depthOffset is used
     * @param depthOffset depth = depthOffset + number of dotted parts in {@code parts}; null when depth is used
     * @param heading     how the heading reads, with {number} and {title} placeholders; for NUMBERED
     *                    and TITLED it is usually "{title}", because the number is shown separately
     * @param runIn       the heading starts a paragraph and its body follows in the same block
     * @param numberMap   replacements for the number, such as "0" to "O" where OCR misreads a letter
     */
    public record HeadingRule(String name, SectionKind kind, Set<Source> in, Pattern pattern, @Nullable Integer depth,
                              @Nullable Integer depthOffset, String heading, boolean runIn, Map<String, String> numberMap) {
        public HeadingRule {
            in = Set.copyOf(in);
            numberMap = Map.copyOf(numberMap);
        }
    }

    /** The MinerU blocks a heading rule applies to ({@code in:}). */
    @Catalogued(name = "blockKind", description = "The MinerU blocks an extraction profile's heading rule applies to.")
    public enum Source implements CodedValue {

        TITLE("Title",
                "Blocks MinerU marked as titles."),
        PARAGRAPH("Paragraph",
                "Ordinary text blocks, for headings MinerU did not mark as titles.");

        private final String label;
        private final String description;

        Source(String label, String description) {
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

    /** What a title block that no heading rule matches becomes ({@code unnumberedTitles:}). */
    @Catalogued(name = "unnumberedTitles", description = "What an extraction profile makes of title blocks no heading rule matches.")
    public enum UnnumberedTitles implements CodedValue {

        /** Kept as headings one level below the nearest numbered section. */
        HEADING("Heading",
                "Kept as headings one level below the nearest numbered section."),
        /** Kept as body text; for documents whose title blocks are mostly emphasis. */
        BODY("Body text",
                "Kept as body text; for documents whose title blocks are mostly emphasis.");

        private final String label;
        private final String description;

        UnnumberedTitles(String label, String description) {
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

    /**
     * @param chapterKey      pattern with a {@code key} group, matched against the whole page label
     * @param chapterHeading  heading of a chapter opened from a numeric key, with a {key} placeholder
     * @param appendixHeading heading of an appendix opened from a letter key, with a {key} placeholder
     */
    public record PageLabelRules(Pattern chapterKey, String chapterHeading, String appendixHeading) {
    }

    /**
     * Rules for the tables of the document family.
     *
     * @param columnNames column headings as the family prints them mapped to the names to store.
     *                    Parts lists of one standard repeat the same headings in hundreds of tables,
     *                    and MinerU joins their lines without spaces ("QTYPERASSY"), which neither a
     *                    reader nor full-text search recognizes. Matched ignoring case, spacing, and
     *                    punctuation, so one entry covers "FIGURE&INDEXNUMBER" and "FIGURE & INDEX
     *                    NUMBER".
     */
    public record Tables(Map<String, String> columnNames) {

        public static final Tables NONE = new Tables(Map.of());

        public Tables {
            columnNames = Map.copyOf(columnNames);
        }
    }

    /**
     * Read by the chunker (step 400). The embedding model's input limit caps {@code maxTokens}.
     *
     * @param targetTokens       a chunk is closed once it reaches this many tokens
     * @param maxTokens          no chunk's embedded text exceeds this
     * @param minTokens          a leaf section with less content is joined with its next sibling
     * @param overlapTokens      tokens repeated between the parts of a split oversized unit
     * @param tableInlineMaxRows tables with at most this many rows stay in their section's text;
     *                           larger ones get chunks of their own (table extraction, step 320)
     */
    public record Chunking(int targetTokens, int maxTokens, int minTokens, int overlapTokens, Set<Exclusion> exclude,
                           int tableInlineMaxRows) {

        public static final int DEFAULT_MIN_TOKENS = 80;

        public Chunking {
            exclude = Set.copyOf(exclude);
        }

        /** Without minTokens, which takes its default; the form profiles were built with before it existed. */
        public Chunking(int targetTokens, int maxTokens, int overlapTokens, Set<Exclusion> exclude,
                        int tableInlineMaxRows) {
            this(targetTokens, maxTokens, DEFAULT_MIN_TOKENS, overlapTokens, exclude, tableInlineMaxRows);
        }
    }

    /** Content the chunker leaves out ({@code chunking.exclude:}). */
    @Catalogued(name = "chunkExclusion", description = "Content an extraction profile leaves out of chunks.")
    public enum Exclusion implements CodedValue {

        /** Tables of contents and lists of figures. */
        NAVIGATION("Navigation",
                "Tables of contents and lists of figures."),
        /** Bibliographies (MinerU reference lists). */
        REFERENCES("References",
                "Bibliographies (MinerU reference lists)."),
        /** Small uncaptioned images such as icons. */
        DECORATIVE_IMAGES("Decorative images",
                "Small uncaptioned images such as icons.");

        private final String label;
        private final String description;

        Exclusion(String label, String description) {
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
}
