package net.peaxy.gata.intake.authored.sheet;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * CSV or TSV text to a sheet. Commons CSV parses RFC 4180 (quoted fields, doubled quotes, line
 * breaks inside quotes); this class decides the delimiter and the kind of each value
 * ({@link CsvCells}).
 *
 * <p><b>Delimiter.</b> A TSV file is split on tabs. For CSV, an Excel {@code sep=;} first line
 * decides; otherwise the delimiter that splits the most of the first {@value #SNIFF_LINES} lines
 * into the same number of columns, at least two, is used. Excel writes semicolons where the decimal
 * mark is a comma, and those files split evenly on ';' and unevenly on ','. Ties go to the comma.
 */
public final class CsvGrid {

    private static final List<Character> DELIMITERS = List.of(',', ';', '\t', '|');
    private static final Pattern SEP_HINT = Pattern.compile("^sep=(.)\\s*$");
    static final int SNIFF_LINES = 50;

    private CsvGrid() {
    }

    /**
     * @param delimiter null to find it (CSV); {@code '\t'} for TSV
     * @throws SheetException.TooLarge   past {@code maxCells}
     * @throws SheetException.Unreadable when the quoting is broken
     */
    public static SheetGrid read(String text, @Nullable Character delimiter, long maxCells) {
        String body = text;
        int newline = text.indexOf('\n');
        Matcher hint = SEP_HINT.matcher(newline < 0 ? text : text.substring(0, newline));
        Character d = delimiter;
        if (hint.matches()) {
            d = hint.group(1).charAt(0);
            body = newline < 0 ? "" : text.substring(newline + 1);
        }
        char used = d != null ? d : sniff(body);

        List<List<SheetCell>> rows = new ArrayList<>();
        long cells = 0;
        try (CSVParser parser = format(used).parse(new StringReader(body))) {
            for (CSVRecord r : parser) {
                cells += r.size();
                if (cells > maxCells) {
                    throw new SheetException.TooLarge("The file", maxCells);
                }
                rows.add(r.stream().map(CsvCells::of).toList());
            }
        } catch (IOException | UncheckedIOException | IllegalStateException e) {
            // Commons CSV reports broken quoting as an UncheckedIOException naming the line.
            throw new SheetException.Unreadable("The CSV cannot be parsed: " + e.getMessage(), e);
        }
        return new SheetGrid(null, rows);
    }

    /** The delimiter for CSV text without a {@code sep=} line; see the class comment. */
    static char sniff(String text) {
        String sample = text.lines().limit(SNIFF_LINES).collect(Collectors.joining("\n"));
        char best = ',';
        double bestShare = 0;
        for (char d : DELIMITERS) {
            List<Integer> widths;
            try (CSVParser parser = format(d).parse(new StringReader(sample))) {
                widths = parser.stream()
                        .filter(r -> r.size() > 1 || !r.get(0).isBlank())
                        .map(CSVRecord::size)
                        .toList();
            } catch (IOException | UncheckedIOException | IllegalStateException e) {
                continue; // the sample cut a quoted field in half: no vote for this delimiter
            }
            Map<Integer, Long> counts = widths.stream().collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
            var mode = counts.entrySet().stream().max(Map.Entry.comparingByValue()).orElse(null);
            if (mode == null || mode.getKey() < 2) {
                continue;
            }
            double share = mode.getValue() / (double) widths.size();
            if (share > bestShare) {
                best = d;
                bestShare = share;
            }
        }
        return best;
    }

    /** RFC 4180 with the delimiter; empty lines are kept, so record numbers stay close to line numbers. */
    private static CSVFormat format(char delimiter) {
        return CSVFormat.RFC4180.builder()
                .setDelimiter(delimiter)
                .setIgnoreEmptyLines(false)
                .setIgnoreSurroundingSpaces(true)
                .get();
    }
}
