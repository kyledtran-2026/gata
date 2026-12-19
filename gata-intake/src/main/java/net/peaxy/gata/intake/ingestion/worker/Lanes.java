package net.peaxy.gata.intake.ingestion.worker;

import net.peaxy.gata.intake.ingestion.step.Step;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The configured {@link Lane}s ({@code gata.worker.lanes}), checked once at startup: no step is in
 * two lanes, because a run holds one lane slot at a time and leaves a lane when its next step is
 * outside it.
 */
@Component
public final class Lanes {

    /** No lanes: every step is claimed on its own, as without this feature. */
    public static final Lanes NONE = new Lanes(List.of());

    private final List<Lane> lanes;
    private final Map<Step, Lane> byStep;

    @Autowired
    public Lanes(WorkerProperties props) {
        this(of(props.lanes()));
    }

    Lanes(List<Lane> lanes) {
        Map<Step, Lane> steps = new EnumMap<>(Step.class);
        for (Lane lane : lanes) {
            for (Step step : lane.steps()) {
                Lane other = steps.putIfAbsent(step, lane);
                if (other != null) {
                    throw new IllegalArgumentException("gata.worker.lanes: step " + step + " is in lanes '"
                            + other.name() + "' and '" + lane.name() + "'; a step belongs to one lane at most");
                }
            }
        }
        this.lanes = List.copyOf(lanes);
        this.byStep = Collections.unmodifiableMap(steps);
    }

    static List<Lane> of(Map<String, WorkerProperties.LaneSettings> settings) {
        return settings.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(e -> new Lane(e.getKey(), Set.copyOf(e.getValue().steps()), e.getValue().capacity()))
                .toList();
    }

    public List<Lane> all() {
        return lanes;
    }

    public Optional<Lane> find(String name) {
        return lanes.stream().filter(l -> l.name().equals(name)).findFirst();
    }

    public Optional<Lane> laneOf(Step step) {
        return Optional.ofNullable(byStep.get(step));
    }

    /** Every lane step, of all lanes, in pipeline order. */
    public Set<Step> allSteps() {
        return byStep.keySet();
    }

    public Set<String> names() {
        return lanes.stream().map(Lane::name).collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Lane steps that no step list uses: a step the settings name that no document type runs,
     * which would make the lane never hold a run.
     */
    public Set<Step> unknownSteps(Collection<Step> mappedSteps) {
        Set<Step> unknown = byStep.isEmpty() ? EnumSet.noneOf(Step.class) : EnumSet.copyOf(byStep.keySet());
        unknown.removeAll(mappedSteps);
        return unknown;
    }
}
