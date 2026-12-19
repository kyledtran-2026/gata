package net.peaxy.gata.intake.ingestion.worker;

import net.peaxy.gata.intake.ingestion.step.Step;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A set of steps that share one resource, with how many runs may be in them at once
 * ({@code gata.worker.lanes.<name>}).
 *
 * <p>A run enters the lane at the first of its own steps that is a lane step and leaves it when
 * its next step is outside the lane. Steps between lane steps that use none of the resource
 * (chunking between the model steps) belong in the lane too: otherwise another run gets in while
 * this one passes through them, and both then hold the resource.
 *
 * @param name     the lane's key in the settings; stored in gata_ingestion_runs.lane
 * @param steps    the lane's steps, iterated in pipeline order; never the first or last step, which
 *                 no handler runs
 * @param capacity runs in the lane at once
 */
public record Lane(String name, Set<Step> steps, int capacity) {

    /** Fits gata_ingestion_runs.lane and its CHECK. */
    static final Pattern NAME = Pattern.compile("^[a-z][a-z0-9-]{0,39}$");

    public Lane {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("gata.worker.lanes: lane name '" + name
                    + "' must be lowercase letters, digits and dashes, starting with a letter, at most 40 characters");
        }
        if (steps == null || steps.isEmpty()) {
            throw new IllegalArgumentException("gata.worker.lanes." + name + ".steps is empty");
        }
        if (steps.contains(Step.first()) || steps.contains(Step.last())) {
            throw new IllegalArgumentException("gata.worker.lanes." + name + ".steps contains " + Step.first()
                    + " or " + Step.last() + ", which no handler runs");
        }
        if (capacity < 1) {
            throw new IllegalArgumentException("gata.worker.lanes." + name + ".capacity must be at least 1: " + capacity);
        }
        // An EnumSet iterates in declaration order, which is pipeline order, so logs and the lane
        // view list the steps as the pipeline runs them.
        steps = Collections.unmodifiableSet(EnumSet.copyOf(steps));
    }
}
