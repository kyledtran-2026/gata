package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.chunking.ChunkKind;
import net.peaxy.gata.intake.extraction.structure.AdmonitionKind;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import org.jspecify.annotations.Nullable;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The rules for one family of documents: how headings are written, how table columns are named,
 * how the content is chunked, and how many questions its chunks get. Profiles are written in YAML
 * (see {@code extraction-profiles/*.yaml}), checked by {@link ProfileParser}, and stored in
 * {@code gata_extraction_profiles}.
 *
 * <p>A profile holds only what differs between document families. How MinerU renders any document
 * (headers, admonition labels, continuation titles, split paragraphs and tables) is handled by the
 * structure builder for every profile.
 *
 * @param name        identifier, unique per scope: lowercase letters, digits, ".", "_", "-"
 * @param description what kind of documents the profile is for, shown when choosing one
 */
public record ExtractionProfile(String name, String description, Structure structure, Tables tables,
                                Chunking chunking, Questions questions) {

    /** A profile with the default question settings. */
    public ExtractionProfile(String name, String description, Structure structure, Tables tables, Chunking chunking) {
        this(name, description, structure, tables, chunking, Questions.DEFAULT);
    }

    /** A profile without table rules and with the default question settings. */
    public ExtractionProfile(String name, String description, Structure structure, Chunking chunking) {
        this(name, description, structure, Tables.NONE, chunking, Questions.DEFAULT);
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

    public enum Source {
        TITLE,
        PARAGRAPH
    }

    public enum UnnumberedTitles {
        /** Kept as headings one level below the nearest numbered section. */
        HEADING,
        /** Kept as body text; for documents whose title blocks are mostly emphasis. */
        BODY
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
     * Read by the chunker (step 30). The embedding model's input limit caps {@code maxTokens}.
     *
     * @param targetTokens       a chunk is closed once it reaches this many tokens
     * @param maxTokens          no chunk's embedded text exceeds this
     * @param minTokens          a leaf section with less content is joined with its next sibling
     * @param overlapTokens      tokens repeated between the parts of a split oversized unit
     * @param tableInlineMaxRows tables with at most this many rows stay in their section's text;
     *                           larger ones get chunks of their own (table extraction, step 27)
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

    public enum Exclusion {
        /** Tables of contents and lists of figures. */
        NAVIGATION,
        /** Bibliographies (MinerU reference lists). */
        REFERENCES,
        /** Small uncaptioned images such as icons. */
        DECORATIVE_IMAGES
    }

    /**
     * Read by hypothetical question generation (step 60). Who asks is the project's question
     * profile; how many questions a chunk gets depends on the content, so it is set here per
     * document family: a procedures manual answers more questions per chunk than a parts catalog.
     *
     * @param perChunk  questions generated per chunk, most likely first; 0 turns the step off for
     *                  this family. At most {@link #MAX_PER_CHUNK}: retrieval gets worse past about
     *                  15 questions per chunk, as near-duplicates start to crowd the index.
     * @param kinds     chunk kinds that get questions. TABLE_ROWS is left out by default: row lookups
     *                  are part numbers and values, which keyword and trigram search already find,
     *                  and a large parts list would cost one model call per row chunk. DRAWING is
     *                  left out because title blocks and revision tables are not asked about.
     * @param minTokens chunks whose text (header excluded) has fewer tokens get none: a caption
     *                  fragment yields questions it cannot answer
     */
    public record Questions(int perChunk, Set<ChunkKind> kinds, int minTokens) {

        public static final int MAX_PER_CHUNK = 20;

        public static final Questions DEFAULT = new Questions(10,
                EnumSet.of(ChunkKind.TEXT, ChunkKind.FIGURE, ChunkKind.TABLE_DESCRIPTION), 40);

        public static final Questions OFF = new Questions(0, Set.of(), 0);

        public Questions {
            if (perChunk < 0 || perChunk > MAX_PER_CHUNK) {
                throw new IllegalArgumentException("questions.perChunk must be between 0 and " + MAX_PER_CHUNK);
            }
            if (minTokens < 0) {
                throw new IllegalArgumentException("questions.minTokens must not be negative");
            }
            kinds = Set.copyOf(kinds);
        }

        /** Whether step 60 generates anything for this family. */
        public boolean enabled() {
            return perChunk > 0 && !kinds.isEmpty();
        }
    }
}
