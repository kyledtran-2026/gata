package net.peaxy.gata.intake.learning.induction;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfile;
import net.peaxy.gata.intake.learning.induction.HeadingShape.Keyword;
import net.peaxy.gata.intake.learning.induction.HeadingShape.KeywordCase;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.ChapterDash;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.Decimal;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.KeywordNumber;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.LetterDash;
import net.peaxy.gata.intake.learning.induction.NumberingTemplate.Parenthesized;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Finds the heading rules a document family's training samples support
 * (claude/extraction-learning-plan.md, section 5, steps 3 to 5). It decides what can be decided
 * from the candidates alone; whether a rule actually improves the structure is the search's
 * question, answered by building the documents.
 *
 * <ol>
 * <li>Every template kind is fitted to the candidates it could cover: a keyword's number kinds and
 *     case, a scheme's deepest level, whether single decimal numbers are headings.</li>
 * <li>A fitted template is kept when it covers at least {@code minSupport} of all candidates and
 *     at least half of its numbers continue their previous sibling. A keyword with no repeated level
 *     (one CHAPTER per document) is kept on support alone, since a keyword is strong evidence by
 *     itself. Templates left out are reported with the reason.</li>
 * <li>Each kept template gets its suggested parameters: run-in in paragraphs when at least
 *     {@link #PARAGRAPH_SHARE} of its matches are paragraphs; the depths worth trying, fitted to the
 *     keywords kept (a dash scheme one level below a SECTION keyword).</li>
 * <li>Two more options: {@code bodyTitles} when titles shaped as a bare number do not count up (the
 *     steps of a bound-in vendor manual), and {@code pageLabels} when most training samples carry
 *     chapter-page labels.</li>
 * </ol>
 */
public final class RuleInducer {

    /** Matches in paragraphs above this share make a rule run-in by default. */
    static final double PARAGRAPH_SHARE = 0.2;
    /** A numbered scheme is kept when at least this share of its numbers continue their sibling. */
    static final double MIN_SEQUENCE_SHARE = 0.5;
    /** Training samples with measurable page labels above this share make pageLabels an option. */
    static final double PAGE_LABEL_SHARE = 0.5;
    /** Most parts a scheme may have; deeper numbers are rare and usually misread. */
    static final int MAX_PARTS = 6;
    /** The bodyTitles pattern of mil-std: a title that is only a short number and text. */
    static final String BARE_NUMBER_TITLE = "^\\d{1,2}\\.?\\s+\\S";
    /** mil-std's chapter key: a chapter number or an appendix letter before the page number. */
    static final String CHAPTER_KEY = "^(?<key>\\d{1,2}|[A-Z])-\\d{1,4}$";
    static final int MAX_EXAMPLES = 3;
    static final int EXAMPLE_CHARS = 60;

    private static final Pattern BARE = Pattern.compile("N\\.?");

    /** Titles that are body text, with the evidence. */
    public record BodyTitles(String pattern, int matches, double sequenceShare, List<String> examples) {

        public BodyTitles {
            examples = List.copyOf(examples);
        }
    }

    /**
     * A pageLabels block as in mil-std.
     *
     * @param sampleShare training samples with measurable page labels
     */
    public record PageLabels(String chapterKey, String chapterHeading, String appendixHeading, double sampleShare) {
    }

    /** A template that was fitted but not kept, and why. */
    public record Dropped(String template, int matches, double support, double sequenceShare, String reason) {
    }

    /**
     * What the candidates support.
     *
     * @param candidates          all candidates, the denominator of support
     * @param shaped              candidates with a number or keyword
     * @param rules               kept templates, in the order a profile lists them
     * @param offerPrefixSequence a dash scheme was kept, so {@code numbering.prefixSequence} is worth trying
     */
    public record Induction(int candidates, int shaped, List<RuleOption> rules, @Nullable BodyTitles bodyTitles,
                            @Nullable PageLabels pageLabels, boolean offerPrefixSequence, List<Dropped> dropped) {

        public Induction {
            rules = List.copyOf(rules);
            dropped = List.copyOf(dropped);
        }
    }

    private RuleInducer() {
    }

    /**
     * @param candidates     the training samples' candidates, each document in its order
     * @param minSupport     gata.learning.induction.min-support
     * @param pageLabelShare share of the training samples whose structure had measurable page labels
     */
    public static Induction induce(List<HeadingCandidate> candidates, double minSupport, double pageLabelShare) {
        int total = candidates.size();
        int shaped = (int) candidates.stream().filter(c -> c.shape() != null).count();
        List<NumberingTemplate> fitted = fit(candidates);

        List<Kept> kept = new ArrayList<>();
        List<Dropped> dropped = new ArrayList<>();
        for (NumberingTemplate t : fitted) {
            List<HeadingCandidate> matches = candidates.stream()
                    .filter(c -> c.shape() != null && t.covers(c.shape())).toList();
            if (matches.isEmpty()) {
                continue;
            }
            double support = total == 0 ? 0 : (double) matches.size() / total;
            SequenceShare.Result seq = SequenceShare.of(t, candidates);
            boolean keywordAlone = t instanceof KeywordNumber && seq.pairs() == 0;
            if (support < minSupport) {
                dropped.add(new Dropped(t.name(), matches.size(), support, seq.share(),
                        "covers %.1f%% of the candidates, below the %.1f%% required".formatted(support * 100, minSupport * 100)));
            } else if (seq.share() < MIN_SEQUENCE_SHARE && !keywordAlone) {
                dropped.add(new Dropped(t.name(), matches.size(), support, seq.share(),
                        "%.0f%% of its numbers count up, below %.0f%%".formatted(seq.share() * 100, MIN_SEQUENCE_SHARE * 100)));
            } else {
                kept.add(new Kept(t, matches, support, seq.share()));
            }
        }

        boolean section = kept.stream().anyMatch(k -> k.template() instanceof KeywordNumber kw
                && kw.keyword() == Keyword.SECTION);
        List<RuleOption> rules = kept.stream().map(k -> option(k, section)).toList();
        BodyTitles bodyTitles = bodyTitles(candidates, kept, minSupport);
        PageLabels pageLabels = pageLabelShare >= PAGE_LABEL_SHARE ? pageLabels(kept, pageLabelShare) : null;
        boolean dash = kept.stream().anyMatch(k -> k.template() instanceof ChapterDash || k.template() instanceof LetterDash);
        return new Induction(total, shaped, rules, bodyTitles, pageLabels, dash, dropped);
    }

    private record Kept(NumberingTemplate template, List<HeadingCandidate> matches, double support, double sequenceShare) {
    }

    // ---------------------------------------------------------------- fitting

    /** Every template kind fitted to the candidates, in the order a profile lists its rules. */
    static List<NumberingTemplate> fit(List<HeadingCandidate> candidates) {
        List<HeadingShape> shapes = candidates.stream().map(HeadingCandidate::shape)
                .filter(s -> s != null).toList();
        List<NumberingTemplate> out = new ArrayList<>();
        for (Keyword k : List.of(Keyword.CHAPTER, Keyword.APPENDIX, Keyword.PART, Keyword.ARTICLE, Keyword.SECTION)) {
            NumberingTemplate t = keyword(k, shapes);
            if (t != null) {
                out.add(t);
            }
        }
        int dash = maxParts(shapes, s -> new ChapterDash(8).covers(s), 1);
        if (dash > 0) {
            out.add(new ChapterDash(Math.min(MAX_PARTS, dash)));
        }
        int lettered = maxParts(shapes, s -> new LetterDash(8).covers(s), 1);
        if (lettered > 0) {
            out.add(new LetterDash(Math.max(2, Math.min(MAX_PARTS, lettered))));
        }
        NumberingTemplate decimal = decimal(candidates, shapes);
        if (decimal != null) {
            out.add(decimal);
        }
        out.add(new Parenthesized(true));
        out.add(new Parenthesized(false));
        return out;
    }

    /** A keyword's template: the number kinds that follow it, its case, and the 0-for-O misreading. */
    private static @Nullable NumberingTemplate keyword(Keyword k, List<HeadingShape> shapes) {
        List<HeadingShape> mine = shapes.stream().filter(s -> s.keyword() == k).toList();
        if (mine.isEmpty()) {
            return null;
        }
        Set<String> numbers = new LinkedHashSet<>();
        mine.forEach(s -> numbers.add(s.code()));
        boolean zeroAsO = k == Keyword.APPENDIX && numbers.contains("L")
                && mine.stream().anyMatch(s -> "0".equals(s.number()));
        if (zeroAsO && mine.stream().filter(s -> "N".equals(s.code())).allMatch(s -> "0".equals(s.number()))) {
            numbers.remove("N"); // the only digit is the misread O
        }
        Set<KeywordCase> cases = EnumSet.noneOf(KeywordCase.class);
        mine.forEach(s -> cases.add(s.keywordCase()));
        return new KeywordNumber(k, numbers, cases.size() == 1 ? cases.iterator().next() : null, zeroAsO);
    }

    /**
     * Decimal numbering: the deepest level, and whether single numbers are headings, which they are
     * when they count up ("1 Scope", "2 Wiring"); otherwise only numbers of two or more parts are.
     */
    private static @Nullable NumberingTemplate decimal(List<HeadingCandidate> candidates, List<HeadingShape> shapes) {
        Decimal probe = new Decimal(1, 8);
        int max = shapes.stream().filter(probe::covers).mapToInt(s -> s.parts().size()).max().orElse(0);
        if (max == 0) {
            return null;
        }
        int maxParts = Math.min(MAX_PARTS, max);
        if (maxParts == 1) {
            return new Decimal(1, 1);
        }
        boolean singlesCount = SequenceShare.of(new Decimal(1, 1), candidates).share() >= MIN_SEQUENCE_SHARE;
        return new Decimal(singlesCount ? 1 : 2, maxParts);
    }

    /** The most parts after the first token among the shapes the probe covers; 0 when none. */
    private static int maxParts(List<HeadingShape> shapes, Predicate<HeadingShape> covers, int skip) {
        return shapes.stream().filter(covers).mapToInt(s -> s.parts().size() - skip).max().orElse(0);
    }

    // ---------------------------------------------------------------- options

    private static RuleOption option(Kept k, boolean section) {
        NumberingTemplate t = k.template();
        long inParagraphs = k.matches().stream().filter(c -> c.source() == ExtractionProfile.Source.PARAGRAPH).count();
        double paragraphShare = (double) inParagraphs / k.matches().size();
        List<Integer> depths = switch (t) {
            case KeywordNumber kw -> List.of(kw.defaultDepth());
            // One level below the keyword above them: chapter 1, or section 2.
            case ChapterDash cd -> section ? List.of(2, 1) : List.of(1, 2);
            case LetterDash ld -> section ? List.of(2, 1) : List.of(1, 2);
            case Decimal d -> List.of(0, 1);
            case Parenthesized p -> List.of(3, 2, 4);
        };
        return new RuleOption(t, paragraphShare >= PARAGRAPH_SHARE, depths, k.matches().size(), k.support(),
                k.sequenceShare(), paragraphShare, examples(k.matches()));
    }

    /**
     * Titles shaped as a bare number that do not count up, unless a kept decimal rule already takes
     * single numbers as headings.
     */
    private static @Nullable BodyTitles bodyTitles(List<HeadingCandidate> candidates, List<Kept> kept, double minSupport) {
        boolean singlesAreHeadings = kept.stream().anyMatch(k -> k.template() instanceof Decimal d && d.minParts() == 1);
        if (singlesAreHeadings) {
            return null;
        }
        List<HeadingCandidate> bare = candidates.stream()
                .filter(c -> c.source() == ExtractionProfile.Source.TITLE && c.shape() != null
                        && c.shape().keyword() == null && BARE.matcher(c.shape().code()).matches())
                .toList();
        if (bare.size() < 2 || (double) bare.size() / candidates.size() < minSupport) {
            return null;
        }
        double share = SequenceShare.of(new Decimal(1, 1), bare).share();
        return share < MIN_SEQUENCE_SHARE ? new BodyTitles(BARE_NUMBER_TITLE, bare.size(), share, examples(bare)) : null;
    }

    /** mil-std's block, with the chapter and appendix headings printed as the family prints them. */
    private static PageLabels pageLabels(List<Kept> kept, double share) {
        return new PageLabels(CHAPTER_KEY, printed(kept, Keyword.CHAPTER) + " {key}",
                printed(kept, Keyword.APPENDIX) + " {key}", share);
    }

    /**
     * The keyword as the family prints it: in capitals when its rule says so or no rule was kept
     * (mil-std's form), otherwise capitalized ("Chapter"), which also stands for a family that mixes
     * cases.
     */
    private static String printed(List<Kept> kept, Keyword keyword) {
        boolean upper = kept.stream()
                .filter(k -> k.template() instanceof KeywordNumber kw && kw.keyword() == keyword)
                .map(k -> ((KeywordNumber) k.template()).printed() == KeywordCase.UPPER)
                .findFirst().orElse(true);
        String word = keyword.name();
        return upper ? word : word.charAt(0) + word.substring(1).toLowerCase(Locale.ROOT);
    }

    /** Up to three matched texts, on one line and cut short, for comments and reports. */
    static List<String> examples(List<HeadingCandidate> matches) {
        return matches.stream().limit(MAX_EXAMPLES)
                .map(c -> {
                    String t = c.text().replaceAll("\\s+", " ").strip();
                    return t.length() > EXAMPLE_CHARS ? t.substring(0, EXAMPLE_CHARS) + "…" : t;
                })
                .toList();
    }
}
