package net.peaxy.gata.intake.learning.induction;

import net.peaxy.gata.intake.learning.LearningProperties;
import net.peaxy.gata.intake.learning.LearningReport;
import net.peaxy.gata.intake.learning.ProfileGenerator;
import net.peaxy.gata.intake.learning.ProfileScoring;
import net.peaxy.gata.intake.learning.ProposalGenerator;
import net.peaxy.gata.intake.mineru.content.ContentList;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;

/**
 * The {@link ProposalGenerator#DETERMINISTIC} generator (claude/extraction-learning-plan.md,
 * section 5): heading candidates from the training documents, the rules they support
 * ({@link RuleInducer}), the combination that scores best ({@link GreedyProfileSearch}), written
 * as YAML with the evidence of every rule ({@link ProfileYamlWriter}).
 *
 * <p>Every draft is scored from its tree, the tree the written YAML reads back to, so the profile a
 * person reviews is the profile that was scored.
 */
@Component
public class InductionGenerator implements ProfileGenerator {

    /** Changed with any change of the templates, the inducer, the search or the writer. */
    public static final String VERSION = "induction-1";

    private final LearningProperties.Induction props;
    private final BiFunction<Map<String, Object>, List<ContentList>, Double> meanScore;

    /**
     * The constructor Spring uses. Marked because the class has a second constructor for tests, and
     * with two unmarked constructors Spring looks for a no-argument one and fails at startup.
     */
    @Autowired
    public InductionGenerator(LearningProperties props, ProfileScoring scoring) {
        this(props.induction(), scoring::mean);
    }

    /** @param meanScore mean training score of a profile tree; a stand-in in tests */
    InductionGenerator(LearningProperties.Induction props,
                       BiFunction<Map<String, Object>, List<ContentList>, Double> meanScore) {
        this.props = props;
        this.meanScore = meanScore;
    }

    @Override
    public ProposalGenerator kind() {
        return ProposalGenerator.DETERMINISTIC;
    }

    @Override
    public String version() {
        return VERSION;
    }

    /** Empty when no numbering scheme is supported, or no rule raised the score. */
    @Override
    public Optional<GeneratedProfile> generate(GenerationRequest request, Runnable heartbeat) {
        long start = System.nanoTime();
        if (request.documents().isEmpty()) {
            throw new IllegalArgumentException("Group " + request.groupNo() + " has no training document");
        }
        List<HeadingCandidate> candidates = new ArrayList<>();
        List<ContentList> lists = new ArrayList<>();
        for (TrainingDocument d : request.documents()) {
            candidates.addAll(HeadingCandidates.of(d.documentId(), d.list()));
            lists.add(d.list());
        }
        double pageLabelShare = (double) request.documents().stream().filter(TrainingDocument::pageLabels).count()
                / request.documents().size();
        RuleInducer.Induction induction = RuleInducer.induce(candidates, props.minSupport(), pageLabelShare);
        heartbeat.run();

        String name = name(request);
        ProfileDraft empty = ProfileDraft.start(name, "Induced from %d training samples of learning session %s, group %d"
                .formatted(request.documents().size(), request.sessionId(), request.groupNo()), request.chunking());
        GreedyProfileSearch.Result search = GreedyProfileSearch.search(empty, induction,
                draft -> meanScore.apply(draft.tree(), lists), props.maxEvaluations(), heartbeat);
        if (search.best().rules().isEmpty()) {
            return Optional.empty(); // nothing numbered to propose; the existing profile stands
        }

        String source = ProfileYamlWriter.write(search.best(), List.of(
                "Induced by learning session %s, group %d, from %d training samples; generator %s."
                        .formatted(request.sessionId(), request.groupNo(), request.documents().size(), VERSION),
                "Mean score %.3f on those samples; the group's best existing profile is %s."
                        .formatted(search.score(), request.baselineName()),
                "Each rule shows what it was induced from."));
        long millis = (System.nanoTime() - start) / 1_000_000;
        LearningReport.Generation details = new LearningReport.Generation(
                request.documents().stream().map(TrainingDocument::filename).toList(),
                induction.candidates(), induction.shaped(), search.evaluations(), search.exhausted(),
                search.steps().stream().map(s -> new LearningReport.Step(s.move(), s.score(), s.gain())).toList(),
                induction.dropped().stream().map(d -> new LearningReport.Dropped(d.template(), d.matches(), d.support(),
                        d.sequenceShare(), d.reason())).toList(),
                millis);
        return Optional.of(new GeneratedProfile(name, source, search.best().tree(), search.score(), details));
    }

    /**
     * {@code induced-<first 8 of the session id>-g<group>}: unique per session and group, and short
     * enough to read in a list. A person may rename it when accepting.
     */
    static String name(GenerationRequest request) {
        return "induced-" + request.sessionId().toString().substring(0, 8) + "-g" + request.groupNo();
    }
}
