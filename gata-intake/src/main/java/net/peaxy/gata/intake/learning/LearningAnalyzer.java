package net.peaxy.gata.intake.learning;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.extraction.profile.ContentLists;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.ProfileRow;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileResolver;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService;
import net.peaxy.gata.intake.extraction.profile.OutlineAgreement;
import net.peaxy.gata.intake.extraction.profile.ProfileEvaluation;
import net.peaxy.gata.intake.extraction.structure.DocumentConventions;
import net.peaxy.gata.intake.ingestion.IngestionRepository;
import net.peaxy.gata.intake.ingestion.model.ProjectRef;
import net.peaxy.gata.intake.learning.LearningSessionRepository.AnalysisSample;
import net.peaxy.gata.intake.learning.LearningSessionRepository.Claim;
import net.peaxy.gata.intake.learning.LearningSessionRepository.NewProposal;
import net.peaxy.gata.intake.learning.LearningSessionRepository.ProposedProfile;
import net.peaxy.gata.intake.learning.ProfileGenerator.GeneratedProfile;
import net.peaxy.gata.intake.learning.ProfileGenerator.GenerationRequest;
import net.peaxy.gata.intake.learning.ProfileGenerator.TrainingDocument;
import net.peaxy.gata.intake.mineru.content.ContentList;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * One analysis of a learning session (claude/extraction-learning-plan.md, stage 5): every parsed
 * sample scored with every profile the customer may use, the samples grouped into document
 * families, each group split into TRAIN and HOLDOUT, and per group the best existing profile as an
 * {@link ProposalGenerator#EXISTING} proposal; then, for the session's method, each group's
 * generated proposal, scored on the whole group against the EXISTING one.
 *
 * <p>Scoring is the slow part, about half a second per document and profile, so it reads each
 * sample's content list once, scores it with every profile, and keeps only the scores: content lists
 * can be tens of megabytes, and the grouping and choice need nothing else. Everything after scoring
 * is {@link #assemble}, which is pure and tested on its own.
 *
 * <p>A generator sees only a group's TRAIN samples, at most
 * {@code gata.learning.induction.max-documents} of them, chosen by the hash that chooses the holdout,
 * so the same group gives the same choice; their content lists are loaded for the generator and
 * dropped after. The generated profile is then scored on every sample of the group, loading one
 * content list at a time. A generator failing on one group is a warning in the report and leaves
 * the other groups' proposals; a model server that is unavailable stops that generator for the rest
 * of the analysis, with one warning, and leaves the other generators running.
 *
 * <p>The analysis writes nothing; {@link LearningJobRunner} stores the result in one transaction.
 * It renews its lease after every document through the {@link Heartbeat}, which ends the analysis
 * when the session was cancelled or another instance took it over.
 */
@Service
public class LearningAnalyzer {

    private static final Logger LOG = LoggerFactory.getLogger(LearningAnalyzer.class);

    /** Recorded on EXISTING proposals; changed with any change of how the existing profile is chosen. */
    static final String EXISTING_VERSION = "existing-1";

    /** Renews the analysis's lease; throws {@link LeaseLost} when the session is no longer this instance's. */
    @FunctionalInterface
    public interface Heartbeat {
        void beat();
    }

    /** The session was cancelled or taken over during the analysis; its results are dropped. */
    public static final class LeaseLost extends RuntimeException {
        public LeaseLost(UUID sessionId) {
            super("Learning session " + sessionId + " is no longer analyzed by this instance");
        }
    }

    /**
     * One profile on one sample.
     *
     * @param agreement  OutlineAgreement.overall(); null when the structure has neither measure
     * @param pageLabels the structure has enough chapter-page labels to measure agreement
     * @param contents   the structure has enough contents entries to measure agreement
     */
    record ProfileResult(double score, @Nullable Double agreement, boolean pageLabels, boolean contents, int sections) {
    }

    /**
     * A sample scored with every profile.
     *
     * @param byProfile in the profiles' order
     * @param millis    time to load and score it
     */
    record Evaluated(AnalysisSample sample, Map<UUID, ProfileResult> byProfile, int pages, long millis) {
    }

    /** A sample's place after the analysis. */
    public record Placed(int groupNo, SampleRole role) {
    }

    /**
     * What the analysis found, for {@link LearningJobRunner} to store.
     *
     * @param placed   grouped samples with their group and role
     * @param excluded samples the analysis left out, with the reason
     */
    public record Result(LearningReport report, List<NewProposal> proposals, Map<UUID, Placed> placed,
                         Map<UUID, SampleExclusion> excluded) {

        public Result {
            proposals = List.copyOf(proposals);
            placed = Map.copyOf(placed);
            excluded = Map.copyOf(excluded);
        }
    }

    private final LearningSessionRepository sessions;
    private final IngestionRepository ingestion;
    private final ExtractionProfileService profiles;
    private final ContentLists contentLists;
    private final LearningProperties props;
    private final JsonMapper json;
    private final ProfileScoring scoring;
    private final Map<ProposalGenerator, ProfileGenerator> generators = new EnumMap<>(ProposalGenerator.class);

    private static final YAMLMapper YAML = new YAMLMapper();

    public LearningAnalyzer(LearningSessionRepository sessions, IngestionRepository ingestion,
                            ExtractionProfileService profiles, ContentLists contentLists, LearningProperties props,
                            JsonMapper json, ProfileScoring scoring, List<ProfileGenerator> generators) {
        this.sessions = sessions;
        this.ingestion = ingestion;
        this.profiles = profiles;
        this.contentLists = contentLists;
        this.props = props;
        this.json = json;
        this.scoring = scoring;
        for (ProfileGenerator g : generators) {
            if (this.generators.put(g.kind(), g) != null) {
                throw new IllegalStateException("Two profile generators make " + g.kind() + " proposals");
            }
        }
    }

    public Result analyze(Claim claim, Heartbeat heartbeat) {
        long start = System.nanoTime();
        ProjectRef project = ingestion.findActiveProject(claim.projectId())
                .orElseThrow(() -> new IllegalStateException("Project " + claim.projectId() + " no longer exists"));
        List<ProfileRow> rows = ExtractionProfileResolver.ordered(profiles.candidates(project.customerId()));
        if (rows.isEmpty()) {
            throw new IllegalStateException("No extraction profiles are stored; built-in profiles are seeded at startup");
        }

        List<AnalysisSample> parsed = new ArrayList<>();
        List<AnalysisSample> waiting = new ArrayList<>();
        List<AnalysisSample> failed = new ArrayList<>();
        List<AnalysisSample> excluded = new ArrayList<>();
        for (AnalysisSample s : sessions.analysisSamples(claim.sessionId())) {
            switch (s.state()) {
                case PARSED -> parsed.add(s);
                case WAITING -> waiting.add(s);
                case FAILED -> failed.add(s);
                case EXCLUDED -> excluded.add(s);
            }
        }
        List<AnalysisSample> overMax = parsed.size() > props.maxSamples()
                ? List.copyOf(parsed.subList(props.maxSamples(), parsed.size())) : List.of();
        List<AnalysisSample> used = parsed.subList(0, Math.min(parsed.size(), props.maxSamples()));

        List<Evaluated> evaluated = new ArrayList<>();
        for (AnalysisSample sample : used) {
            heartbeat.beat();
            long sampleStart = System.nanoTime();
            ContentList list = sample.runPrefix() == null ? null : contentLists.load(sample.runPrefix()).orElse(null);
            if (list == null) {
                LOG.info("Learning session {}: parsing output of {} is no longer stored", claim.sessionId(),
                        sample.filename());
                failed.add(sample);
                continue;
            }
            Map<UUID, ProfileResult> byProfile = new LinkedHashMap<>();
            for (ProfileRow row : rows) {
                ProfileEvaluation eval = ProfileEvaluation.of(list, profiles.conventions(row));
                OutlineAgreement a = eval.agreement();
                byProfile.put(row.id(), new ProfileResult(eval.score().score(), a.overall(), a.pageLabels() != null,
                        a.contents() != null, eval.score().sections()));
            }
            evaluated.add(new Evaluated(sample, byProfile, list.pages().size(),
                    (System.nanoTime() - sampleStart) / 1_000_000));
        }
        heartbeat.beat();
        if (evaluated.isEmpty()) {
            throw new IllegalStateException("No sample could be analyzed: " + (used.isEmpty()
                    ? "none is parsed" : "the parsing output of every parsed sample is gone"));
        }
        List<LearningReport.ProfileRef> profileRefs = rows.stream()
                .map(r -> new LearningReport.ProfileRef(r.id(), r.name(), r.version(), r.builtin())).toList();
        Result result = assemble(claim, evaluated, waiting, overMax, failed, excluded, profileRefs, props,
                json::writeValueAsString, (System.nanoTime() - start) / 1_000_000);
        Map<UUID, ProfileRow> rowById = new LinkedHashMap<>();
        rows.forEach(r -> rowById.put(r.id(), r));
        return generate(claim, result, evaluated, rowById, heartbeat, start);
    }

    /** The generators the session's method asks for, in a fixed order. */
    static List<ProposalGenerator> generatorsFor(ProposalMethod method) {
        return switch (method) {
            case DETERMINISTIC -> List.of(ProposalGenerator.DETERMINISTIC);
            case LLM -> List.of(ProposalGenerator.LLM);
            case BOTH -> List.of(ProposalGenerator.DETERMINISTIC, ProposalGenerator.LLM);
        };
    }

    /**
     * Adds each group's generated proposals to the result, and a warning for each group a generator
     * failed on or found nothing for. Package-visible for tests.
     *
     * @param start when the analysis started, for the report's duration
     */
    Result generate(Claim claim, Result result, List<Evaluated> evaluated, Map<UUID, ProfileRow> rows,
                            Heartbeat heartbeat, long start) {
        Map<UUID, Evaluated> byDocument = new LinkedHashMap<>();
        evaluated.forEach(e -> byDocument.put(e.sample().documentId(), e));
        List<NewProposal> proposals = new ArrayList<>(result.proposals());
        List<String> warnings = new ArrayList<>(result.report().warnings());

        for (ProposalGenerator kind : generatorsFor(claim.method())) {
            ProfileGenerator generator = generators.get(kind);
            if (generator == null) {
                warnings.add("The %s generator is not available on this instance; no %s proposals were made."
                        .formatted(kind.label().toLowerCase(Locale.ROOT), kind));
                continue;
            }
            groups:
            for (LearningReport.Group group : result.report().groups()) {
                NewProposal baseline = result.proposals().stream()
                        .filter(p -> p.groupNo() == group.groupNo() && p.generator() == ProposalGenerator.EXISTING)
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("Group " + group.groupNo() + " has no EXISTING proposal"));
                try {
                    NewProposal proposal = generateFor(claim, group, baseline, generator, byDocument, rows, heartbeat);
                    if (proposal == null) {
                        warnings.add("Group %d: the %s generator found nothing to propose; the existing profile stands."
                                .formatted(group.groupNo(), kind));
                    } else {
                        proposals.add(proposal);
                    }
                } catch (LeaseLost e) {
                    throw e;
                } catch (LlmException.Unavailable e) {
                    // The model server is down: every further group would wait through the client's retries
                    // only to fail the same way, so the generator stops for this analysis.
                    LOG.warn("Learning session {}: {} generator stopped at group {}, the model server is unavailable: {}",
                            claim.sessionId(), kind, group.groupNo(), e.getMessage());
                    warnings.add(("The %s generator stopped at group %d: the model server is unavailable (%s). "
                            + "Its proposals for the remaining groups were not made; analyze again once the server is back.")
                            .formatted(kind, group.groupNo(), e.getMessage()));
                    break groups;
                } catch (RuntimeException e) {
                    LOG.warn("Learning session {}: {} generator failed on group {}", claim.sessionId(), kind,
                            group.groupNo(), e);
                    warnings.add("Group %d: the %s generator failed (%s: %s); the group's other proposals stand."
                            .formatted(group.groupNo(), kind, e.getClass().getSimpleName(), e.getMessage()));
                }
            }
        }

        LearningReport r = result.report();
        LearningReport report = new LearningReport(r.analysisNo(), r.method(), r.samplesUsed(), warnings, r.waiting(),
                r.excluded(), r.groups(), r.profiles(), (System.nanoTime() - start) / 1_000_000);
        return new Result(report, proposals, result.placed(), result.excluded());
    }

    /** One generator on one group; null when it proposes nothing. */
    private @Nullable NewProposal generateFor(Claim claim, LearningReport.Group group, NewProposal baseline,
                                              ProfileGenerator generator, Map<UUID, Evaluated> byDocument,
                                              Map<UUID, ProfileRow> rows, Heartbeat heartbeat) {
        long start = System.nanoTime();
        Map<UUID, SampleRole> roles = new LinkedHashMap<>();
        group.documents().forEach(m -> roles.put(m.documentId(), m.role()));
        List<UUID> searchIds = searchDocuments(roles, props.induction().maxDocuments());

        // The training lists are held only while the generator runs and their own scores are taken.
        Map<UUID, ExistingProposal.SampleScore> scores = new LinkedHashMap<>();
        GeneratedProfile generated;
        DocumentConventions conventions;
        {
            List<TrainingDocument> training = new ArrayList<>();
            for (UUID id : searchIds) {
                heartbeat.beat();
                Evaluated e = byDocument.get(id);
                ContentList list = load(e.sample());
                if (list == null) {
                    continue; // removed since it was scored; the others still train
                }
                boolean pageLabels = e.byProfile().values().stream().anyMatch(ProfileResult::pageLabels);
                training.add(new TrainingDocument(id, e.sample().filename(), list, pageLabels));
            }
            if (training.isEmpty()) {
                throw new IllegalStateException("the parsing output of every training sample is gone");
            }
            ProfileRow baselineRow = rows.get(baseline.baselineProfileId());
            generated = generator.generate(new GenerationRequest(claim.sessionId(), group.groupNo(), training,
                    chunking(baselineRow), baselineRow.name(), baselineRow.source()), heartbeat::beat).orElse(null);
            if (generated == null) {
                return null;
            }
            conventions = scoring.conventions(generated.tree());
            for (TrainingDocument d : training) {
                heartbeat.beat();
                scores.put(d.documentId(), scoring.score(d.list(), conventions));
            }
        }
        for (UUID id : roles.keySet()) {
            if (scores.containsKey(id)) {
                continue;
            }
            heartbeat.beat();
            ContentList list = load(byDocument.get(id).sample());
            if (list == null) {
                throw new IllegalStateException("the parsing output of " + byDocument.get(id).sample().filename()
                        + " is gone, so the profile cannot be scored on the whole group");
            }
            scores.put(id, scoring.score(list, conventions));
        }

        long millis = (System.nanoTime() - start) / 1_000_000;
        LearningReport.Evidence evidence = new LearningReport.Evidence(
                roles.entrySet().stream().map(entry -> {
                    ExistingProposal.SampleScore s = scores.get(entry.getKey());
                    return new LearningReport.DocumentScore(entry.getKey(),
                            byDocument.get(entry.getKey()).sample().filename(), entry.getValue(), s.score(), s.agreement());
                }).toList(),
                List.of(), generated.details());
        ProposedProfile profile = new ProposedProfile(generated.name(), generated.source(),
                json.writeValueAsString(generated.tree()), sha256(generated.source()));
        NewProposal proposal = GeneratedProposal.of(generator.kind(), roles, scores, baseline, group.small(),
                props.proposalMargin(), props.agreementTolerance(), profile, json.writeValueAsString(evidence),
                generator.version(), millis, generated.model());
        LOG.info("Learning session {}: group {} {} proposal {} in {} ms ({} evaluations on {} documents); "
                        + "train {} against {}, flags {}", claim.sessionId(), group.groupNo(), generator.kind(),
                generated.name(), millis, generated.details().evaluations(), generated.details().searchDocuments().size(),
                "%.3f".formatted(proposal.trainScore()), "%.3f".formatted(baseline.baselineTrainScore()), proposal.flags());
        return proposal;
    }

    /**
     * The TRAIN samples a generator is given: at most {@code max}, chosen by the holdout's hash, so
     * the same group always gives the same documents. Kept in group order.
     */
    static List<UUID> searchDocuments(Map<UUID, SampleRole> roles, int max) {
        List<UUID> chosen = roles.entrySet().stream()
                .filter(e -> e.getValue() == SampleRole.TRAIN)
                .map(Map.Entry::getKey)
                .sorted(Comparator.comparing(HoldoutSplit::hash).thenComparing(UUID::compareTo))
                .limit(max)
                .toList();
        return roles.keySet().stream().filter(chosen::contains).toList();
    }

    private @Nullable ContentList load(AnalysisSample sample) {
        return sample.runPrefix() == null ? null : contentLists.load(sample.runPrefix()).orElse(null);
    }

    /** The chunking section of a stored profile, which a generated profile keeps. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> chunking(ProfileRow row) {
        Map<String, Object> tree = YAML.readValue(row.source(), Map.class);
        Object chunking = tree.get("chunking");
        if (!(chunking instanceof Map<?, ?> map)) {
            throw new IllegalStateException("Profile " + row.name() + " has no chunking section");
        }
        return (Map<String, Object>) map;
    }

    /** As gata_extraction_profiles.sha256: of the YAML text, so accepting the proposal stores the same hash. */
    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required of every Java platform", e);
        }
    }

    /**
     * Groups, splits and chooses from the scores. Pure, so it is tested without the object store.
     *
     * @param overMax  parsed samples beyond gata.learning.max-samples, not used
     * @param failed   samples whose parsing failed or whose output is gone: excluded PARSE_FAILED
     * @param excluded samples already excluded (by a person, or images), listed as they are
     */
    static Result assemble(Claim claim, List<Evaluated> evaluated, List<AnalysisSample> waiting,
                           List<AnalysisSample> overMax, List<AnalysisSample> failed, List<AnalysisSample> excluded,
                           List<LearningReport.ProfileRef> profiles, LearningProperties props,
                           Function<Object, String> toJson, long durationMs) {
        Map<UUID, Evaluated> byDocument = new LinkedHashMap<>();
        List<SampleGrouper.Candidate> candidates = new ArrayList<>();
        for (Evaluated e : evaluated) {
            byDocument.put(e.sample().documentId(), e);
            candidates.add(candidate(e));
        }
        SampleGrouper.Grouping grouping = SampleGrouper.group(candidates, props.grouping());
        List<UUID> profileIds = profiles.stream().map(LearningReport.ProfileRef::profileId).toList();
        Map<UUID, LearningReport.ProfileRef> profileById = new LinkedHashMap<>();
        profiles.forEach(p -> profileById.put(p.profileId(), p));

        Map<UUID, Placed> placed = new LinkedHashMap<>();
        List<NewProposal> proposals = new ArrayList<>();
        List<LearningReport.Group> groups = new ArrayList<>();
        for (SampleGrouper.Group group : grouping.groups()) {
            Map<UUID, SampleRole> roles = HoldoutSplit.roles(group.documents(), props.holdoutShare());
            roles.forEach((id, role) -> placed.put(id, new Placed(group.groupNo(), role)));

            Map<UUID, Map<UUID, ExistingProposal.SampleScore>> scores = new LinkedHashMap<>();
            for (UUID profileId : profileIds) {
                Map<UUID, ExistingProposal.SampleScore> perDocument = new LinkedHashMap<>();
                for (UUID doc : group.documents()) {
                    ProfileResult r = byDocument.get(doc).byProfile().get(profileId);
                    perDocument.put(doc, new ExistingProposal.SampleScore(r.score(), r.agreement()));
                }
                scores.put(profileId, perDocument);
            }
            ExistingProposal.Choice choice = ExistingProposal.choose(group.groupNo(), roles, profileIds, scores,
                    group.small());
            ExistingProposal.Ranked best = choice.best();

            LearningReport.Evidence evidence = new LearningReport.Evidence(
                    group.documents().stream().map(doc -> {
                        Evaluated e = byDocument.get(doc);
                        ProfileResult r = e.byProfile().get(best.profileId());
                        return new LearningReport.DocumentScore(doc, e.sample().filename(), roles.get(doc), r.score(),
                                r.agreement());
                    }).toList(),
                    choice.ranking().stream().map(r -> {
                        LearningReport.ProfileRef p = profileById.get(r.profileId());
                        return new LearningReport.RankedProfile(r.profileId(), p.name(), p.version(), r.trainScore(),
                                r.holdoutScore(), r.agreement());
                    }).toList());
            long groupMillis = group.documents().stream().mapToLong(doc -> byDocument.get(doc).millis()).sum();
            // EXISTING is its own baseline: the scores a generated proposal of this group must beat.
            proposals.add(new NewProposal(group.groupNo(), ProposalGenerator.EXISTING, best.profileId(),
                    best.trainScore(), best.holdoutScore(), best.trainScore(), best.holdoutScore(), best.agreement(),
                    best.agreement(), choice.flags(), toJson.apply(evidence), EXISTING_VERSION, groupMillis, null));

            groups.add(new LearningReport.Group(group.groupNo(), group.small(),
                    group.documents().stream().map(doc -> {
                        AnalysisSample s = byDocument.get(doc).sample();
                        return new LearningReport.Member(doc, s.filename(), roles.get(doc), s.pinNo());
                    }).toList(),
                    best.profileId()));
        }

        Map<UUID, SampleExclusion> newlyExcluded = new LinkedHashMap<>();
        List<LearningReport.Excluded> excludedReport = new ArrayList<>();
        for (AnalysisSample s : excluded) {
            excludedReport.add(new LearningReport.Excluded(s.documentId(), s.filename(), s.excludedReason()));
        }
        for (AnalysisSample s : failed) {
            newlyExcluded.put(s.documentId(), SampleExclusion.PARSE_FAILED);
            excludedReport.add(new LearningReport.Excluded(s.documentId(), s.filename(), SampleExclusion.PARSE_FAILED));
        }
        for (UUID doc : grouping.noStructure()) {
            newlyExcluded.put(doc, SampleExclusion.NO_STRUCTURE);
            excludedReport.add(new LearningReport.Excluded(doc, byDocument.get(doc).sample().filename(),
                    SampleExclusion.NO_STRUCTURE));
        }

        List<String> warnings = new ArrayList<>();
        if (evaluated.size() < props.minSamples()) {
            warnings.add("%d samples were analyzed; with fewer than %d the groups may not hold. Add samples and analyze again."
                    .formatted(evaluated.size(), props.minSamples()));
        }
        if (!waiting.isEmpty()) {
            warnings.add("%d samples are still parsing and were left out; analyze again once they are parsed."
                    .formatted(waiting.size()));
        }
        if (!overMax.isEmpty()) {
            warnings.add("%d parsed samples beyond gata.learning.max-samples (%d) were not used."
                    .formatted(overMax.size(), props.maxSamples()));
        }
        long small = groups.stream().filter(LearningReport.Group::small).count();
        if (small > 0) {
            warnings.add("%d groups have fewer than %d samples; add samples of those families, or move them to another group."
                    .formatted(small, props.minGroupSize()));
        }

        LearningReport report = new LearningReport(claim.analysisNo(), claim.method(), evaluated.size(), warnings,
                waiting.stream().map(s -> new LearningReport.SampleRef(s.documentId(), s.filename())).toList(),
                excludedReport, groups, profiles, durationMs);
        return new Result(report, proposals, placed, newlyExcluded);
    }

    /**
     * The grouping candidate of a scored sample. Page labels and contents entries belong to the
     * document, so a sample has them when any profile's structure could measure them; sections per
     * page come from the best profile, the structure the sample is judged by.
     */
    static SampleGrouper.Candidate candidate(Evaluated e) {
        Map<UUID, Double> scores = new LinkedHashMap<>();
        ProfileResult best = null;
        for (Map.Entry<UUID, ProfileResult> entry : e.byProfile().entrySet()) {
            scores.put(entry.getKey(), entry.getValue().score());
            if (best == null || entry.getValue().score() > best.score()) { // strictly: ties keep the first
                best = entry.getValue();
            }
        }
        boolean pageLabels = e.byProfile().values().stream().anyMatch(ProfileResult::pageLabels);
        boolean contents = e.byProfile().values().stream().anyMatch(ProfileResult::contents);
        double headingsPerPage = best == null || e.pages() == 0 ? 0 : (double) best.sections() / e.pages();
        return SampleFeatures.candidate(e.sample().documentId(), scores, pageLabels, contents, headingsPerPage,
                e.sample().pinNo());
    }
}
