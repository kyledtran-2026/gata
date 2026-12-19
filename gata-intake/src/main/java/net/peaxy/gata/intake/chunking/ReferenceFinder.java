package net.peaxy.gata.intake.chunking;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import net.peaxy.gata.intake.extraction.structure.Caption;
import net.peaxy.gata.intake.extraction.structure.Section;
import net.peaxy.gata.intake.extraction.structure.StructuredDocument;
import net.peaxy.gata.intake.extraction.structure.Unit;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds what a chunk's text points to ("perform paragraph 6-4.2", "see Table 7-8", "Figure FO-45,
 * Sheet 3", "SG818-SZ-MMM-040") and resolves it within the chunk's own document.
 *
 * <p>Pure: built from the structured document, so step 400 and tests use it the same way.
 *
 * <p><b>Tables and figures</b> are found by their label, as {@link Caption} parses one, and
 * resolved to the first table or figure of the document with that label (and sheet, when the
 * reference names one): its section and its first element.
 *
 * <p><b>Sections</b> are numbers such as "6-4.2", "B-3", or "4.2.1". A number is a reference when it
 * follows a cue word ("paragraph", "para.", "section", "see", "refer to", "IAW", "in accordance
 * with", ...), or when it has a dash and is the number of a section of this document, which also
 * catches the second number of "paragraphs 6-4.2 and 6-4.3". Without either, a number is a thread
 * size ("10-32"), a range, or a value, and is not taken. A dotted number without a dash ("2.3")
 * needs a cue, because it is as likely a value ("2.3 mm"). A number after "page" is a page label,
 * not a section. A number inside a table or figure label is that label's. A section's reference to
 * itself is left out.
 *
 * <p><b>Documents</b> are identifiers of the same shape as this document's own printed id: for
 * "SG818-SZ-MMM-030" any "SG818-SZ-MMM-" plus three digits, so a volume names its sibling volumes.
 * They are resolved at read time against the printed ids of the project's documents (the view
 * gata_chunk_reference_targets), so a reference to a volume ingested later resolves without
 * re-chunking.
 */
public final class ReferenceFinder {

    /** What a reference points to (gata_chunk_references.kind). */
    @Catalogued(name = "referenceKind", description = "What a reference in a chunk's text points to.",
            columns = "gata_chunk_references.kind")
    public enum Kind implements CodedValue {

        SECTION("Section",
                "A section number, such as paragraph 6-4.2, resolved within the chunk's document."),
        TABLE("Table",
                "A table by its caption label, such as Table 7-8."),
        FIGURE("Figure",
                "A figure by its caption label and sheet, such as Figure FO-45 Sheet 3."),
        DOCUMENT("Document",
                "Another document by its printed id, such as SG818-SZ-MMM-040, resolved when read.");

        private final String label;
        private final String description;

        Kind(String label, String description) {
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
     * One reference of a chunk.
     *
     * @param label              as stored: "6-4.2", "Table 7-8", "Figure FO-45 Sheet 3", "SG818-SZ-MMM-040"
     * @param targetSectionNo    section of this document it resolves to ({@code StructuredDocument.sections()}
     *                           index, as {@code gata_chunks.section_no}); null when unresolved or a DOCUMENT
     * @param targetElementIndex first MinerU element of the table or figure; null otherwise
     */
    public record Reference(Kind kind, String label, @Nullable Integer targetSectionNo,
                            @Nullable Integer targetElementIndex) {
    }

    private record Target(int sectionNo, @Nullable Integer elementIndex) {
    }

    /** "Table 7-8", "Figure FO-45 (Sheet 3 of 11)", "Fig. 2-1, Sheet 2". */
    private static final Pattern LABEL = Pattern.compile(
            "\\b(?<kind>Tables?|TABLES?|Figures?|FIGURES?|Figs?\\.)\\s+(?<number>(?:[A-Z]{1,2}[-.]?)?\\d+(?:[-.]\\d+)*)"
                    + "(?<sheet>\\s*,?\\s*\\(?\\s*(?i:sheet)\\s+\\d+)?");
    private static final Pattern SHEET_NUMBER = Pattern.compile("(\\d+)\\s*$");
    /** "6-4.2", "B-3", "FP-2", "4.2.1"; not part of a longer token, and a trailing sentence period is not part of it. */
    private static final Pattern NUMBER = Pattern.compile(
            "(?<![\\p{L}\\p{N}.\\-/])(?:[A-Z]{1,2}-\\d{1,3}(?:\\.\\d{1,3}){0,6}|\\d{1,2}-\\d{1,3}(?:\\.\\d{1,3}){0,6}"
                    + "|\\d{1,2}(?:\\.\\d{1,3}){1,6})(?![\\p{L}\\p{N}\\-/]|\\.\\d)");
    /** Words that make the number after them a section reference. */
    private static final Pattern CUE = Pattern.compile(
            "(?i)(?:\\b(?:sub)?paragraphs?|\\bparas?\\.?|\\bsections?|\\bsee|\\brefer\\s+to|\\biaw|\\bin\\s+accordance\\s+with"
                    + "|\\bper|\\bperform|\\bprocedures?\\s+in)\\s*[(\"']?\\s*$");
    /** Words that make the number after them a page label. */
    private static final Pattern PAGE_CUE = Pattern.compile("(?i)\\b(?:pages?|pgs?\\.?|p\\.)\\s*$");
    private static final int CUE_WINDOW = 30;

    private final Map<String, Integer> sections = new HashMap<>();
    private final Map<String, Target> tables = new HashMap<>();
    private final Map<String, Target> figures = new HashMap<>();
    private final @Nullable Pattern documentIds;
    private final @Nullable String ownDocumentId;

    private ReferenceFinder(StructuredDocument doc) {
        List<StructuredDocument.SectionPath> paths = doc.sections();
        for (int no = 0; no < paths.size(); no++) {
            Section s = paths.get(no).section();
            if (s.number() != null) {
                sections.putIfAbsent(s.number().toUpperCase(Locale.ROOT), no);
            }
            for (Unit u : s.units()) {
                Caption caption = switch (u) {
                    case Unit.Table t -> t.caption();
                    case Unit.Figure f -> f.caption();
                    default -> Caption.NONE;
                };
                if (caption.kind() == null || caption.number() == null) {
                    continue;
                }
                Map<String, Target> index = caption.kind() == Caption.Kind.TABLE ? tables : figures;
                Target target = new Target(no, u.refs().isEmpty() ? null : u.refs().getFirst().elementIndex());
                index.putIfAbsent(labelKey(caption.number(), caption.sheet()), target);
                index.putIfAbsent(labelKey(caption.number(), null), target); // the first sheet answers "Figure 2-57"
            }
        }
        this.ownDocumentId = doc.documentId() == null ? null : doc.documentId().strip();
        this.documentIds = ownDocumentId == null ? null : shapeOf(ownDocumentId);
    }

    public static ReferenceFinder of(StructuredDocument doc) {
        return new ReferenceFinder(doc);
    }

    /** The chunk's references, each once, in the order they first appear. */
    public List<Reference> find(String text, int ownSectionNo) {
        Map<String, Reference> found = new LinkedHashMap<>();
        StringBuilder masked = new StringBuilder(text);

        Matcher l = LABEL.matcher(text);
        while (l.find()) {
            boolean table = Character.toUpperCase(l.group("kind").charAt(0)) == 'T';
            Integer sheet = sheet(l.group("sheet"));
            String number = l.group("number");
            String label = (table ? "Table " : "Figure ") + number + (sheet == null ? "" : " Sheet " + sheet);
            Target t = (table ? tables : figures).get(labelKey(number, sheet));
            if (t == null && sheet != null) {
                t = (table ? tables : figures).get(labelKey(number, null));
            }
            Kind kind = table ? Kind.TABLE : Kind.FIGURE;
            found.putIfAbsent(kind + label, new Reference(kind, label, t == null ? null : t.sectionNo(),
                    t == null ? null : t.elementIndex()));
            for (int i = l.start(); i < l.end(); i++) {
                masked.setCharAt(i, ' '); // its number is the label's, not a section's
            }
        }

        if (documentIds != null) {
            Matcher d = documentIds.matcher(masked);
            while (d.find()) {
                String id = d.group();
                if (!id.equalsIgnoreCase(ownDocumentId)) {
                    found.putIfAbsent(Kind.DOCUMENT + id, new Reference(Kind.DOCUMENT, id, null, null));
                }
                for (int i = d.start(); i < d.end(); i++) {
                    masked.setCharAt(i, ' ');
                }
            }
        }

        Matcher n = NUMBER.matcher(masked);
        while (n.find()) {
            String before = masked.substring(Math.max(0, n.start() - CUE_WINDOW), n.start());
            if (PAGE_CUE.matcher(before).find()) {
                continue;
            }
            String number = n.group().toUpperCase(Locale.ROOT);
            Integer target = sections.get(number);
            boolean cued = CUE.matcher(before).find();
            boolean dashed = number.indexOf('-') > 0;
            if (!cued && !(dashed && target != null)) {
                continue;
            }
            if (target != null && target == ownSectionNo) {
                continue;
            }
            found.putIfAbsent(Kind.SECTION + number, new Reference(Kind.SECTION, number, target, null));
        }
        return List.copyOf(found.values());
    }

    /**
     * A pattern for identifiers shaped like {@code id}: each run of letters stays as printed, each
     * run of digits becomes that many digits, separators stay. "SG818-SZ-MMM-030" gives
     * "SG\d{3}-SZ-MMM-\d{3}". Null for an id too short or without both letters and digits to be told
     * apart from ordinary words and numbers.
     */
    static @Nullable Pattern shapeOf(String id) {
        if (id.length() < 6 || id.chars().noneMatch(Character::isDigit) || id.chars().noneMatch(Character::isLetter)
                || id.contains(" ")) {
            return null;
        }
        StringBuilder regex = new StringBuilder("(?<![\\p{L}\\p{N}\\-])");
        Matcher run = Pattern.compile("\\d+|\\p{L}+|.").matcher(id);
        while (run.find()) {
            String r = run.group();
            regex.append(Character.isDigit(r.charAt(0)) ? "\\d{" + r.length() + "}" : Pattern.quote(r));
        }
        return Pattern.compile(regex.append("(?![\\p{L}\\p{N}])").toString());
    }

    private static @Nullable Integer sheet(@Nullable String group) {
        if (group == null) {
            return null;
        }
        Matcher m = SHEET_NUMBER.matcher(group);
        return m.find() ? Integer.valueOf(m.group(1)) : null;
    }

    private static String labelKey(String number, @Nullable Integer sheet) {
        return number.toUpperCase(Locale.ROOT) + (sheet == null ? "" : "#" + sheet);
    }

    /** For tests and diagnostics: how many sections, tables, and figures can be resolved to. */
    List<Integer> indexSizes() {
        return new ArrayList<>(List.of(sections.size(), tables.size(), figures.size()));
    }
}
