package net.peaxy.gata.intake.learning.llm;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileException;
import net.peaxy.gata.intake.extraction.structure.DocumentConventions;
import net.peaxy.gata.intake.learning.LearningProperties;
import net.peaxy.gata.intake.learning.LearningReport;
import net.peaxy.gata.intake.learning.ModelUse;
import net.peaxy.gata.intake.learning.ProfileGenerator;
import net.peaxy.gata.intake.learning.ProfileScoring;
import net.peaxy.gata.intake.learning.ProposalGenerator;
import net.peaxy.gata.intake.learning.induction.HeadingCandidate;
import net.peaxy.gata.intake.learning.induction.HeadingCandidates;
import net.peaxy.gata.intake.learning.induction.ProfileYamlWriter;
import net.peaxy.gata.intake.learning.llm.ProfileGenerationPrompt.Context;
import net.peaxy.gata.intake.learning.llm.ProfileGenerationPrompt.Scored;
import net.peaxy.gata.intake.llm.JsonSchema;
import net.peaxy.gata.intake.llm.LlmCallOptions;
import net.peaxy.gata.intake.llm.LlmService;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The {@link ProposalGenerator#LLM} generator (claude/extraction-learning-plan.md, section 5): the
 * chat model writes the structure of a profile for a group, starting from the group's best existing
 * profile and what its structure got wrong.
 *
 * <ol>
 * <li>The baseline is built on each training document, for its feedback (empty headings, numbers
 *     out of sequence, the largest section) and to mark which sample lines it made headings.</li>
 * <li>Each round asks the model once, then sends {@code ProfileParser}'s problems back up to
 *     {@code max-repairs} times until the answer is a valid profile.</li>
 * <li>A valid profile is built on the training documents and scored. The next round gets its score
 *     against the baseline's, its feedback, and the sample lines it still missed.</li>
 * <li>After {@code max-rounds} rounds the best-scoring valid profile is the proposal, whether or not
 *     it beats the baseline: the analysis compares it on the whole group and flags it.</li>
 * </ol>
 *
 * <p>Every call holds one permit of the chat server for the call and its retry, so the generator's
 * calls queue with the pipeline's and the server never gets more than its limit. An answer cut off
 * at the token limit or not readable as the schema is asked once more with another seed and a
 * higher temperature, as step 600 does; a second failure fails the group. The model server
 * unavailable ends the generator ({@link LlmException.Unavailable} passes through to the analysis).
 */
@Component
public class LlmProfileGenerator implements ProfileGenerator {

    private static final Logger LOG = LoggerFactory.getLogger(LlmProfileGenerator.class);

    /** Changed with any change of the loop; the prompt has its own version, recorded beside it. */
    public static final String VERSION = "llm-1";
    /** The retry's temperature floor, so it leaves the sampling path that went wrong. */
    static final double RETRY_MIN_TEMPERATURE = 0.7;
    /** Parser problems kept per round in the evidence and sent back for repair. */
    static final int MAX_PROBLEMS = 10;

    private static final YAMLMapper YAML = new YAMLMapper();

    private final LlmService llm;
    private final ProfileScoring scoring;
    private final LearningProperties.Llm props;

    public LlmProfileGenerator(LlmService llm, ProfileScoring scoring, LearningProperties props) {
        this.llm = llm;
        this.scoring = scoring;
        this.props = props.llm();
    }

    @Override
    public ProposalGenerator kind() {
        return ProposalGenerator.LLM;
    }

    @Override
    public String version() {
        return VERSION;
    }

    /** A valid round's profile, its training score and how each document came out with it. */
    private record Attempt(ProfileAnswerTree tree, double score, List<StructureFeedback> feedback) {
    }

    /** Tokens over every call; null while no call reported them. */
    private static final class Tokens {
        @Nullable Integer prompt;
        @Nullable Integer output;

        void add(@Nullable Integer promptTokens, @Nullable Integer outputTokens) {
            if (promptTokens != null) {
                prompt = (prompt == null ? 0 : prompt) + promptTokens;
            }
            if (outputTokens != null) {
                output = (output == null ? 0 : output) + outputTokens;
            }
        }
    }

    /**
     * @throws IllegalStateException     when no round gave a valid profile; the message has the last problems
     * @throws LlmException.Unavailable  when the chat server cannot be reached
     * @throws LlmException.Rejected     when an answer was refused twice in a row
     */
    @Override
    public Optional<GeneratedProfile> generate(GenerationRequest request, Runnable heartbeat) {
        long start = System.nanoTime();
        if (request.documents().isEmpty()) {
            throw new IllegalArgumentException("Group " + request.groupNo() + " has no training document");
        }
        Map<UUID, String> filenames = new LinkedHashMap<>();
        List<HeadingCandidate> candidates = new ArrayList<>();
        for (TrainingDocument d : request.documents()) {
            filenames.put(d.documentId(), d.filename());
            candidates.addAll(HeadingCandidates.of(d.documentId(), d.list()));
        }

        DocumentConventions baselineConventions = scoring.conventions(tree(request.baselineSource()));
        List<StructureFeedback> baseline = feedback(request, baselineConventions, heartbeat);
        double baselineScore = mean(baseline);
        Context context = new Context(request.documents().size(), request.baselineName(), request.baselineSource(),
                baseline, HeadingSamples.shapes(candidates), samples(candidates, filenames, baseline));

        String name = name(request);
        String system = ProfileGenerationPrompt.system();
        JsonSchema schema = ProfileGenerationPrompt.schema();
        Tokens tokens = new Tokens();
        List<LearningReport.Round> rounds = new ArrayList<>();
        List<Scored> scores = new ArrayList<>();
        scores.add(new Scored("current profile " + request.baselineName(), baselineScore));
        Attempt best = null;
        Attempt previous = null;
        List<String> lastProblems = List.of();

        for (int round = 1; round <= props.maxRounds(); round++) {
            String message = previous == null ? ProfileGenerationPrompt.first(context)
                    : ProfileGenerationPrompt.round(context, yaml(previous.tree()), scores, previous.feedback(),
                    samples(candidates, filenames, previous.feedback()).stream().filter(s -> !s.found()).toList());
            ProfileAnswerTree valid = null;
            DocumentConventions conventions = null;
            List<String> problems = List.of();
            int repairs = 0;
            while (true) {
                heartbeat.run();
                ProfileAnswerTree answer = ProfileAnswerTree.of(ask(system, message, schema, tokens), name,
                        request.chunking());
                try {
                    conventions = scoring.conventions(answer.tree());
                    valid = answer;
                    problems = List.of();
                    break;
                } catch (ExtractionProfileException.Invalid e) {
                    problems = e.problems().stream().limit(MAX_PROBLEMS).toList();
                    if (repairs >= props.maxRepairs()) {
                        break;
                    }
                    repairs++;
                    message = ProfileGenerationPrompt.repair(context, yaml(answer), problems);
                }
            }
            if (valid == null) {
                LOG.info("Group {}: chat model round {} gave no valid profile after {} repairs: {}", request.groupNo(),
                        round, repairs, problems);
                rounds.add(new LearningReport.Round(round, null, repairs, problems));
                lastProblems = problems;
                continue;
            }
            List<StructureFeedback> feedback = feedback(request, conventions, heartbeat);
            double score = mean(feedback);
            LOG.info("Group {}: chat model round {} scored {} against {} for {} ({} repairs)", request.groupNo(), round,
                    number(score), number(baselineScore), request.baselineName(), repairs);
            rounds.add(new LearningReport.Round(round, score, repairs, List.of()));
            scores.add(new Scored("round " + round, score));
            Attempt attempt = new Attempt(valid, score, feedback);
            if (best == null || score > best.score()) { // strictly: an equal later round keeps the earlier
                best = attempt;
            }
            previous = attempt;
        }
        if (best == null) {
            throw new IllegalStateException("the chat model gave no valid profile in %d rounds; the last problems: %s"
                    .formatted(props.maxRounds(), String.join("; ", lastProblems)));
        }

        Attempt chosen = best;
        int bestRound = rounds.stream().filter(r -> r.score() != null && r.score() == chosen.score()).findFirst()
                .map(LearningReport.Round::round).orElse(0);
        String source = ProfileYamlWriter.writeTree(best.tree().tree(), List.of(
                        "Written by the chat model %s for learning session %s, group %d, from %d training samples; generator %s, prompt %s."
                                .formatted(llm.chatModel(), request.sessionId(), request.groupNo(),
                                        request.documents().size(), VERSION, ProfileGenerationPrompt.version()),
                        "Round %d of %d, mean score %s on those samples; the group's best existing profile, %s, scored %s."
                                .formatted(bestRound, props.maxRounds(), number(best.score()), request.baselineName(),
                                        number(baselineScore)),
                        "Each rule shows the model's reason for it."),
                best.tree().ruleReasons().stream().map(List::of).toList(), best.tree().bodyTitleReasons());
        long millis = (System.nanoTime() - start) / 1_000_000;
        LearningReport.Generation details = new LearningReport.Generation(List.copyOf(filenames.values()),
                candidates.size(), (int) candidates.stream().filter(c -> c.shape() != null).count(),
                (int) rounds.stream().filter(r -> r.score() != null).count(), false,
                rounds.stream().filter(r -> r.score() != null)
                        .map(r -> new LearningReport.Step("round " + r.round(), r.score(), r.score() - baselineScore))
                        .toList(),
                List.of(), millis, rounds);
        ModelUse model = new ModelUse(llm.chatModel(), ProfileGenerationPrompt.version(), tokens.prompt, tokens.output);
        return Optional.of(new GeneratedProfile(name, source, best.tree().tree(), best.score(), details, model));
    }

    /**
     * {@code llm-<first 8 of the session id>-g<group>}: unique per session and group, apart from
     * the induced profile of the same group. A person may rename it when accepting.
     */
    static String name(GenerationRequest request) {
        return "llm-" + request.sessionId().toString().substring(0, 8) + "-g" + request.groupNo();
    }

    /** One answer, asked again once with another seed when it is cut off or unreadable. */
    private ProfileAnswer ask(String system, String message, JsonSchema schema, Tokens tokens) {
        LlmCallOptions options = LlmCallOptions.maxTokens(props.maxTokens());
        LlmService.Completion<ProfileAnswer> answer = llm.withPermit(LlmService.Role.CHAT, () -> {
            try {
                return llm.chatJsonCompletion(system, message, schema, ProfileAnswer.class, options);
            } catch (LlmException.Rejected first) {
                if (first instanceof LlmException.Truncated cut) {
                    tokens.add(null, cut.outputTokens());
                }
                LOG.info("Chat model answer refused ({}); asking again with another seed", first.getMessage());
                return llm.chatJsonCompletion(system, message, schema, ProfileAnswer.class,
                        options.retry(ThreadLocalRandom.current().nextInt(Integer.MAX_VALUE), RETRY_MIN_TEMPERATURE));
            }
        });
        tokens.add(answer.promptTokens(), answer.outputTokens());
        return answer.value();
    }

    private List<StructureFeedback> feedback(GenerationRequest request, DocumentConventions conventions,
                                             Runnable heartbeat) {
        List<StructureFeedback> out = new ArrayList<>();
        for (TrainingDocument d : request.documents()) {
            heartbeat.run();
            out.add(StructureFeedback.of(d.documentId(), d.filename(), scoring.evaluate(d.list(), conventions)));
        }
        return out;
    }

    /** The sample, marked by the structure the feedback came from. The same lines every time. */
    private List<HeadingSamples.Sample> samples(List<HeadingCandidate> candidates, Map<UUID, String> filenames,
                                                List<StructureFeedback> feedback) {
        Map<UUID, StructureFeedback> byDocument = new LinkedHashMap<>();
        feedback.forEach(f -> byDocument.put(f.documentId(), f));
        return HeadingSamples.sample(candidates, filenames, c -> byDocument.get(c.documentId()).found(c.text()),
                props.headingSamples());
    }

    private static double mean(List<StructureFeedback> feedback) {
        return feedback.stream().mapToDouble(StructureFeedback::score).average().orElse(0);
    }

    private static String yaml(ProfileAnswerTree tree) {
        return ProfileYamlWriter.writeTree(tree.tree(), List.of(), tree.ruleReasons().stream().map(List::of).toList(),
                tree.bodyTitleReasons());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> tree(String yaml) {
        return YAML.readValue(yaml, Map.class);
    }

    private static String number(double d) {
        return String.format(Locale.ROOT, "%.3f", d);
    }
}
