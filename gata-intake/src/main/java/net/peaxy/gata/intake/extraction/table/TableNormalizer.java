package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.structure.Unit;
import net.peaxy.gata.intake.extraction.table.NormalizedTable.Row;
import net.peaxy.gata.intake.extraction.table.NormalizedTable.TableIssue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Turns a real table's pages, as MinerU delivered them, into a {@link NormalizedTable}.
 *
 * <p>It works on each page's own grid ({@link Unit.TablePart#grid()}), not on the joined grid,
 * because every repair here depends on where a page ends:
 *
 * <ol>
 * <li><b>Header.</b> The first row of the first page is the header. Following rows join it while
 *     the row before has empty cells (a column-spanning group heading such as "TORQUE" over "IN-LB"
 *     and "N·M") and the row itself looks like a heading: no cell with three or more digits, which
 *     part numbers, NSNs, and values have, and none longer than {@value #MAX_HEADING_LENGTH}
 *     characters, which is a sentence of the data, such as a description. A row of one text
 *     spanning the width ends the header unless labels follow it: it is a group row of the data
 *     ("JOG/DISPATCH" over the indicators of that group). A caller that knows better, such as the
 *     table description model, passes the header row count instead.
 *     <p>Two kinds of header row title the table instead of naming columns, and are kept as
 *     {@link NormalizedTable#titles()}:
 *     <ul>
 *     <li>a row of one text spanning the whole width ("Load (pounds)", "Examples:", a form's
 *         heading) above the first header row, or between two header rows when labels follow it.
 *         Prefixed to every column it would make all names alike. Below the header, such a row is
 *         a group row of the data ("Supervisor Access Level") and stays a row.</li>
 *     <li>a first row with two or more data cells and a description, followed by a row of short
 *         labels, as in a PLC module table: "Rack 0 Slot 5 | 1756-ENBT | 13173-ENBT | 1756
 *         ControlLogix Ethernet /IP Module | ..." over "Connection Point | I/O Address | ...". The
 *         first row says which module the table is about; the labels name the columns. In a
 *         two-row table without the label row, the second row is the only data and the columns
 *         are numbered.</li>
 *     </ul>
 *     Column names that come out the same are numbered ("MOTOR PIN TO ROD PIN (2)"), so every value of
 *     a row can be told apart, and names the document family prints run together are written out
 *     as the extraction profile says ({@code tables.columnNames}).
 *     <p>A cell longer than {@value #MAX_HEADER_CELL} characters in a header row that names columns,
 *     or in a spanning title row, is several headings MinerU fused into one cell ("ELEV HATCH TYPE
 *     LOCATIONLS1IN TRUNK 4THDK..."), and is reported as {@link TableIssue.CollapsedHeader}: column
 *     headings and titles are short, and when MinerU loses a header this way it usually misreads
 *     the cells under it too, so the table is marked unreliable for re-extraction rather than
 *     repaired here. A first row identifying the subject is not checked: its description is data
 *     and may be long.</li>
 * <li><b>Repeats.</b> Any later row equal to a header row is dropped: tables reprint their header on
 *     every page, and MinerU keeps it. At the top of a later page a row also counts as a reprint when
 *     its filled cells line up with a header row's and at least three in four of them match within
 *     two edits, because OCR garbles header text ("2PART NUMBER") on one page and not the next. When
 *     the header is one row and the reprints agree on a column's text where the first page differs,
 *     the reprints name the column. So is a single-text row at the top of a later page that says
 *     the table continues ("Table 7-1 (Continued)"), and any empty row.</li>
 * <li><b>Columns.</b> A column that is empty in every row of its page is a spacer MinerU inserted
 *     where ruling lines did not line up, and is removed: always on the first page, which sets the
 *     width, and on a later page when that brings it to the first page's width. A page whose width
 *     still differs is kept with its own width and reported.
 *     It is not padded: shifted values in a parts list are worse than a table marked unreliable.</li>
 * <li><b>Page breaks.</b> At the top of each later page, a first row with an empty first column and
 *     at most half its cells filled is the rest of the previous row, cut by the page break, and is
 *     appended to it. Rows with an empty first column and most cells filled sit under a merged cell
 *     begun on the previous page, so the first column is carried down. Both are reported.</li>
 * </ol>
 *
 * <p>When MinerU merged several pages into the first part (table merging on), the first part's
 * rows get no page: only the table's page range is known. GATA runs MinerU with
 * MINERU_TABLE_MERGE_ENABLE=0, so this applies to runs parsed with merging on.
 */
public final class TableNormalizer {

    /** At most this many header rows are recognized without being told. */
    static final int MAX_HEADER_ROWS = 3;
    /** A cell with this many digits is data (part number, NSN, value), not a heading. */
    static final int DATA_DIGITS = 3;
    /** Header cells this many edits apart are the same heading, as OCR spells it. */
    static final int MAX_EDITS = 2;
    /** {@link #withoutSpacers} target meaning any column count. */
    static final int ANY_WIDTH = -1;
    /** A title row spans at least this many columns; in a two-column table one empty cell is ordinary. */
    static final int MIN_TITLE_WIDTH = 3;
    /** Cells of a label row are at most this long; longer text is a value or a sentence. */
    static final int MAX_LABEL_LENGTH = 30;
    /**
     * A header cell longer than this is fused headings, not one heading. The longest real headings
     * in the AWE manuals are about 60 characters ("SYSTEM FAULT HISTORY 5FAULT DESCRIPTION / FLT #");
     * fused ones are 200 and more.
     */
    static final int MAX_HEADER_CELL = 120;
    /**
     * Cells of a header row below the first are at most this long. Longer is a sentence of the data,
     * as in Table 2-22 of SG818-SZ-MMM-010, where a description would otherwise join the header.
     */
    static final int MAX_HEADING_LENGTH = 60;

    private static final Pattern CONTINUED = Pattern.compile(
            "(?i)\\b(?:continued|cont'?d|con\\s?'?\\s?t)\\b");
    private static final Pattern NON_WORD = Pattern.compile("\\W+");

    private TableNormalizer() {
    }

    /** Normalizes with the header found from the first page and the columns as printed. */
    public static NormalizedTable normalize(Unit.Table table) {
        return normalize(table, -1, Map.of());
    }

    /** @param headerRows how many leading rows of the first page are the header; negative to find out */
    public static NormalizedTable normalize(Unit.Table table, int headerRows) {
        return normalize(table, headerRows, Map.of());
    }

    /**
     * @param headerRows  how many leading rows of the first page are the header; negative to find out
     * @param columnNames column names as printed mapped to the names to use, from the extraction
     *                    profile; matched ignoring case, spacing, and punctuation
     */
    public static NormalizedTable normalize(Unit.Table table, int headerRows, Map<String, String> columnNames) {
        List<Unit.TablePart> parts = table.parts();
        int firstPage = table.firstPage();
        int lastPage = table.lastPage();
        Unit.TablePart first = parts.stream().filter(p -> !p.grid().isEmpty()).findFirst().orElse(null);
        if (first == null) {
            return new NormalizedTable(List.of(), List.of(), List.of(), firstPage, lastPage, 0, List.of());
        }
        boolean merged = parts.stream().anyMatch(p -> p.status() == Unit.TablePart.Status.MERGED_INTO_FIRST);

        List<List<String>> firstRows = first.grid().rows();
        int width = first.grid().columnCount();
        List<List<String>> trimmed = withoutSpacers(firstRows, ANY_WIDTH);
        if (trimmed != firstRows) {
            firstRows = trimmed; // the first page's spacers would otherwise set the width every page is held to
            width = trimmed.getFirst().size();
        }
        Header layout = headerRows >= 0 ? Header.plain(Math.min(headerRows, firstRows.size())) : header(firstRows);
        int headerCount = layout.rows();
        List<List<String>> header = firstRows.subList(0, headerCount);
        List<List<String>> naming = layout.naming(header); // the header rows that name columns
        Set<List<String>> headerKeys = new LinkedHashSet<>();
        header.forEach(h -> headerKeys.add(key(h)));

        List<List<String>> rows = new ArrayList<>(); // mutable rows, so page-break repairs can extend the previous one
        List<Integer> pages = new ArrayList<>();
        List<TableIssue> issues = new ArrayList<>(collapsedHeader(header, layout.titles(), first.ref().pageIdx()));
        int removed = 0;
        List<List<String>> reprints = new ArrayList<>(); // header reprints, to correct a garbled first header

        for (Unit.TablePart part : parts) {
            if (part.grid().isEmpty()) {
                continue;
            }
            int page = part.ref().pageIdx();
            boolean firstPart = part == first;
            List<List<String>> gridRows = firstPart ? firstRows : withoutSpacers(part.grid().rows(), width);
            int found = gridRows.isEmpty() ? width : gridRows.getFirst().size();
            if (found != width) {
                issues.add(new TableIssue.ColumnMismatch(page, width, found));
            }
            List<List<String>> pageRows = firstPart ? firstRows.subList(headerCount, firstRows.size()) : gridRows;
            boolean atTop = !firstPart; // still at the first data row of a continuation page
            boolean carrying = false;   // rows at the top of this page are still under a carried merged cell
            for (List<String> cells : pageRows) {
                if (blank(cells) || headerKeys.contains(key(cells))
                        || (atTop && rows.size() > 0 && banner(cells))) {
                    removed++;
                    continue;
                }
                if (atTop && naming.stream().anyMatch(h -> reprint(h, cells))) {
                    if (cells.size() == width) {
                        reprints.add(cells);
                    }
                    removed++;
                    continue;
                }
                List<String> row = new ArrayList<>(cells);
                if (!firstPart && !rows.isEmpty() && cells.getFirst().isBlank()) {
                    List<String> previous = rows.getLast();
                    if (atTop && filled(cells) * 2 <= cells.size()) {
                        appendTo(previous, cells);
                        issues.add(new TableIssue.SplitRowJoined(page, rows.size()));
                        atTop = false;
                        continue;
                    }
                    if (atTop || carrying) {
                        row.set(0, previous.getFirst());
                        issues.add(new TableIssue.GroupValueCarried(page, rows.size() + 1, 0));
                        carrying = true;
                    }
                } else {
                    carrying = false;
                }
                atTop = false;
                rows.add(row);
                pages.add(merged && firstPart ? null : page);
            }
        }

        List<Row> out = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            out.add(new Row(i + 1, rows.get(i), pages.get(i)));
        }
        List<List<String>> named = naming.size() == 1 && !reprints.isEmpty()
                ? List.of(corrected(naming.getFirst(), reprints)) : naming;
        List<String> columns = unique(renamed(columns(named, width), columnNames));
        return new NormalizedTable(columns, header, layout.titles(header), out, firstPage, lastPage, removed, issues);
    }

    // ---------------------------------------------------------------- header

    /**
     * One {@link TableIssue.CollapsedHeader} per column with a cell longer than
     * {@value #MAX_HEADER_CELL} characters in a header row that names columns or in a spanning
     * title row. Spanning title rows are checked because a fused header has its first cell filled
     * and the rest empty, which is what a title row looks like. A title row that identifies the
     * subject (a PLC module's slot, part numbers, and description) is skipped: its long cell is a
     * description, not headings.
     *
     * @param titles positions of the title rows among the header rows
     */
    static List<TableIssue> collapsedHeader(List<List<String>> header, Set<Integer> titles, int pageIdx) {
        List<TableIssue> out = new ArrayList<>();
        Set<Integer> reported = new LinkedHashSet<>();
        for (int r = 0; r < header.size(); r++) {
            List<String> row = header.get(r);
            if (titles.contains(r) && !titleRow(row)) {
                continue; // an identifying row: data about the subject
            }
            for (int c = 0; c < row.size(); c++) {
                int length = row.get(c).strip().length();
                if (length > MAX_HEADER_CELL && reported.add(c)) {
                    out.add(new TableIssue.CollapsedHeader(pageIdx, c, length));
                }
            }
        }
        return out;
    }

    /**
     * Which leading rows of the first page are the header, and which of those title the table.
     *
     * @param rows   how many leading rows are the header, titles included
     * @param titles positions of the title rows among them
     */
    record Header(int rows, Set<Integer> titles) {

        static Header plain(int rows) {
            return new Header(rows, Set.of());
        }

        /** The header rows that name columns. */
        List<List<String>> naming(List<List<String>> header) {
            List<List<String>> out = new ArrayList<>();
            for (int r = 0; r < header.size(); r++) {
                if (!titles.contains(r)) {
                    out.add(header.get(r));
                }
            }
            return out;
        }

        /** Each title row as one text: its distinct cells in order. */
        List<String> titles(List<List<String>> header) {
            return titles.stream().sorted()
                    .map(r -> String.join(" ", header.get(r).stream().filter(c -> !c.isBlank()).distinct().toList()))
                    .toList();
        }
    }

    static Header header(List<List<String>> rows) {
        if (rows.size() < 2) {
            return Header.plain(rows.size()); // a lone row is a header with no data, not data with no header
        }
        Set<Integer> titles = new LinkedHashSet<>();
        int r = 0;
        while (r < rows.size() - 1 && titleRow(rows.get(r))) {
            titles.add(r++);
        }
        if (r == 0 && identifying(rows.getFirst())) {
            if (labelRow(rows.get(1)) && rows.size() > 2) {
                titles.add(r++); // the label row below names the columns
            } else if (rows.size() == 2) {
                return new Header(1, Set.of(0)); // one identifying row over one row of values: no header
            }
        }
        if (r >= rows.size() - 1) {
            return new Header(r, titles); // titles over a single row: that row is data
        }
        int named = 1; // row r is the first header row
        r++;
        while (r < rows.size() - 1 && named < MAX_HEADER_ROWS) {
            List<String> row = rows.get(r);
            if (titleRow(row) && hasEmptyCell(rows.get(r - 1)) && labelRow(rows.get(r + 1))) {
                // A heading over the labels below it, between two header rows ("Max allowable offset
                // (inches)" between the loads and "XX | YY"). Without labels below, a spanning row
                // under the header is a group row of the data ("Supervisor Access Level").
                titles.add(r);
                named++;
                r += 2;
            } else if (titleRow(row)) {
                break; // a group row of the data ("JOG/DISPATCH" over that group's indicators)
            } else if (hasEmptyCell(rows.get(r - 1)) && headingLike(row)
                    && row.stream().allMatch(c -> c.strip().length() <= MAX_HEADING_LENGTH)) {
                named++;
                r++;
            } else {
                break;
            }
        }
        return new Header(r, titles);
    }

    /** One text spanning the whole row: MinerU fills the first cell of a colspan and leaves the rest empty. */
    static boolean titleRow(List<String> row) {
        return row.size() >= MIN_TITLE_WIDTH && !row.getFirst().isBlank()
                && row.stream().skip(1).allMatch(String::isBlank);
    }

    /** Short heading-like texts in at least two cells, as column headings are. */
    static boolean labelRow(List<String> row) {
        return headingLike(row) && filled(row) >= 2 && row.stream().allMatch(c -> c.strip().length() <= MAX_LABEL_LENGTH);
    }

    /**
     * A first row that says what the table is about rather than naming columns: two or more data
     * cells (part numbers) and a text longer than a label (the module's description). A row of
     * short identifiers is a header of identifiers, as on an actuator status screen.
     */
    static boolean identifying(List<String> row) {
        long data = row.stream().filter(c -> c.chars().filter(Character::isDigit).count() >= DATA_DIGITS).count();
        return data >= 2 && row.stream().anyMatch(c -> c.strip().length() > MAX_LABEL_LENGTH);
    }

    private static boolean headingLike(List<String> row) {
        return row.stream().noneMatch(c -> c.chars().filter(Character::isDigit).count() >= DATA_DIGITS);
    }

    private static boolean hasEmptyCell(List<String> row) {
        return row.stream().anyMatch(String::isBlank);
    }

    /**
     * One name per column from all header rows, top to bottom. An empty cell in a header row takes
     * the text to its left within the same row, because MinerU leaves the cells a colspan covers
     * empty; the same text twice in a column is named once ("ITEM", not "ITEM / ITEM", for a
     * rowspan, which MinerU repeats into each row).
     */
    static List<String> columns(List<List<String>> header, int width) {
        List<List<String>> filled = header.stream().map(TableNormalizer::spanLeft).toList();
        List<String> names = new ArrayList<>(width);
        for (int c = 0; c < width; c++) {
            Set<String> parts = new LinkedHashSet<>();
            for (List<String> row : filled) {
                if (c < row.size() && !row.get(c).isBlank()) {
                    parts.add(row.get(c));
                }
            }
            names.add(parts.isEmpty() ? "Column " + (c + 1) : String.join(" / ", parts));
        }
        return names;
    }

    /**
     * Each name, or each part of a "GROUP / NAME" name, replaced by the profile's name for it.
     * Matched by {@link #key(String)}, so "FIGURE&INDEXNUMBER" and "Figure & Index Number" are one entry.
     */
    static List<String> renamed(List<String> names, Map<String, String> columnNames) {
        if (columnNames.isEmpty()) {
            return names;
        }
        Map<String, String> byKey = new HashMap<>();
        columnNames.forEach((printed, name) -> byKey.put(key(printed), name));
        return names.stream()
                .map(n -> Arrays.stream(n.split(" / "))
                        .map(part -> byKey.getOrDefault(key(part), part))
                        .collect(Collectors.joining(" / ")))
                .toList();
    }

    /** Names that occur more than once get their occurrence number from the second on: "PIN", "PIN (2)". */
    static List<String> unique(List<String> names) {
        Map<String, Integer> seen = new HashMap<>();
        List<String> out = new ArrayList<>(names.size());
        for (String n : names) {
            int count = seen.merge(n, 1, Integer::sum);
            out.add(count == 1 ? n : n + " (" + count + ")");
        }
        return out;
    }

    private static List<String> spanLeft(List<String> row) {
        List<String> out = new ArrayList<>(row);
        for (int c = 1; c < out.size(); c++) {
            if (out.get(c).isBlank()) {
                out.set(c, out.get(c - 1));
            }
        }
        return out;
    }

    /**
     * Whether a row at the top of a later page is the header reprinted with OCR differences. The
     * filled cells are compared in order, so empty spacer columns on one page do not matter, and the
     * row must look like a heading so a data row is never dropped.
     */
    static boolean reprint(List<String> header, List<String> row) {
        List<String> h = header.stream().filter(c -> !c.isBlank()).map(TableNormalizer::key).toList();
        List<String> r = row.stream().filter(c -> !c.isBlank()).map(TableNormalizer::key).toList();
        if (h.size() < 2 || h.size() != r.size() || !headingLike(row)) {
            return false;
        }
        int same = 0;
        for (int i = 0; i < h.size(); i++) {
            if (editDistance(h.get(i), r.get(i), MAX_EDITS) <= MAX_EDITS) {
                same++;
            }
        }
        return same * 4 >= h.size() * 3;
    }

    /** Each column takes the text most reprints agree on, when that differs from the first page's. */
    static List<String> corrected(List<String> header, List<List<String>> reprints) {
        List<String> out = new ArrayList<>(header);
        for (int c = 0; c < out.size(); c++) {
            int col = c;
            Map<String, List<String>> byKey = new HashMap<>();
            reprints.forEach(r -> byKey.computeIfAbsent(key(r.get(col)), k -> new ArrayList<>()).add(r.get(col)));
            byKey.entrySet().stream()
                    .filter(e -> e.getValue().size() * 2 > reprints.size() && !e.getKey().isEmpty())
                    .filter(e -> !e.getKey().equals(key(header.get(col))))
                    .findFirst()
                    .ifPresent(e -> out.set(col, e.getValue().getFirst()));
        }
        return out;
    }

    /** Levenshtein distance, stopping early once it exceeds {@code limit}. */
    static int editDistance(String a, String b, int limit) {
        if (Math.abs(a.length() - b.length()) > limit) {
            return limit + 1;
        }
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            int best = cur[0];
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
                best = Math.min(best, cur[j]);
            }
            if (best > limit) {
                return limit + 1;
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return prev[b.length()];
    }

    /**
     * The rows without the columns that are empty in all of them, or the rows unchanged when there
     * are none or when removing them does not give {@code target} columns.
     *
     * @param target the column count the result must have; {@link #ANY_WIDTH} for any
     */
    static List<List<String>> withoutSpacers(List<List<String>> rows, int target) {
        int columns = rows.stream().mapToInt(List::size).max().orElse(0);
        if (columns == target) {
            return rows;
        }
        List<Integer> keep = new ArrayList<>();
        for (int c = 0; c < columns; c++) {
            int col = c;
            if (rows.stream().anyMatch(r -> col < r.size() && !r.get(col).isBlank())) {
                keep.add(c);
            }
        }
        if (keep.isEmpty() || keep.size() == columns || (target != ANY_WIDTH && keep.size() != target)) {
            return rows;
        }
        return rows.stream()
                .map(r -> keep.stream().map(c -> c < r.size() ? r.get(c) : "").toList())
                .toList();
    }

    // ---------------------------------------------------------------- rows

    /** A row with one text, such as "Table 7-1 Parts (Continued)" spanning the whole table. */
    private static boolean banner(List<String> cells) {
        List<String> texts = cells.stream().filter(c -> !c.isBlank()).distinct().toList();
        return texts.size() == 1 && CONTINUED.matcher(texts.getFirst()).find();
    }

    private static void appendTo(List<String> previous, List<String> rest) {
        for (int c = 0; c < Math.min(previous.size(), rest.size()); c++) {
            String add = rest.get(c).strip();
            if (!add.isEmpty()) {
                String head = previous.get(c);
                previous.set(c, head.isEmpty() ? add : head.endsWith("-") ? head + add : head + " " + add);
            }
        }
    }

    private static boolean blank(List<String> cells) {
        return cells.stream().allMatch(String::isBlank);
    }

    private static long filled(List<String> cells) {
        return cells.stream().filter(c -> !c.isBlank()).count();
    }

    /** Comparison key that ignores case, spacing, and punctuation, as header reprints vary in those. */
    private static List<String> key(List<String> cells) {
        return cells.stream().map(TableNormalizer::key).toList();
    }

    private static String key(String cell) {
        return NON_WORD.matcher(cell.toLowerCase(Locale.ROOT)).replaceAll("");
    }
}
