package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.learning.LearningAnalyzer.Evaluated;
import net.peaxy.gata.intake.learning.LearningAnalyzer.ProfileResult;
import net.peaxy.gata.intake.learning.LearningAnalyzer.Result;
import net.peaxy.gata.intake.learning.LearningSessionRepository.AnalysisSample;
import net.peaxy.gata.intake.learning.LearningSessionRepository.Claim;
import net.peaxy.gata.intake.learning.LearningSessionRepository.NewProposal;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link LearningAnalyzer#assemble} on samples scored by hand: four main volumes that mil-std fits,
 * three appendices that generic fits, a foldout volume no profile finds structure in, a sample whose
 * parsing failed, one still parsing, and one a person excluded.
 */
class LearningAnalyzerTest {

    private static final LearningReport.ProfileRef GENERIC =
            new LearningReport.ProfileRef(UUID.nameUUIDFromBytes("generic".getBytes()), "generic", 3, true);
    private static final LearningReport.ProfileRef MIL_STD =
            new LearningReport.ProfileRef(UUID.nameUUIDFromBytes("mil-std".getBytes()), "mil-std", 2, true);
    private static final List<LearningReport.ProfileRef> PROFILES = List.of(GENERIC, MIL_STD);
    private static final Claim CLAIM = new Claim(UUID.randomUUID(), UUID.randomUUID(), ProposalMethod.BOTH, 2);

    private int next;

    private AnalysisSample sample(String name, SampleState state, @Nullable SampleExclusion reason,
                                  @Nullable Integer pin) {
        return new AnalysisSample(UUID.nameUUIDFromBytes((name + next++).getBytes()), name, "prefix/" + name + "/",
                state, reason, pin);
    }

    /** A parsed sample scored with generic and mil-std; 100 pages, sections per profile as given. */
    private Evaluated scored(String name, double generic, double milStd, int genericSections, int milStdSections,
                             boolean labels, @Nullable Integer pin) {
        Map<UUID, ProfileResult> byProfile = new LinkedHashMap<>();
        byProfile.put(GENERIC.profileId(), new ProfileResult(generic, labels ? 0.5 : null, labels, false, genericSections));
        byProfile.put(MIL_STD.profileId(), new ProfileResult(milStd, labels ? 0.9 : null, labels, labels, milStdSections));
        return new Evaluated(sample(name, SampleState.PARSED, null, pin), byProfile, 100, 400);
    }

    private Evaluated main(String name) {
        return scored(name, 0.45, 0.80, 150, 300, true, null);
    }

    private Evaluated appendix(String name) {
        return scored(name, 0.78, 0.40, 200, 120, true, null);
    }

    private static String json(Object value) {
        return "{\"" + value.getClass().getSimpleName() + "\":true}";
    }

    private static Result assemble(List<Evaluated> evaluated, List<AnalysisSample> waiting, List<AnalysisSample> failed,
                                   List<AnalysisSample> excluded, LearningProperties props) {
        return LearningAnalyzer.assemble(CLAIM, evaluated, waiting, List.of(), failed, excluded, PROFILES, props,
                LearningAnalyzerTest::json, 1234);
    }

    @Test
    void familiesBecomeGroupsEachWithItsExistingProfile() {
        List<Evaluated> mains = List.of(main("010"), main("020"), main("030"), main("031"));
        List<Evaluated> appendices = List.of(appendix("A"), appendix("B"), appendix("C"));
        List<Evaluated> all = new ArrayList<>(mains);
        all.addAll(appendices);

        Result result = assemble(all, List.of(), List.of(), List.of(), LearningTestProperties.withMinSamples(5));

        assertEquals(2, result.report().groups().size());
        LearningReport.Group first = result.report().groups().get(0);
        LearningReport.Group second = result.report().groups().get(1);
        assertEquals(MIL_STD.profileId(), first.bestProfileId());
        assertEquals(GENERIC.profileId(), second.bestProfileId());
        assertEquals(mains.stream().map(e -> e.sample().documentId()).toList(),
                first.documents().stream().map(LearningReport.Member::documentId).toList());

        assertEquals(2, result.proposals().size());
        NewProposal mainProposal = result.proposals().getFirst();
        assertEquals(1, mainProposal.groupNo());
        assertEquals(ProposalGenerator.EXISTING, mainProposal.generator());
        assertEquals(MIL_STD.profileId(), mainProposal.baselineProfileId());
        assertEquals(0.80, mainProposal.trainScore(), 1e-9);
        assertEquals(mainProposal.trainScore(), mainProposal.baselineTrainScore(), 1e-9, "EXISTING is its own baseline");
        assertEquals(0.80, (double) mainProposal.holdoutScore(), 1e-9, "a group of 4 holds one back");
        assertEquals(0.9, (double) mainProposal.agreement(), 1e-9);
        assertEquals(LearningAnalyzer.EXISTING_VERSION, mainProposal.generatorVersion());
        assertEquals(1600, mainProposal.durationMs(), "the group's scoring time");
        assertTrue(mainProposal.flags().isEmpty());

        NewProposal appendixProposal = result.proposals().get(1);
        assertTrue(appendixProposal.flags().contains(ProposalFlag.UNVALIDATED), "a group of 3 has no holdout");
        assertEquals(null, appendixProposal.holdoutScore());
        assertEquals("{\"Evidence\":true}", appendixProposal.evidence());

        assertEquals(7, result.placed().size());
        long holdouts = result.placed().values().stream().filter(p -> p.role() == SampleRole.HOLDOUT).count();
        assertEquals(1, holdouts);
        assertTrue(result.excluded().isEmpty());
        assertTrue(result.report().warnings().isEmpty(), result.report().warnings().toString());
        assertEquals(7, result.report().samplesUsed());
        assertEquals(1234, result.report().durationMs());
        assertEquals(2, result.report().analysisNo());
        assertEquals(ProposalMethod.BOTH, result.report().method());
    }

    @Test
    void aFoldoutVolumeAndAFailedSampleAreExcludedAndOthersListed() {
        Evaluated foldout = scored("foldout", 0.20, 0.15, 10, 8, false, null);
        AnalysisSample failed = sample("broken", SampleState.FAILED, null, null);
        AnalysisSample waiting = sample("late", SampleState.WAITING, null, null);
        AnalysisSample byPerson = sample("draft", SampleState.EXCLUDED, SampleExclusion.EXCLUDED_BY_USER, null);
        List<Evaluated> all = List.of(main("010"), foldout, main("020"), main("030"));

        Result result = assemble(all, List.of(waiting), List.of(failed), List.of(byPerson), LearningTestProperties.defaults());

        assertEquals(Map.of(foldout.sample().documentId(), SampleExclusion.NO_STRUCTURE,
                failed.documentId(), SampleExclusion.PARSE_FAILED), result.excluded(),
                "the person's exclusion is already stored");
        assertEquals(List.of(SampleExclusion.EXCLUDED_BY_USER, SampleExclusion.PARSE_FAILED, SampleExclusion.NO_STRUCTURE),
                result.report().excluded().stream().map(LearningReport.Excluded::reason).toList());
        assertEquals(List.of(waiting.documentId()),
                result.report().waiting().stream().map(LearningReport.SampleRef::documentId).toList());
        assertFalse(result.placed().containsKey(foldout.sample().documentId()));
        assertEquals(1, result.report().groups().size());

        List<String> warnings = result.report().warnings();
        assertEquals(2, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).startsWith("4 samples were analyzed; with fewer than 10"), warnings.get(0));
        assertTrue(warnings.get(1).startsWith("1 samples are still parsing"), warnings.get(1));
    }

    @Test
    void aSmallGroupIsFlaggedAndWarnedAbout() {
        List<Evaluated> all = List.of(main("010"), main("020"), main("030"), appendix("A"));

        Result result = assemble(all, List.of(), List.of(), List.of(), LearningTestProperties.withMinSamples(1));

        LearningReport.Group small = result.report().groups().get(1);
        assertTrue(small.small());
        assertTrue(result.proposals().get(1).flags().contains(ProposalFlag.SMALL_GROUP));
        assertTrue(result.report().warnings().getFirst().startsWith("1 groups have fewer than 3 samples"));
    }

    @Test
    void pinsKeepAPersonsGroupAndAreReported() {
        // A person moved an appendix to the main volumes' group: both carry pin 1. Unpinned main
        // volumes may still join them; the appendix may not end up anywhere else.
        Evaluated pinnedAppendix = scored("A", 0.78, 0.40, 200, 120, true, 1);
        Evaluated pinnedMain = scored("010", 0.45, 0.80, 150, 300, true, 1);
        List<Evaluated> all = List.of(pinnedMain, pinnedAppendix, main("020"), main("030"), appendix("B"));

        Result result = assemble(all, List.of(), List.of(), List.of(), LearningTestProperties.withMinSamples(1));

        LearningReport.Group pinned = result.report().groups().stream()
                .filter(g -> g.documents().stream().anyMatch(m -> m.documentId().equals(pinnedAppendix.sample().documentId())))
                .findFirst().orElseThrow();
        List<UUID> members = pinned.documents().stream().map(LearningReport.Member::documentId).toList();
        assertTrue(members.contains(pinnedMain.sample().documentId()), members.toString());
        LearningReport.Member appendixMember = pinned.documents().stream()
                .filter(m -> m.documentId().equals(pinnedAppendix.sample().documentId())).findFirst().orElseThrow();
        assertEquals(1, (int) appendixMember.pinNo());
    }

    @Test
    void theCandidateTakesLabelsFromAnyProfileAndSectionsFromTheBest() {
        Map<UUID, ProfileResult> byProfile = new LinkedHashMap<>();
        byProfile.put(GENERIC.profileId(), new ProfileResult(0.3, null, false, true, 40));
        byProfile.put(MIL_STD.profileId(), new ProfileResult(0.7, 0.8, true, false, 250));
        Evaluated e = new Evaluated(sample("x", SampleState.PARSED, null, 7), byProfile, 50, 10);

        SampleGrouper.Candidate c = LearningAnalyzer.candidate(e);

        assertEquals(MIL_STD.profileId(), c.bestProfileId());
        assertEquals(5.0, c.headingsPerPage(), 1e-9, "250 sections of the best profile over 50 pages");
        assertTrue(c.features().containsKey("pageLabels"));
        assertTrue(c.features().containsKey("contents"));
        assertEquals(7, (int) c.pin());
    }

    @Test
    void aDocumentWithoutPagesHasNoHeadingsPerPage() {
        Map<UUID, ProfileResult> byProfile = new LinkedHashMap<>();
        byProfile.put(GENERIC.profileId(), new ProfileResult(0.3, null, false, false, 4));
        Evaluated e = new Evaluated(sample("empty", SampleState.PARSED, null, null), byProfile, 0, 1);

        assertEquals(0.0, LearningAnalyzer.candidate(e).headingsPerPage(), 1e-9);
    }
}
