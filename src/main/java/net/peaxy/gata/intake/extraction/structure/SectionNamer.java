package net.peaxy.gata.intake.extraction.structure;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Names chapters and appendices whose heading is only a label ("APPENDIX K"), so the
 * breadcrumb of every chunk below says what they are ("APPENDIX K MVI56-DFCM User Manual").
 *
 * <p>Such headings come from two places: an appendix opened from page labels because MinerU missed
 * its heading (appendices J to N of the AWE appendix volume -080), and a heading whose title MinerU
 * never delivered. Bound-in vendor manuals are the common case, and without a name their chunks
 * read "APPENDIX K &gt; Installation &gt; Removal" and compete with every other removal procedure.
 *
 * <p>Names come from, in order of trust:
 *
 * <ol>
 * <li><b>Contents.</b> A contents line for the same label and number in the front matter (outside
 *     any chapter, appendix, or section, so a bound-in manual's own contents is not read), or a
 *     heading elsewhere with the same kind and number and a title, which is what MinerU makes of
 *     a contents line it read as a title. Leaders and page numbers are removed ("APPENDIX K
 *     MVI56-DFCM USER MANUAL ........ K-1"). A label alone on its line takes the next line as its
 *     title.</li>
 * <li><b>Running header.</b> The page header most printed on the
 *     section's pages, when it is on at least {@value #HEADER_MIN_SHARE_PERCENT}% of them and on
 *     at least {@value #HEADER_MIN_PAGES} pages, and is not the document's own header: not the
 *     document id, and not printed on more than half of all pages.</li>
 * </ol>
 *
 * <p>Incoming references ("see the MVI56-DFCM User Manual, Appendix K") are a third source once
 * references are stored (chunk-quality plan, step 2).
 *
 * <p>Sections ("SECTION II") are not named: their numbers restart in every chapter, so a contents
 * line cannot be matched to one. Only titles change: the heading becomes the label and the name,
 * so the number, kind, depth, and section order are untouched, and a title that already has words
 * after the label is never replaced.
 */
public final class SectionNamer {

    static final int MAX_NAME_LENGTH = 150;
    static final int HEADER_MIN_SHARE_PERCENT = 30;
    static final int HEADER_MIN_PAGES = 2;
    /** A header on more than this share of all pages is the document's running head, not a part's. */
    static final double DOCUMENT_HEADER_SHARE = 0.5;

    /** "APPENDIX K", "Chapter 6.", then the rest of the line. */
    private static final Pattern LABEL = Pattern.compile(
            "^(?<kind>CHAPTER|APPENDIX)\\s+(?<number>[A-Z0-9]{1,4})\\b\\.?[\\s.:\\-–—]*(?<rest>.*)$",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    /**
     * A page reference at the end of a contents line: a chapter page label ("K-1", "6-11") after a
     * space, or any page number after leaders. A bare number after a single space is kept, because
     * it can be part of the name ("ControlLogix 5580").
     */
    private static final Pattern TRAILING_PAGE = Pattern.compile(
            "(?:[\\s.·…_]{2,}(?:[A-Z]{1,2}-)?\\d{1,4}(?:-\\d{1,4})?|\\s+(?:[A-Z]{1,2}|\\d{1,2})-\\d{1,4})$");
    private static final Pattern TRAILING_LEADERS = Pattern.compile("[\\s.·…_:\\-–—]+$");
    /** A page number at either end of a running header ("12  MVI56-DFCM ..." or "... User Manual  K-3"). */
    private static final Pattern HEADER_PAGE = Pattern.compile(
            "^(?:[A-Z]{1,2}-)?\\d{1,4}\\s+|\\s+(?:[A-Z]{1,2}-)?\\d{1,4}$");
    private static final Pattern LETTERS = Pattern.compile("\\p{L}.*\\p{L}.*\\p{L}", Pattern.DOTALL);
    private static final Pattern SPACES = Pattern.compile("\\s+");

    public enum Source {
        CONTENTS,
        RUNNING_HEADER
    }

    /** One section named: its heading before and after. */
    public record Naming(SectionKind kind, String number, String before, String after, Source source) {

        public String message() {
            return "\"" + before + "\" named \"" + after + "\" from the "
                    + (source == Source.CONTENTS ? "contents" : "running header");
        }
    }

    public record Result(Section root, List<Naming> namings) {

        public Result {
            namings = List.copyOf(namings);
        }
    }

    private final Map<String, String> contents = new LinkedHashMap<>();
    private final Map<Integer, List<String>> headersByPage;
    private final Set<String> documentHeaders;
    private final List<Naming> namings = new ArrayList<>();

    private SectionNamer(Map<Integer, List<String>> headersByPage, @Nullable String documentId) {
        this.headersByPage = headersByPage;
        this.documentHeaders = documentHeaders(headersByPage, documentId);
    }

    /**
     * @param headersByPage page header texts by 0-based page, cleaned; a page may print several
     * @param documentId    the document's id from its page headers, if found
     */
    public static Result name(Section root, Map<Integer, List<String>> headersByPage, @Nullable String documentId) {
        SectionNamer n = new SectionNamer(headersByPage, documentId);
        n.readFrontMatter(root);
        n.readHeadings(root);
        Section named = n.rename(root);
        return new Result(named, n.namings);
    }

    // ---------------------------------------------------------------- contents

    /** Contents lines outside any chapter, appendix, or section: the volume's own front matter. */
    private void readFrontMatter(Section s) {
        if (s.kind().structural()) {
            return;
        }
        List<String> lines = new ArrayList<>();
        for (Unit u : s.units()) {
            switch (u) {
                case Unit.Navigation n -> lines.addAll(n.entries());
                case Unit.Prose p -> lines.addAll(List.of(p.text().split("\n")));
                case Unit.ListUnit l -> lines.addAll(l.items());
                default -> {
                }
            }
        }
        readLines(lines);
        s.children().forEach(this::readFrontMatter);
    }

    private void readLines(List<String> lines) {
        for (int i = 0; i < lines.size(); i++) {
            Matcher m = LABEL.matcher(lines.get(i).strip());
            if (!m.matches()) {
                continue;
            }
            String name = cleanContentsName(m.group("rest"));
            // "APPENDIX K" on one line and its title on the next.
            if (name == null && i + 1 < lines.size() && !LABEL.matcher(lines.get(i + 1).strip()).matches()) {
                name = cleanContentsName(lines.get(i + 1));
            }
            if (name != null) {
                contents.putIfAbsent(key(m.group("kind"), m.group("number")), name);
            }
        }
    }

    /** A heading with the same kind and number and a title: a contents line MinerU read as a title. */
    private void readHeadings(Section s) {
        if (isLabelled(s) && !bare(s)) {
            Matcher m = LABEL.matcher(s.title().strip());
            if (m.matches()) {
                String name = cleanContentsName(m.group("rest"));
                if (name != null) {
                    contents.putIfAbsent(key(s.kind().name(), s.number()), name);
                }
            }
        }
        s.children().forEach(this::readHeadings);
    }

    /** The title part of a contents line without leaders and page reference; null when nothing usable is left. */
    static @Nullable String cleanContentsName(String rest) {
        String name = SPACES.matcher(rest).replaceAll(" ").strip();
        for (int i = 0; i < 3; i++) {
            String before = name;
            name = TRAILING_PAGE.matcher(name).replaceFirst("");
            name = TRAILING_LEADERS.matcher(name).replaceFirst("").strip();
            if (name.equals(before)) {
                break;
            }
        }
        return usable(name) ? name : null;
    }

    // ---------------------------------------------------------------- running headers

    /** Headers printed on more than half of all pages, and the document id: the volume's own heads. */
    private static Set<String> documentHeaders(Map<Integer, List<String>> headersByPage, @Nullable String documentId) {
        Map<String, Integer> pages = new HashMap<>();
        headersByPage.values().forEach(hs -> distinct(hs).forEach(h -> pages.merge(h, 1, Integer::sum)));
        Set<String> out = new TreeSet<>();
        pages.forEach((h, n) -> {
            if (n > headersByPage.size() * DOCUMENT_HEADER_SHARE) {
                out.add(h);
            }
        });
        if (documentId != null) {
            out.add(normalizeHeader(documentId));
        }
        return out;
    }

    /** A page's headers without page numbers, so "User Manual 12" and "User Manual 13" count as one. */
    private static Set<String> distinct(List<String> headers) {
        Set<String> out = new TreeSet<>();
        headers.forEach(h -> out.add(normalizeHeader(h)));
        out.remove("");
        return out;
    }

    static String normalizeHeader(String header) {
        return HEADER_PAGE.matcher(SPACES.matcher(header).replaceAll(" ").strip()).replaceAll("").strip();
    }

    private @Nullable String runningHeader(Section s) {
        Set<Integer> pages = new TreeSet<>();
        pages(s, pages);
        if (pages.isEmpty()) {
            return null;
        }
        // Counted without page numbers; named as printed when every page prints the same text, so a
        // number that belongs to the name ("ControlLogix 5580") is kept and one that counts pages is not.
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, Set<String>> printed = new HashMap<>();
        for (int page : pages) {
            Set<String> seen = new TreeSet<>();
            for (String raw : headersByPage.getOrDefault(page, List.of())) {
                String h = normalizeHeader(raw);
                if (h.isEmpty() || documentHeaders.contains(h) || !seen.add(h)) {
                    continue;
                }
                counts.merge(h, 1, Integer::sum);
                printed.computeIfAbsent(h, k -> new TreeSet<>()).add(SPACES.matcher(raw).replaceAll(" ").strip());
            }
        }
        int needed = Math.max(HEADER_MIN_PAGES, (int) Math.ceil(pages.size() * HEADER_MIN_SHARE_PERCENT / 100.0));
        return counts.entrySet().stream()
                .filter(e -> e.getValue() >= needed)
                .max(Map.Entry.comparingByValue())
                .map(e -> printed.get(e.getKey()).size() == 1 ? printed.get(e.getKey()).iterator().next() : e.getKey())
                .filter(SectionNamer::usable)
                .filter(h -> !LABEL.matcher(h).matches())
                .orElse(null);
    }

    private static void pages(Section s, Set<Integer> out) {
        s.units().forEach(u -> u.refs().forEach(r -> out.add(r.pageIdx())));
        s.children().forEach(c -> pages(c, out));
    }

    // ---------------------------------------------------------------- renaming

    private Section rename(Section s) {
        String title = s.title();
        if (isLabelled(s) && bare(s)) {
            String name = contents.get(key(s.kind().name(), s.number()));
            Source source = Source.CONTENTS;
            if (name == null) {
                name = runningHeader(s);
                source = Source.RUNNING_HEADER;
            }
            if (name != null) {
                Matcher label = LABEL.matcher(s.title().strip());
                title = (label.matches() ? label.group("kind") + " " + label.group("number") : s.title().strip()) + " " + name;
                namings.add(new Naming(s.kind(), s.number(), s.title(), title, source));
            }
        }
        List<Section> children = new ArrayList<>(s.children().size());
        boolean changed = !title.equals(s.title());
        for (Section c : s.children()) {
            Section r = rename(c);
            changed |= r != c;
            children.add(r);
        }
        return changed ? new Section(s.kind(), s.number(), title, s.depth(), s.synthetic(), s.units(), children) : s;
    }

    private static boolean isLabelled(Section s) {
        return s.number() != null && (s.kind() == SectionKind.CHAPTER || s.kind() == SectionKind.APPENDIX);
    }

    /** "APPENDIX K" and nothing more. */
    static boolean bare(Section s) {
        Matcher m = LABEL.matcher(s.title().strip());
        return m.matches() && cleanContentsName(m.group("rest")) == null;
    }

    private static String key(String kind, @Nullable String number) {
        String n = number == null ? "" : number.toUpperCase(Locale.ROOT);
        if (!n.isEmpty() && n.chars().allMatch(Character::isDigit)) {
            n = String.valueOf(Integer.parseInt(n)); // "06" is chapter 6
        }
        return kind.toUpperCase(Locale.ROOT) + " " + n;
    }

    private static boolean usable(String name) {
        return !name.isEmpty() && name.length() <= MAX_NAME_LENGTH && LETTERS.matcher(name).find();
    }
}
