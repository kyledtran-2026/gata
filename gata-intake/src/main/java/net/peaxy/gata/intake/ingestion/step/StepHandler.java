package net.peaxy.gata.intake.ingestion.step;

/**
 * One pipeline step. Each implementation is a Spring bean; the worker finds it by its {@link Step}
 * and fails to start if a step used in gata_map_ingestion_steps has no handler.
 *
 * <p>Handlers must be idempotent: running a step again replaces its earlier output under the run
 * prefix. Unexpected exceptions are treated as {@link StepResult.Retry}.
 */
public interface StepHandler {

    /** The step this handler runs; {@link Step#toString()} is the form messages use, {@code "400 (chunk)"}. */
    Step step();

    StepResult execute(RunContext context) throws Exception;
}
