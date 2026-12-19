package net.peaxy.gata.intake.catalog;

import net.peaxy.gata.intake.catalog.CheckConstraintParser.ValueList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Stops startup when a column's {@code CHECK} list and the enum that claims the column disagree.
 *
 * <p>A coded value lives in two places: the {@code CHECK} that keeps the column clean, and the enum
 * the code and the UI use. A value added to one and forgotten in the other fails only when a row
 * with it is written (the database refuses it) or read (the enum does not know it). Comparing the
 * two at startup turns either into one message naming the column and the values.
 *
 * <p>A column's value set is the union of every list on it across its table's constraints: a
 * constraint may repeat a subset in a condition, as the step log's outcome check does with
 * {@code outcome IN ('DONE', 'SKIPPED')}, and the subset is not a second definition.
 *
 * <p>Checked:
 * <ul>
 * <li>a claimed column's set equals its enum's codes: always a failure when not;</li>
 * <li>a list of strings on a column no enum claims, and a claimed column without a list: warnings
 *     while {@link #STRICT} is false, failures once it is true.</li>
 * </ul>
 * Lists of numbers on unclaimed columns are left alone: those are ranges of quantities more often
 * than codes.
 *
 * <p>Runs after {@code StepCatalogVerifier}, for the same reason it is an {@link ApplicationRunner}:
 * after Flyway, before the worker starts.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class CodedValueVerifier implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(CodedValueVerifier.class);

    /**
     * Whether unclaimed lists and claimed columns without a list fail startup. False until every
     * coded column has its enum and its {@code CHECK}; then true, and this constant goes.
     */
    static final boolean STRICT = false;

    /** One check constraint of the schema, as {@code pg_get_constraintdef} gives it. */
    record Constraint(String table, String name, String definition) {
    }

    /** What the comparison found; the run fails on any failure. */
    record Report(List<String> failures, List<String> warnings) {
    }

    private final JdbcClient jdbc;
    private final EnumCatalog catalog;

    public CodedValueVerifier(JdbcClient jdbc, EnumCatalog catalog) {
        this.jdbc = jdbc;
        this.catalog = catalog;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<Constraint> constraints = jdbc.sql("""
                        SELECT t.relname AS table_name, c.conname, pg_get_constraintdef(c.oid) AS definition
                        FROM pg_constraint c
                        JOIN pg_class t ON t.oid = c.conrelid
                        WHERE c.contype = 'c'
                          AND t.relnamespace = to_regnamespace(current_schema())
                        ORDER BY t.relname, c.conname
                        """)
                .query((rs, n) -> new Constraint(rs.getString("table_name"), rs.getString("conname"),
                        rs.getString("definition")))
                .list();
        Report report = check(catalog, constraints, STRICT);
        report.warnings().forEach(w -> LOG.warn("Coded values: {}", w));
        if (!report.failures().isEmpty()) {
            throw new IllegalStateException("CHECK constraints and catalogued enums disagree:\n  - "
                    + String.join("\n  - ", report.failures())
                    + "\nChange the enum and the CHECK together (claude/enums.md), or reset a dev database "
                    + "migrated by another build (GATA_DEV_RESET=true).");
        }
        LOG.info("Coded values match their CHECK constraints: {} enums, {} columns, {} warnings",
                catalog.entries().size(), catalog.columns().size(), report.warnings().size());
    }

    /**
     * Compares every claimed column with the lists found on it.
     *
     * @param strict whether unclaimed lists and claimed columns without a list are failures
     */
    static Report check(EnumCatalog catalog, List<Constraint> constraints, boolean strict) {
        // Sorted, so the messages come in a stable order.
        Map<String, Set<String>> sets = new TreeMap<>();
        Map<String, Boolean> stringLists = new TreeMap<>();
        for (Constraint constraint : constraints) {
            for (ValueList list : CheckConstraintParser.lists(constraint.definition())) {
                String column = constraint.table() + "." + list.column();
                sets.computeIfAbsent(column, c -> new LinkedHashSet<>()).addAll(list.values());
                stringLists.merge(column, list.strings(), Boolean::logicalOr);
            }
        }
        List<String> failures = new ArrayList<>();
        List<String> lenient = new ArrayList<>();
        for (String column : catalog.columns().stream().sorted().toList()) {
            CatalogEntry entry = catalog.forColumn(column).orElseThrow();
            Set<String> allowed = sets.get(column);
            if (allowed == null) {
                lenient.add(column + ": enum " + entry.name() + " names this column, which has no CHECK list");
                continue;
            }
            List<String> codes = entry.codes();
            List<String> missingInEnum = allowed.stream().filter(v -> !codes.contains(v)).toList();
            List<String> missingInCheck = codes.stream().filter(v -> !allowed.contains(v)).toList();
            if (!missingInEnum.isEmpty()) {
                failures.add(column + ": the CHECK allows " + String.join(", ", missingInEnum)
                        + ", which enum " + entry.name() + " does not have");
            }
            if (!missingInCheck.isEmpty()) {
                failures.add(column + ": enum " + entry.name() + " has " + String.join(", ", missingInCheck)
                        + ", which the CHECK does not allow");
            }
        }
        sets.forEach((column, values) -> {
            if (stringLists.get(column) && catalog.forColumn(column).isEmpty()) {
                lenient.add(column + ": the CHECK lists " + String.join(", ", values)
                        + ", but no catalogued enum names this column");
            }
        });
        return strict
                ? new Report(concat(failures, lenient), List.of())
                : new Report(failures, lenient);
    }

    private static List<String> concat(List<String> a, List<String> b) {
        List<String> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }
}
