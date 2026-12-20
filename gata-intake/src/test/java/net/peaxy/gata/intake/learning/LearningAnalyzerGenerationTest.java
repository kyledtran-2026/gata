package net.peaxy.gata.intake.learning;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.extraction.profile.ContentLists;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.ProfileRow;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileService;
import net.peaxy.gata.intake.extraction.structure.DocumentConventions;
import net.peaxy.gata.intake.ingestion.IngestionRepository;
import net.peaxy.gata.intake.learning.LearningAnalyzer.Evaluated;
import net.peaxy.gata.intake.learning.LearningAnalyzer.LeaseLost;
import net.peaxy.gata.intake.learning.LearningAnalyzer.Placed;
import net.peaxy.gata.intake.learning.LearningAnalyzer.ProfileResult;
import net.peaxy.gata.intake.learning.LearningAnalyzer.Result;
import net.peaxy.gata.intake.learning.LearningSessionRepository.AnalysisSample;
import net.peaxy.gata.intake.learning.LearningSessionRepository.Claim;
import net.peaxy.gata.intake.learning.LearningSessionRepository.NewProposal;
import net.peaxy.gata.intake.mineru.content.ContentList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The generation step of an analysis: what a generator is given, how its profile is scored on the
 * whole group, and what a failure leaves. The generator and the scores are stand-ins, so only the
 * analysis's own part is under test.
 */
class LearningAnalyzerGenerationTest {

    private static final UUID SESSION = UUID.fromString("0193c0de-1111-7000-8000-000000000001");
    private static final UUID MIL_STD = UUID.nameUUIDFromBytes("mil-std".getBytes());
    private static final ProfileRow BASELINE = new ProfileRow(MIL_STD, null, "mil-std", 2, "Military manuals", """
            name: mil-std
            description: Military manuals
            structure:
              headings: []
            chunking:
              targetTokens: 400
              maxTokens: 800
            """, "0".repeat(64), true, Instant.parse("2026-12-01T00:00:00Z"));
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Runnable NOTHING = () -> {
    };

    private final Map<String, ContentList> stored = new LinkedHashMap<>();
    private final List<String> loads = new ArrayList<>();
    /** Each stored list's score under a generated profile. */
    private final Map<ContentList, ExistingProposal.SampleScore> generatedScores = new IdentityHashMap<>();
    private ContentLists contentLists;

    @BeforeEach
    void setUp() {
        contentLists = mock(ContentLists.class);
        when(contentLists.load(anyString())).thenAnswer(inv -> {
            String prefix = inv.getArgument(0);
            loads.add(prefix);
            return Optional.ofNullable(stored.get(prefix));
        });
    }

    /** Scores each list as {@link #generatedScores} says; the profile tree is not read. */
    private final class FakeScoring extends ProfileScoring {
        @Override
        public DocumentConventions conventions(Map<String, Object> tree) {
            return null;
        }

        @Override
        public ExistingProposal.SampleScore score(ContentList list, DocumentConventions conventions) {
            return generatedScores.get(list);
        }
    }

    /** Returns a fixed profile, or what {@code answer} says, and records what it was given. */
    private static final class FakeGenerator implements ProfileGenerator {
        final List<ProfileGenerator.GenerationRequest> requests = new ArrayList<>();
        final Function<GenerationRequest, Optional<GeneratedProfile>> answer;

        FakeGenerator(Function<GenerationRequest, Optional<GeneratedProfile>> answer) {
            this.answer = answer;
        }

        FakeGenerator() {
            this(r -> Optional.of(new GeneratedProfile("induced-0193c0de-g" + r.groupNo(),
                    "name: 'induced-0193c0de-g" + r.groupNo() + "'\n", Map.of("name", "induced-0193c0de-g" + r.groupNo()),
                    0.9, new LearningReport.Generation(r.documents().stream().map(TrainingDocument::filename).toList(),
                    40, 30, 12, false, List.of(new LearningReport.Step("add paragraph", 0.9, 0.3)), List.of(), 5000))));
        }

        @Override
        public ProposalGenerator kind() {
            return ProposalGenerator.DETERMINISTIC;
        }

        @Override
        public String version() {
            return "induction-test";
        }

        @Override
        public Optional<GeneratedProfile> generate(GenerationRequest request, Runnable heartbeat) {
            requests.add(request);
            heartbeat.run();
            return answer.apply(request);
        }
    }

    private LearningAnalyzer analyzer(LearningProperties props, ProfileGenerator... generators) {
        return new LearningAnalyzer(mock(LearningSessionRepository.class), mock(IngestionRepository.class),
                mock(ExtractionProfileService.class), contentLists, props, JSON, new FakeScoring(), List.of(generators));
    }

    /** {@code size} documents in one group, stored, scoring {@code score} under the generated profile. */
    private record Group(Result result, List<Evaluated> evaluated, Map<UUID, SampleRole> roles) {
    }

    private Group group(int size, double score, boolean small) {
        return group(1, size, score, small);
    }

    /** Groups 1 and 2, {@code size} documents each. */
    private Group twoGroups(int size) {
        Group a = group(1, size, 0.9, false);
        Group b = group(2, size, 0.9, false);
        List<LearningReport.Group> groups = new ArrayList<>(a.result().report().groups());
        groups.addAll(b.result().report().groups());
        LearningReport r = a.result().report();
        LearningReport report = new LearningReport(r.analysisNo(), ProposalMethod.BOTH, 2 * size, r.warnings(),
                List.of(), List.of(), groups, r.profiles(), r.durationMs());
        List<NewProposal> proposals = new ArrayList<>(a.result().proposals());
        proposals.addAll(b.result().proposals());
        Map<UUID, Placed> placed = new LinkedHashMap<>(a.result().placed());
        placed.putAll(b.result().placed());
        List<Evaluated> evaluated = new ArrayList<>(a.evaluated());
        evaluated.addAll(b.evaluated());
        Map<UUID, SampleRole> roles = new LinkedHashMap<>(a.roles());
        roles.putAll(b.roles());
        return new Group(new Result(report, proposals, placed, Map.of()), evaluated, roles);
    }

    private Group group(int groupNo, int size, double score, boolean small) {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            ids.add(UUID.nameUUIDFromBytes(("g" + groupNo + "-doc-" + i).getBytes()));
        }
        Map<UUID, SampleRole> roles = HoldoutSplit.roles(ids, 0.33);
        List<Evaluated> evaluated = new ArrayList<>();
        List<LearningReport.Member> members = new ArrayList<>();
        Map<UUID, Placed> placed = new LinkedHashMap<>();
        for (int i = 0; i < size; i++) {
            UUID id = ids.get(i);
            String prefix = "runs/" + groupNo + "/" + i;
            ContentList list = new ContentList(List.of());
            stored.put(prefix, list);
            generatedScores.put(list, new ExistingProposal.SampleScore(score, 0.9));
            AnalysisSample sample = new AnalysisSample(id, "tm-" + i + ".pdf", prefix, SampleState.PARSED, null, null);
            evaluated.add(new Evaluated(sample, Map.of(MIL_STD, new ProfileResult(0.7, 0.9, i % 2 == 0, false, 40)), 20, 100));
            members.add(new LearningReport.Member(id, "tm-" + i + ".pdf", roles.get(id), null));
            placed.put(id, new Placed(groupNo, roles.get(id)));
        }
        boolean holdout = roles.containsValue(SampleRole.HOLDOUT);
        EnumSet<ProposalFlag> flags = EnumSet.noneOf(ProposalFlag.class);
        NewProposal existing = new NewProposal(groupNo, ProposalGenerator.EXISTING, MIL_STD, 0.7, holdout ? 0.7 : null, 0.7,
                holdout ? 0.7 : null, 0.9, 0.9, flags, "{}", LearningAnalyzer.EXISTING_VERSION, 400, null);
        LearningReport report = new LearningReport(1, ProposalMethod.DETERMINISTIC, size, List.of("a warning"), List.of(),
                List.of(), List.of(new LearningReport.Group(groupNo, small, members, MIL_STD)),
                List.of(new LearningReport.ProfileRef(MIL_STD, "mil-std", 2, true)), 1000);
        return new Group(new Result(report, List.of(existing), placed, Map.of()), evaluated, roles);
    }

    private static Claim claim(ProposalMethod method) {
        return new Claim(SESSION, UUID.randomUUID(), method, 1);
    }

    private static Map<UUID, ProfileRow> rows() {
        return Map.of(MIL_STD, BASELINE);
    }

    private static NewProposal generated(Result r) {
        return r.proposals().stream().filter(p -> p.generator() == ProposalGenerator.DETERMINISTIC).findFirst()
                .orElseThrow();
    }

    @Test
    void aGeneratedProposalStandsBesideTheExistingOneScoredOnTheWholeGroup() {
        Group g = group(6, 0.9, false);
        FakeGenerator generator = new FakeGenerator();

        Result r = analyzer(LearningTestProperties.defaults(), generator)
                .generate(claim(ProposalMethod.DETERMINISTIC), g.result(), g.evaluated(), rows(), NOTHING::run, 0);

        assertThat(r.proposals()).extracting(NewProposal::generator)
                .containsExactly(ProposalGenerator.EXISTING, ProposalGenerator.DETERMINISTIC);
        NewProposal p = generated(r);
        assertThat(p.trainScore()).isEqualTo(0.9);
        assertThat(p.holdoutScore()).isEqualTo(0.9);
        assertThat(p.baselineTrainScore()).isEqualTo(0.7);
        assertThat(p.baselineProfileId()).isEqualTo(MIL_STD);
        assertThat(p.flags()).isEmpty();
        assertThat(p.generatorVersion()).isEqualTo("induction-test");
        assertThat(p.profile().name()).isEqualTo("induced-0193c0de-g1");
        assertThat(p.profile().source()).isEqualTo("name: 'induced-0193c0de-g1'\n");
        assertThat(p.profile().definition()).isEqualTo("{\"name\":\"induced-0193c0de-g1\"}");
        assertThat(p.profile().sha256()).isEqualTo(LearningAnalyzer.sha256(p.profile().source())).hasSize(64);
        LearningReport.Evidence evidence = JSON.readValue(p.evidence(), LearningReport.Evidence.class);
        assertThat(evidence.documents()).hasSize(6);
        assertThat(evidence.ranking()).isEmpty();
        assertThat(evidence.generation().steps()).extracting(LearningReport.Step::move).containsExactly("add paragraph");
        assertThat(r.report().warnings()).containsExactly("a warning");
        assertThat(r.placed()).isEqualTo(g.result().placed());
    }

    @Test
    void theGeneratorSeesOnlyTrainingSamplesWithTheBaselinesChunkingAndPageLabels() {
        Group g = group(6, 0.9, false);
        FakeGenerator generator = new FakeGenerator();

        analyzer(LearningTestProperties.defaults(), generator)
                .generate(claim(ProposalMethod.DETERMINISTIC), g.result(), g.evaluated(), rows(), NOTHING::run, 0);

        ProfileGenerator.GenerationRequest request = generator.requests.getFirst();
        assertThat(request.documents()).extracting(ProfileGenerator.TrainingDocument::documentId)
                .allMatch(id -> g.roles().get(id) == SampleRole.TRAIN)
                .hasSize((int) g.roles().values().stream().filter(SampleRole.TRAIN::equals).count());
        assertThat(request.chunking()).containsEntry("targetTokens", 400).containsEntry("maxTokens", 800);
        assertThat(request.baselineName()).isEqualTo("mil-std");
        assertThat(request.baselineSource()).isEqualTo(BASELINE.source());
        assertThat(request.sessionId()).isEqualTo(SESSION);
        assertThat(request.documents()).filteredOn(ProfileGenerator.TrainingDocument::pageLabels)
                .extracting(ProfileGenerator.TrainingDocument::filename)
                .allMatch(name -> Integer.parseInt(name.substring(3, name.indexOf('.'))) % 2 == 0);
    }

    @Test
    void theGeneratorIsGivenAtMostMaxDocumentsAndEveryListIsLoadedOnce() {
        Group g = group(12, 0.9, false);
        FakeGenerator generator = new FakeGenerator();

        analyzer(LearningTestProperties.withMaxDocuments(3), generator)
                .generate(claim(ProposalMethod.DETERMINISTIC), g.result(), g.evaluated(), rows(), NOTHING::run, 0);

        List<UUID> given = generator.requests.getFirst().documents().stream()
                .map(ProfileGenerator.TrainingDocument::documentId).toList();
        assertThat(given).hasSize(3).isEqualTo(LearningAnalyzer.searchDocuments(g.roles(), 3));
        assertThat(loads).hasSize(12).doesNotHaveDuplicates();
    }

    @Test
    void theSameGroupGivesTheGeneratorTheSameDocuments() {
        Group g = group(12, 0.9, false);

        assertThat(LearningAnalyzer.searchDocuments(g.roles(), 3))
                .isEqualTo(LearningAnalyzer.searchDocuments(new LinkedHashMap<>(g.roles()), 3))
                .isSubsetOf(g.roles().keySet());
        assertThat(LearningAnalyzer.searchDocuments(g.roles(), 100))
                .hasSize((int) g.roles().values().stream().filter(SampleRole.TRAIN::equals).count());
    }

    @Test
    void aProfileNoBetterThanTheBaselineIsStillProposedWithItsFlags() {
        Group g = group(3, 0.72, true);

        NewProposal p = generated(analyzer(LearningTestProperties.defaults(), new FakeGenerator())
                .generate(claim(ProposalMethod.DETERMINISTIC), g.result(), g.evaluated(), rows(), NOTHING::run, 0));

        assertThat(p.flags()).containsExactlyInAnyOrder(ProposalFlag.NOT_BETTER, ProposalFlag.UNVALIDATED,
                ProposalFlag.SMALL_GROUP);
    }

    @Test
    void aGeneratorFailingOnAGroupIsAWarningAndTheExistingProposalStands() {
        Group g = group(6, 0.9, false);
        FakeGenerator failing = new FakeGenerator(r -> {
            throw new IllegalStateException("no rule parsed");
        });

        Result r = analyzer(LearningTestProperties.defaults(), failing)
                .generate(claim(ProposalMethod.DETERMINISTIC), g.result(), g.evaluated(), rows(), NOTHING::run, 0);

        assertThat(r.proposals()).extracting(NewProposal::generator).containsExactly(ProposalGenerator.EXISTING);
        assertThat(r.report().warnings()).containsExactly("a warning",
                "Group 1: the DETERMINISTIC generator failed (IllegalStateException: no rule parsed); "
                        + "the group's other proposals stand.");
    }

    @Test
    void aGeneratorWithNothingToProposeLeavesAWarning() {
        Group g = group(6, 0.9, false);

        Result r = analyzer(LearningTestProperties.defaults(), new FakeGenerator(req -> Optional.empty()))
                .generate(claim(ProposalMethod.DETERMINISTIC), g.result(), g.evaluated(), rows(), NOTHING::run, 0);

        assertThat(r.proposals()).hasSize(1);
        assertThat(r.report().warnings()).last().asString()
                .isEqualTo("Group 1: the DETERMINISTIC generator found nothing to propose; the existing profile stands.");
    }

    @Test
    void aLostLeaseStopsTheAnalysis() {
        Group g = group(6, 0.9, false);
        LearningAnalyzer analyzer = analyzer(LearningTestProperties.defaults(), new FakeGenerator());

        assertThatThrownBy(() -> analyzer.generate(claim(ProposalMethod.DETERMINISTIC), g.result(), g.evaluated(), rows(),
                () -> {
                    throw new LeaseLost(SESSION);
                }, 0)).isInstanceOf(LeaseLost.class);
    }

    @Test
    void aMethodWhoseGeneratorIsMissingSaysSo() {
        Group g = group(6, 0.9, false);

        Result r = analyzer(LearningTestProperties.defaults(), new FakeGenerator())
                .generate(claim(ProposalMethod.LLM), g.result(), g.evaluated(), rows(), NOTHING::run, 0);

        assertThat(r.proposals()).hasSize(1);
        assertThat(r.report().warnings()).last().asString()
                .isEqualTo("The chat model generator is not available on this instance; no LLM proposals were made.");
    }

    @Test
    void eachMethodAsksForItsGenerators() {
        assertThat(LearningAnalyzer.generatorsFor(ProposalMethod.DETERMINISTIC))
                .containsExactly(ProposalGenerator.DETERMINISTIC);
        assertThat(LearningAnalyzer.generatorsFor(ProposalMethod.LLM)).containsExactly(ProposalGenerator.LLM);
        assertThat(LearningAnalyzer.generatorsFor(ProposalMethod.BOTH))
                .containsExactly(ProposalGenerator.DETERMINISTIC, ProposalGenerator.LLM);
    }

    @Test
    void twoGeneratorsOfOneKindAreRefused() {
        assertThatThrownBy(() -> analyzer(LearningTestProperties.defaults(), new FakeGenerator(), new FakeGenerator()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("DETERMINISTIC");
    }

    /** An LLM generator whose model server is down. */
    private static final class UnavailableModel implements ProfileGenerator {
        int calls;

        @Override
        public ProposalGenerator kind() {
            return ProposalGenerator.LLM;
        }

        @Override
        public String version() {
            return "llm-test";
        }

        @Override
        public Optional<GeneratedProfile> generate(GenerationRequest request, Runnable heartbeat) {
            calls++;
            throw new LlmException.Unavailable("connection refused", null);
        }
    }

    @Test
    void anUnavailableModelServerStopsThatGeneratorAndLeavesTheOthers() {
        Group g = twoGroups(6);
        UnavailableModel llm = new UnavailableModel();
        FakeGenerator induction = new FakeGenerator();

        Result r = analyzer(LearningTestProperties.defaults(), induction, llm)
                .generate(claim(ProposalMethod.BOTH), g.result(), g.evaluated(), rows(), NOTHING::run, 0);

        assertThat(llm.calls).as("tried on group 1 only").isEqualTo(1);
        assertThat(induction.requests).hasSize(2);
        assertThat(r.proposals()).extracting(NewProposal::generator).containsExactly(ProposalGenerator.EXISTING,
                ProposalGenerator.EXISTING, ProposalGenerator.DETERMINISTIC, ProposalGenerator.DETERMINISTIC);
        assertThat(r.report().warnings()).last().asString().startsWith(
                "The LLM generator stopped at group 1: the model server is unavailable (connection refused).");
    }

    @Test
    void aGeneratedProfileCarriesItsModelOntoTheProposal() {
        Group g = group(6, 0.9, false);
        ModelUse model = new ModelUse("qwen3-32b", "0a1b2c3d4e5f", 52_000, 9_000);
        FakeGenerator generator = new FakeGenerator(r -> Optional.of(new ProfileGenerator.GeneratedProfile("llm-0193c0de-g1",
                "name: 'llm-0193c0de-g1'\n", Map.of("name", "llm-0193c0de-g1"), 0.9,
                new LearningReport.Generation(List.of(), 0, 0, 1, false, List.of(), List.of(), 1,
                        List.of(new LearningReport.Round(1, 0.9, 1, List.of()))), model)));

        NewProposal p = generated(analyzer(LearningTestProperties.defaults(), generator)
                .generate(claim(ProposalMethod.DETERMINISTIC), g.result(), g.evaluated(), rows(), NOTHING::run, 0));

        assertThat(p.model()).isEqualTo(model);
        assertThat(JSON.readValue(p.evidence(), LearningReport.Evidence.class).generation().rounds())
                .singleElement().extracting(LearningReport.Round::repairs).isEqualTo(1);
    }
}
