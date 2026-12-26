package net.peaxy.gata.intake.facets;

import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.intake.chunking.GenerationStatus;
import net.peaxy.gata.intake.facets.DocumentFacetRepository.StoredSet;
import net.peaxy.gata.intake.facets.DocumentFacetRepository.Totals;
import net.peaxy.gata.intake.ingestion.RunRefreshRepository;
import net.peaxy.gata.intake.ingestion.step.ItemCounts;
import net.peaxy.gata.intake.ingestion.step.ModelService;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import net.peaxy.gata.intake.ingestion.step.RunContext;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.ingestion.step.StepProgress;
import net.peaxy.gata.intake.ingestion.step.StepResult;
import net.peaxy.gata.intake.llm.failure.ItemRef;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** When step 650 asks the model, and what it does with each outcome. Fakes stand in for the database and the model. */
class DocumentFacetStepHandlerTest {

    private static final UUID RUN = UUID.fromString("0195f0c2-0000-7000-8000-000000000650");
    private static final UUID DOCUMENT = UUID.fromString("0195f0c2-0000-7000-8000-00000000d0c1");
    private static final String MODEL = "gemma";
    private static final Instant ASKED = Instant.parse("2026-12-24T12:00:00Z");
    private static final FacetInput.Document TEXT = new FacetInput.Document("520.pdf", "520", null, List.of(), List.of(),
            List.of(new FacetInput.Passage(0, "Model 520")));
    private static final String SHA = FacetInput.of(TEXT, 5, 8000).sha256();

    private final FakeRepository repository = new FakeRepository();
    private final FakeProposer proposer = new FakeProposer();
    private Refresh refresh = Refresh.NONE;
    private boolean leaseHeld = true;

    @Test
    void anAnswerIsStoredAndCounted() {
        StepResult.Done done = assertInstanceOf(StepResult.Done.class, execute(true));

        assertEquals(List.of("stored " + SHA), repository.calls);
        assertEquals(ItemCounts.allOk(1), done.items());
        assertEquals(1, done.details().get("refused"));
    }

    @Test
    void anAnswerWithoutFacetsIsDoneToo() {
        proposer.outcome = new FacetProposer.Result(new FacetEvidence.Checked(List.of(), List.of()), 5, null, null);

        assertEquals(ItemCounts.allOk(1), assertInstanceOf(StepResult.Done.class, execute(true)).items());
    }

    @Test
    void anUnchangedDocumentIsNotAskedAgain() {
        repository.set = set(GenerationStatus.DONE, SHA, MODEL, FacetPrompt.VERSION);
        refresh = new Refresh(Refresh.Mode.STALE, ASKED.plusSeconds(60));

        StepResult.Done done = assertInstanceOf(StepResult.Done.class, execute(true));

        assertEquals(0, proposer.asked);
        assertEquals(true, done.details().get("kept"));
        assertEquals(List.of(), repository.calls);
    }

    @Test
    void aChangedTextModelOrPromptAFailureAndAnAllRefreshAreAskedAgain() {
        List<StoredSet> outdated = List.of(
                set(GenerationStatus.DONE, "0".repeat(64), MODEL, FacetPrompt.VERSION),
                set(GenerationStatus.DONE, SHA, "older", FacetPrompt.VERSION),
                set(GenerationStatus.DONE, SHA, MODEL, "older"),
                set(GenerationStatus.FAILED, SHA, MODEL, FacetPrompt.VERSION));
        for (StoredSet set : outdated) {
            repository.set = set;
            execute(true);
        }
        assertEquals(4, proposer.asked);

        repository.set = set(GenerationStatus.DONE, SHA, MODEL, FacetPrompt.VERSION);
        refresh = new Refresh(Refresh.Mode.ALL, ASKED.plusSeconds(60));
        execute(true);
        assertEquals(5, proposer.asked);
    }

    @Test
    void anUnusableAnswerLeavesAGapNotAFailedRun() {
        proposer.outcome = new FacetProposer.Failure("cut off", 5, List.of());

        StepResult.Done done = assertInstanceOf(StepResult.Done.class, execute(true));

        assertEquals(List.of("failed document"), repository.calls);
        assertEquals(new ItemCounts(1, 0, 1, 0, "cut off"), done.items());
    }

    @Test
    void aServerThatIsDownPausesTheChatService() {
        proposer.down = new LlmException.Unavailable("connection refused", null);

        StepResult.Paused paused = assertInstanceOf(StepResult.Paused.class, execute(true));

        assertEquals(ModelService.CHAT, paused.service());
        assertEquals(List.of(), repository.calls);
    }

    @Test
    void aLostLeaseStoresNothing() {
        leaseHeld = false;

        assertThrows(CancellationException.class, () -> execute(true));
        assertEquals(List.of(), repository.calls);
    }

    @Test
    void switchedOffItAsksAndStoresNothing() {
        assertInstanceOf(StepResult.Done.class, execute(false));

        assertEquals(0, proposer.asked);
        assertTrue(repository.calls.isEmpty());
    }

    private StepResult execute(boolean enabled) {
        FacetProperties props = new FacetProperties(enabled, 4096, 8000, 5);
        RunRefreshRepository refreshes = new RunRefreshRepository(null) {
            @Override
            public Refresh forRun(UUID runId) {
                return refresh;
            }
        };
        return new DocumentFacetStepHandler(repository, proposer, props, refreshes, StepProgress.NONE)
                .execute(new RunContext(RUN, "worker-1", Step.DOCUMENT_FACETS, 1, "p/520/v1/r1/", DOCUMENT, "520",
                        "520.pdf", "pdf", 1, "sources/520.pdf", 1L, "application/pdf", null, null, () -> leaseHeld));
    }

    private static StoredSet set(GenerationStatus status, String sha, String model, String promptVersion) {
        return new StoredSet(status, sha, model, promptVersion, ASKED);
    }

    private static final class FakeRepository extends DocumentFacetRepository {

        private final List<String> calls = new ArrayList<>();
        private @Nullable StoredSet set;

        FakeRepository() {
            super(null, null, null);
        }

        @Override
        public FacetInput.Document document(UUID runId) {
            return TEXT;
        }

        @Override
        public Optional<StoredSet> set(UUID documentId) {
            return Optional.ofNullable(set);
        }

        @Override
        public Totals totals(UUID documentId) {
            return new Totals(1, 0, 0);
        }

        @Override
        public void store(UUID runId, UUID documentId, String sha, String model, String promptVersion,
                          FacetProposer.Result result) {
            calls.add("stored " + sha);
        }

        @Override
        public void storeFailure(UUID runId, UUID documentId, String sha, String model, String promptVersion,
                                 FacetProposer.Failure failure, ItemRef item) {
            calls.add("failed " + item.key());
        }
    }

    private static final class FakeProposer extends FacetProposer {

        private int asked;
        private @Nullable LlmException down;
        private Outcome outcome = new Result(new FacetEvidence.Checked(List.of(),
                List.of(new FacetEvidence.Refused("MODEL", "589", "Model 520", "not in the evidence"))), 5, 900, 60);

        FakeProposer() {
            super(null, new FacetProperties(true, 4096, 8000, 5));
        }

        @Override
        public String model() {
            return MODEL;
        }

        @Override
        public Outcome propose(FacetInput input) {
            asked++;
            if (down != null) {
                throw down;
            }
            return outcome;
        }
    }
}
