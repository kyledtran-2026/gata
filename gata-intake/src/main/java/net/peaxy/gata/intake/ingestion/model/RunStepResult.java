package net.peaxy.gata.intake.ingestion.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import net.peaxy.gata.intake.ingestion.step.Step;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;

/**
 * A run's row of gata_run_step_results: where one step of the run stands, with what it produced.
 * Shown by {@code GET /runs/{runId}} and, per step, by {@code GET /pipeline/runs/{runId}}.
 *
 * @param itemsTotal null for a step without items (parsing, chunking); then all four counts are null
 * @param coverage   items_ok / (items_total - items_skipped), computed by the database; 1 when the
 *                   step had nothing to process, null without items
 * @param error      why the step was SKIPPED or FAILED, or the first item error of a PARTIAL step
 */
public record RunStepResult(Step step, Status status, @Nullable Integer itemsTotal,
                            @Nullable Integer itemsOk, @Nullable Integer itemsFailed,
                            @Nullable Integer itemsSkipped, @Nullable BigDecimal coverage, @Nullable String error,
                            Instant updated) {

    /** {@code step}'s code, for a reader who does not know the ids. */
    @JsonProperty
    public String stepCode() {
        return step.code();
    }

    /** gata_run_step_results.status. */
    @Catalogued(name = "stepResultStatus", description = "Where one step of a run stands once it has closed.",
            columns = "gata_run_step_results.status")
    public enum Status implements CodedValue {

        DONE("Done", "Every item succeeded, or a step without items finished."),
        PARTIAL("Partial", "Some items are still failed; the run went on."),
        SKIPPED("Skipped", "An optional step could not process this document; the run went on."),
        FAILED("Failed", "A required step failed, or a step ran out of attempts; the run FAILED.");

        private final String label;
        private final String description;

        Status(String label, String description) {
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

        /** A step that leaves a completed run with a gap a refresh can fill. */
        public boolean isGap() {
            return this == PARTIAL || this == SKIPPED;
        }
    }

    /**
     * The columns {@link #read} expects, for a query that joins gata_run_step_results as {@code res}.
     * One definition, because the run status and the pipeline status both read results and must show
     * the same thing.
     */
    public static final String COLUMNS = """
            res.step AS result_step, res.status AS result_status,
            res.items_total, res.items_ok, res.items_failed, res.items_skipped, res.coverage,
            res.error AS result_error, res.updated AS result_updated""";

    /** The result in the current row, or null when the row has none (a LEFT JOIN without a match). */
    public static @Nullable RunStepResult read(ResultSet rs) throws SQLException {
        String status = rs.getString("result_status");
        if (status == null) {
            return null;
        }
        OffsetDateTime updated = rs.getObject("result_updated", OffsetDateTime.class);
        return new RunStepResult(Step.of(rs.getInt("result_step")), Status.valueOf(status),
                rs.getObject("items_total", Integer.class), rs.getObject("items_ok", Integer.class),
                rs.getObject("items_failed", Integer.class), rs.getObject("items_skipped", Integer.class),
                rs.getBigDecimal("coverage"), rs.getString("result_error"),
                updated == null ? Instant.EPOCH : updated.toInstant());
    }
}
