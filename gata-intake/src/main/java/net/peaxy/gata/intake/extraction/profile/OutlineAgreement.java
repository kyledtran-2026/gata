package net.peaxy.gata.intake.extraction.profile;

import com.fasterxml.jackson.annotation.JsonProperty;
import net.peaxy.gata.intake.extraction.structure.Section;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.extraction.structure.Unit;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Whether a built structure's top levels match what the document says about itself.
 *
 * <p>{@link ProfileScore} looks at the lowest headings: how much text sits under numbered sections
 * and whether the numbers count up. It cannot see a structure whose chapters are wrong while its
 * sections are right, such as an appendix volume built without its appendix grouping. Two checks
 * against the document's own evidence catch that, and neither depends on the profile being tested:
 *
 * <ul>
 * <li><b>Page labels.</b> A chapter-page label ("6-11", "K-3") names the chapter its page is in.
 *     Each labelled page is checked against the top-level section the structure puts the page in:
 *     the first content of the page decides. Foldout labels (FP-3, FO-12) have a two-letter key and
 *     are not chapter-page labels.</li>
 * <li><b>Table of contents.</b> MinerU marks contents pages as navigation. Each entry that starts
 *     with a number ("6-4.3 PME Installation ...... 6-12") or a keyword and a number ("CHAPTER 6
 *     ...") is a heading the document says it has. An entry counts as found when the structure has a
 *     section with that number; a keyword entry only at the top level, where chapters and appendices
 *     are. List-of-figures and list-of-tables lines start with a word, so they are not entries.</li>
 * </ul>
 *
 * A measure needs at least {@link #MIN_CHECKED} pages or entries; with fewer the document says too
 * little and the measure is null rather than a share of two.
 *
 * @param pageLabels labelled pages checked and agreeing; null when the document has too few
 * @param contents   contents entries checked and found; null when the document has too few
 */
public record OutlineAgreement(@Nullable Measure pageLabels, @Nullable Measure contents) {

    /** Fewest pages or entries a measure is reported for. */
    public static final int MIN_CHECKED = 3;

    public static final OutlineAgreement NONE = new OutlineAgreement(null, null);

    /** "6-11", "K-3", "12-4a": a chapter or appendix key, a dash, a page number. */
    private static final Pattern CHAPTER_PAGE = Pattern.compile("(?<key>[A-Za-z]|\\d{1,3})-\\d{1,4}[A-Za-z]?");
    /** "CHAPTER 6", "APPENDIX K", "SECTION II" at the start of a heading or contents entry. */
    private static final Pattern KEYWORD = Pattern.compile(
            "(?i)^\\s*(?:CHAPTER|APPENDIX|SECTION|PART)\\s+(?<number>[A-Za-z0-9]+(?:[-.][A-Za-z0-9]+)*)\\.?(?:\\s|$)");
    /** "6-4.3 ", "4.2 ", "A-1 ", "7 " at the start of a contents entry. */
    private static final Pattern NUMBER = Pattern.compile(
            "^\\s*(?<number>(?:[A-Za-z]-)?\\d{1,3}(?:[-.]\\d{1,4})*)\\.?(?:\\s|$)");

    /** Checked and agreeing counts of one measure. */
    public record Measure(int checked, int agreed) {

        /** agreed of checked, 0 to 1. */
        @JsonProperty
        public double share() {
            return checked == 0 ? 0 : (double) agreed / checked;
        }
    }

    /** Mean share of the measures present; null when the document has neither. */
    public @Nullable Double overall() {
        if (pageLabels == null && contents == null) {
            return null;
        }
        if (pageLabels == null) {
            return contents.share();
        }
        return contents == null ? pageLabels.share() : (pageLabels.share() + contents.share()) / 2;
    }

    public static OutlineAgreement of(StructuredDocument doc) {
        return new OutlineAgreement(pageLabels(doc), contents(doc));
    }

    /**
     * The number a section is known by, normalized: "6-4.3" for a numbered section, "6" for "CHAPTER 6
     * MAINTENANCE", "K" for an appendix; null for a titled section or the root. Upper case, no trailing period.
     */
    public static @Nullable String numberOf(Section section) {
        if (section.kind() == SectionKind.ROOT) {
            return null;
        }
        if (section.number() != null && !section.number().isBlank()) {
            return normalize(section.number());
        }
        Matcher m = KEYWORD.matcher(section.title());
        return m.find() ? normalize(m.group("number")) : null;
    }

    // ---------------------------------------------------------------- page labels

    private static @Nullable Measure pageLabels(StructuredDocument doc) {
        Map<Integer, String> builtKey = new HashMap<>();
        for (StructuredDocument.SectionPath path : doc.sections()) {
            Section top = path.ancestors().isEmpty() ? path.section() : path.ancestors().getFirst();
            String key = topKey(top);
            for (Unit unit : path.section().units()) {
                if (unit instanceof Unit.Navigation) {
                    continue; // a contents page lists every chapter; it belongs to none of them
                }
                for (ElementRef ref : unit.refs()) {
                    builtKey.putIfAbsent(ref.pageIdx(), key);
                }
            }
        }
        int checked = 0;
        int agreed = 0;
        for (Map.Entry<Integer, String> label : doc.pageLabels().entrySet()) {
            Matcher m = CHAPTER_PAGE.matcher(label.getValue().strip());
            String built = builtKey.get(label.getKey());
            if (!m.matches() || built == null) {
                continue;
            }
            checked++;
            agreed += m.group("key").toUpperCase(Locale.ROOT).equals(built) ? 1 : 0;
        }
        return checked < MIN_CHECKED ? null : new Measure(checked, agreed);
    }

    /** The chapter key of a top-level section: the first part of its number; "" for the root and titled sections. */
    private static String topKey(Section top) {
        String number = numberOf(top);
        return number == null ? "" : number.split("[-.]")[0];
    }

    // ---------------------------------------------------------------- contents

    private record Entry(String number, boolean topLevel) {
    }

    private static @Nullable Measure contents(StructuredDocument doc) {
        Set<Entry> entries = new LinkedHashSet<>(); // contents pages repeat headings across a continuation
        Set<String> topLevel = new HashSet<>();
        Set<String> any = new HashSet<>();
        for (StructuredDocument.SectionPath path : doc.sections()) {
            for (Unit unit : path.section().units()) {
                if (unit instanceof Unit.Navigation nav) {
                    nav.entries().forEach(line -> entry(line).ifPresent(entries::add));
                }
            }
            String number = numberOf(path.section());
            if (number != null) {
                any.add(number);
                if (path.ancestors().isEmpty()) {
                    topLevel.add(number);
                }
            }
        }
        if (entries.size() < MIN_CHECKED) {
            return null;
        }
        int found = 0;
        for (Entry e : entries) {
            found += (e.topLevel() ? topLevel : any).contains(e.number()) ? 1 : 0;
        }
        return new Measure(entries.size(), found);
    }

    private static Optional<Entry> entry(String line) {
        Matcher keyword = KEYWORD.matcher(line);
        if (keyword.find()) {
            return Optional.of(new Entry(normalize(keyword.group("number")), true));
        }
        Matcher number = NUMBER.matcher(line);
        return number.find() ? Optional.of(new Entry(normalize(number.group("number")), false))
                : Optional.empty();
    }

    private static String normalize(String number) {
        String n = number.strip().toUpperCase(Locale.ROOT);
        return n.endsWith(".") ? n.substring(0, n.length() - 1) : n;
    }

    /** For tests: the entries a contents line yields, as "number" or "number (top)". */
    static List<String> parse(String line) {
        return entry(line).map(e -> e.number() + (e.topLevel() ? " (top)" : "")).stream().toList();
    }
}
