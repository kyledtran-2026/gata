package net.peaxy.gata.intake.ingestion.step;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Stops startup when the database's step catalog does not match {@link Step}.
 *
 * <p>{@code StepTest} checks the enum against the seed file in the build, but a database seeded by
 * another build of GATA can still differ, and then every step id read from it would mean something
 * else, or nothing, to this build. Checking once at startup turns that into one clear message
 * instead of an {@code IllegalArgumentException} from {@link Step#of} in the middle of a run.
 *
 * <p>Checked: every enum step is a row with the same code, every row is an enum step, and
 * {@code gata_first_step()} and {@code gata_last_step()} are {@link Step#first()} and
 * {@link Step#last()}. Descriptions may differ: they are text for people.
 *
 * <p>An {@link ApplicationRunner}, so it runs after Flyway has migrated the schema and before
 * {@code ApplicationReadyEvent}, on which the worker starts; a failure here ends startup.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class StepCatalogVerifier implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(StepCatalogVerifier.class);

    /** One row of gata_ingestion_steps. */
    record CatalogRow(int id, String code) {
    }

    private final JdbcClient jdbc;

    public StepCatalogVerifier(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<CatalogRow> rows = jdbc.sql("SELECT id, code FROM gata_ingestion_steps ORDER BY id")
                .query((rs, n) -> new CatalogRow(rs.getInt("id"), rs.getString("code")))
                .list();
        int[] bounds = jdbc.sql("SELECT gata_first_step() AS first_step, gata_last_step() AS last_step")
                .query((rs, n) -> new int[]{rs.getInt("first_step"), rs.getInt("last_step")})
                .single();
        List<String> problems = problems(rows, bounds[0], bounds[1]);
        if (!problems.isEmpty()) {
            throw new IllegalStateException("The step catalog (gata_ingestion_steps) does not match the Step enum:\n  - "
                    + String.join("\n  - ", problems)
                    + "\nThe database was seeded by another build. Reset it (GATA_DEV_RESET=true) or align "
                    + "V1_10__seed_data.sql and Step.");
        }
        LOG.info("Step catalog matches the Step enum: {} steps, {} to {}", rows.size(), Step.first(), Step.last());
    }

    /** Every difference between the catalog and the enum, in step order; empty when they match. */
    static List<String> problems(List<CatalogRow> rows, int firstStep, int lastStep) {
        List<String> problems = new ArrayList<>();
        Map<Integer, CatalogRow> byId = rows.stream()
                .collect(Collectors.toMap(CatalogRow::id, Function.identity(), (a, b) -> a));
        for (Step step : Step.values()) {
            CatalogRow row = byId.get(step.id());
            if (row == null) {
                problems.add("step " + step + " is not in the catalog");
            } else if (!row.code().equals(step.code())) {
                problems.add("step " + step.id() + " is '" + row.code() + "' in the catalog and '" + step.code()
                        + "' in the enum");
            }
        }
        rows.stream()
                .filter(row -> Step.find(row.id()).isEmpty())
                .forEach(row -> problems.add("catalog step " + row.id() + " (" + row.code() + ") is not in the enum"));
        if (firstStep != Step.first().id()) {
            problems.add("gata_first_step() is " + firstStep + ", the enum's first step is " + Step.first());
        }
        if (lastStep != Step.last().id()) {
            problems.add("gata_last_step() is " + lastStep + ", the enum's last step is " + Step.last());
        }
        return problems;
    }

    /** For log lines and tests: the enum as the catalog should hold it. */
    static List<CatalogRow> expected() {
        return Arrays.stream(Step.values()).map(step -> new CatalogRow(step.id(), step.code())).toList();
    }
}
