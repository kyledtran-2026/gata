package net.peaxy.gata.intake.ingestion.worker;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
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
    private final Map<Integer, Lane> byStep;

    @Autowired
    public Lanes(WorkerProperties props) {
        this(of(props.lanes()));
    }

    Lanes(List<Lane> lanes) {
        Map<Integer, Lane> steps = new HashMap<>();
        for (Lane lane : lanes) {
            for (int step : lane.steps()) {
                Lane other = steps.putIfAbsent(step, lane);
                if (other != null) {
                    throw new IllegalArgumentException("gata.worker.lanes: step " + step + " is in lanes '"
                            + other.name() + "' and '" + lane.name() + "'; a step belongs to one lane at most");
                }
            }
        }
        this.lanes = List.copyOf(lanes);
        this.byStep = Map.copyOf(steps);
    }

    static List<Lane> of(Map<String, WorkerProperties.LaneSettings> settings) {
        return settings.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(e -> new Lane(e.getKey(), new HashSet<>(e.getValue().steps()), e.getValue().capacity()))
                .toList();
    }

    public List<Lane> all() {
        return lanes;
    }

    public Optional<Lane> find(String name) {
        return lanes.stream().filter(l -> l.name().equals(name)).findFirst();
    }

    public Optional<Lane> laneOf(int step) {
        return Optional.ofNullable(byStep.get(step));
    }

    /** Every lane step, of all lanes. */
    public Set<Integer> allSteps() {
        return byStep.keySet();
    }

    public Set<String> names() {
        return lanes.stream().map(Lane::name).collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Lane steps that no step list uses: a typo in the settings, which would make the lane never
     * hold a run.
     */
    public Set<Integer> unknownSteps(Collection<Integer> mappedSteps) {
        Set<Integer> unknown = new TreeSet<>(byStep.keySet());
        unknown.removeAll(mappedSteps);
        return unknown;
    }
}
