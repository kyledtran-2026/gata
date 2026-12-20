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
 * Stops startup when the schema's {@code CHECK} lists and the catalogued enums disagree.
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
 * <p>Every one of these is a failure:
 * <ul>
 * <li>a claimed column whose set differs from its enum's codes;</li>
 * <li>a claimed column without a list, so nothing in the database holds it to the enum;</li>
 * <li>a list of strings on a column no enum claims, so the UI has no labels for its values.</li>
 * </ul>
 * A new coded column therefore needs its {@code CHECK} and its {@code @Catalogued} enum in the same
 * change (claude/enums.md). Lists of numbers on unclaimed columns are left alone: those are ranges
 * of quantities more often than codes.
 *
 * <p>Runs after {@code StepCatalogVerifier}, for the same reason it is an {@link ApplicationRunner}:
 * after Flyway, before the worker starts.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class CodedValueVerifier implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(CodedValueVerifier.class);

    /** One check constraint of the schema, as {@code pg_get_constraintdef} gives it. */
    record Constraint(String table, String name, String definition) {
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
        List<String> failures = check(catalog, constraints);
        if (!failures.isEmpty()) {
            throw new IllegalStateException("CHECK constraints and catalogued enums disagree:\n  - "
                    + String.join("\n  - ", failures)
                    + "\nChange the enum and the CHECK together (claude/enums.md), or reset a dev database "
                    + "migrated by another build (GATA_DEV_RESET=true).");
        }
        LOG.info("Coded values match their CHECK constraints: {} enums, {} columns",
                catalog.entries().size(), catalog.columns().size());
    }

    /** Every disagreement between the claimed columns and the lists found on the schema, in a stable order. */
    static List<String> check(EnumCatalog catalog, List<Constraint> constraints) {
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
        for (String column : catalog.columns().stream().sorted().toList()) {
            CatalogEntry entry = catalog.forColumn(column).orElseThrow();
            Set<String> allowed = sets.get(column);
            if (allowed == null) {
                failures.add(column + ": enum " + entry.name() + " names this column, which has no CHECK list");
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
                failures.add(column + ": the CHECK lists " + String.join(", ", values)
                        + ", but no catalogued enum names this column");
            }
        });
        return failures;
    }
}
