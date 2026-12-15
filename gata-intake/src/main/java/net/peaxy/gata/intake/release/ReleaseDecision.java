package net.peaxy.gata.intake.release;

import net.peaxy.gata.core.release.Channel;
import net.peaxy.gata.core.release.ExclusionReason;

import java.util.ArrayList;
import java.util.List;

/**
 * What a release of the given candidates holds (format section 2), decided without I/O so every
 * rule is unit-tested: documents that qualify are included; one that does not is excluded with its
 * reason, unless it is required, which blocks the release; a release with exclusions is incomplete,
 * and an incomplete release cannot be built for PRODUCTION.
 */
public record ReleaseDecision(List<ReleaseCandidate> included, List<Excluded> excluded) {

    public record Excluded(ReleaseCandidate candidate, ExclusionReason reason) {
    }

    public ReleaseDecision {
        included = List.copyOf(included);
        excluded = List.copyOf(excluded);
    }

    public boolean complete() {
        return excluded.isEmpty();
    }

    /**
     * @throws ReleaseApiException.Blocked when a required document does not qualify, an incomplete
     *                                     release is asked for PRODUCTION, or nothing qualifies
     */
    public static ReleaseDecision of(List<ReleaseCandidate> candidates, Channel channel) {
        List<ReleaseCandidate> included = new ArrayList<>();
        List<Excluded> excluded = new ArrayList<>();
        List<String> blocking = new ArrayList<>();
        for (ReleaseCandidate c : candidates) {
            c.exclusion().ifPresentOrElse(reason -> {
                excluded.add(new Excluded(c, reason));
                if (c.required()) {
                    blocking.add(c.title() + " (" + c.documentId() + "): " + reason);
                }
            }, () -> included.add(c));
        }
        if (!blocking.isEmpty()) {
            throw new ReleaseApiException.Blocked("Required documents cannot be released: " + String.join("; ", blocking)
                    + ". Finish their processing, or mark them not required for a QA or VALIDATION release.");
        }
        if (!excluded.isEmpty() && !channel.allowsIncomplete()) {
            throw new ReleaseApiException.Blocked("A PRODUCTION release must be complete; " + excluded.size()
                    + " documents do not qualify: " + excluded.stream()
                    .map(e -> e.candidate().title() + ": " + e.reason()).toList());
        }
        if (included.isEmpty()) {
            throw new ReleaseApiException.Blocked("No document of the project qualifies for a release");
        }
        return new ReleaseDecision(included, excluded);
    }
}
