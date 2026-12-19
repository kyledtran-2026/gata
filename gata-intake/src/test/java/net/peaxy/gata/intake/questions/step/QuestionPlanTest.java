package net.peaxy.gata.intake.questions.step;

import net.peaxy.gata.intake.chunking.ChunkKind;
import net.peaxy.gata.intake.chunking.GenerationStatus;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import net.peaxy.gata.intake.questions.settings.QuestionSettings;
import net.peaxy.gata.intake.questions.step.QuestionPlan.Candidate;
import net.peaxy.gata.intake.questions.step.QuestionPlan.StoredSet;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class QuestionPlanTest {

    private static final QuestionSettings TEN =
            new QuestionSettings(10, Map.of(), EnumSet.of(ChunkKind.TEXT, ChunkKind.FIGURE), 40);
    private static final String MODEL = "gemma-4-31B";
    private static final String PROMPT = "abc123abc123";
    private static final Instant BEFORE = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant REFRESHED = Instant.parse("2026-12-05T00:00:00Z");

    private final Candidate text = candidate(1, ChunkKind.TEXT, 200);
    private final Candidate figure = candidate(2, ChunkKind.FIGURE, 60);
    private final Candidate rows = candidate(3, ChunkKind.TABLE_ROWS, 300);
    private final Candidate shortText = candidate(4, ChunkKind.TEXT, 12);

    @Test
    void selectsByKindAndLength() {
        QuestionPlan plan = plan(List.of(text, figure, rows, shortText), Map.of(), Refresh.NONE);

        assertThat(plan.selected()).containsExactly(text, figure);
        assertThat(plan.missing()).containsExactly(text, figure);
        assertThat(plan.counts().skippedKind()).isEqualTo(1);
        assertThat(plan.counts().skippedShort()).isEqualTo(1);
        assertThat(plan.delete()).isEmpty();
    }

    @Test
    void aCompleteSetIsKept() {
        QuestionPlan plan = plan(List.of(text), Map.of(text.chunkId(), done(text, 10, BEFORE)), Refresh.NONE);

        assertThat(plan.missing()).isEmpty();
        assertThat(plan.delete()).isEmpty();
        assertThat(plan.trim()).isEmpty();
        assertThat(plan.counts().kept()).isEqualTo(1);
    }

    @Test
    void setsOfChunksNoLongerSelectedAreDeleted() {
        QuestionPlan plan = plan(List.of(rows, shortText),
                Map.of(rows.chunkId(), done(rows, 10, BEFORE), shortText.chunkId(), done(shortText, 10, BEFORE)),
                Refresh.NONE);

        assertThat(plan.delete()).containsExactlyInAnyOrder(rows.chunkId(), shortText.chunkId());
        assertThat(plan.counts().unselectedDeleted()).isEqualTo(2);
        assertThat(plan.missing()).isEmpty();
    }

    @Test
    void failedSetsAreAlwaysRetried() {
        QuestionPlan plan = plan(List.of(text), Map.of(text.chunkId(), failed(text)), Refresh.NONE);

        assertThat(plan.delete()).containsExactly(text.chunkId());
        assertThat(plan.missing()).containsExactly(text);
        assertThat(plan.counts().failedRedone()).isEqualTo(1);
    }

    @Test
    void staleRedoesSetsOfAnotherPromptVersionOrModel() {
        Map<UUID, StoredSet> sets = Map.of(
                text.chunkId(), new StoredSet(text.chunkId(), GenerationStatus.DONE, 10, MODEL, "otherprompt1", BEFORE),
                figure.chunkId(), new StoredSet(figure.chunkId(), GenerationStatus.DONE, 10, "gemma-4-12b", PROMPT, BEFORE));
        Candidate current = candidate(5, ChunkKind.TEXT, 100);
        Map<UUID, StoredSet> all = new HashMap<>(sets);
        all.put(current.chunkId(), done(current, 10, BEFORE));

        QuestionPlan plan = plan(List.of(text, figure, current), all, new Refresh(Refresh.Mode.STALE, REFRESHED));

        assertThat(plan.delete()).containsExactlyInAnyOrder(text.chunkId(), figure.chunkId());
        assertThat(plan.counts().refreshRedone()).isEqualTo(2);
        assertThat(plan.counts().kept()).isEqualTo(1);
    }

    @Test
    void withoutARefreshAStaleSetIsKept() {
        QuestionPlan plan = plan(List.of(text),
                Map.of(text.chunkId(), new StoredSet(text.chunkId(), GenerationStatus.DONE, 10, MODEL, "otherprompt1", BEFORE)),
                Refresh.NONE);

        assertThat(plan.missing()).isEmpty();
    }

    @Test
    void allRedoesOnlySetsWrittenBeforeTheRefresh() {
        Instant afterRefresh = REFRESHED.plusSeconds(60);
        QuestionPlan plan = plan(List.of(text, figure),
                Map.of(text.chunkId(), done(text, 10, BEFORE), figure.chunkId(), done(figure, 10, afterRefresh)),
                new Refresh(Refresh.Mode.ALL, REFRESHED));

        // figure was written by an earlier attempt of this refresh: a retry continues, it does not start over.
        assertThat(plan.delete()).containsExactly(text.chunkId());
    }

    @Test
    void aSetAskedForFewerIsRegeneratedAndOneAskedForMoreIsTrimmed() {
        QuestionPlan plan = plan(List.of(text, figure),
                Map.of(text.chunkId(), done(text, 5, BEFORE), figure.chunkId(), done(figure, 15, BEFORE)),
                Refresh.NONE);

        assertThat(plan.delete()).containsExactly(text.chunkId());
        assertThat(plan.missing()).containsExactly(text);
        assertThat(plan.trim()).containsExactly(Map.entry(figure.chunkId(), 10));
        assertThat(plan.counts().tooFewRedone()).isEqualTo(1);
        assertThat(plan.counts().trimmed()).isEqualTo(1);
    }

    @Test
    void eachKindIsComparedWithItsOwnCount() {
        // The default figure count of 5: a figure set of 10 written before per-kind counts is trimmed, not regenerated.
        QuestionSettings settings = new QuestionSettings(10, Map.of(ChunkKind.FIGURE, 5),
                EnumSet.of(ChunkKind.TEXT, ChunkKind.FIGURE), 40);

        QuestionPlan plan = QuestionPlan.of(List.of(text, figure),
                Map.of(text.chunkId(), done(text, 10, BEFORE), figure.chunkId(), done(figure, 10, BEFORE)),
                settings, Refresh.NONE, MODEL, PROMPT);

        assertThat(plan.trim()).containsExactly(Map.entry(figure.chunkId(), 5));
        assertThat(plan.counts().kept()).as("text keeps its 10").isEqualTo(1);
        assertThat(plan.missing()).isEmpty();
    }

    @Test
    void aKindWithACountOfZeroIsSkippedAndItsSetDeleted() {
        QuestionSettings noFigures = new QuestionSettings(10, Map.of(ChunkKind.FIGURE, 0),
                EnumSet.of(ChunkKind.TEXT, ChunkKind.FIGURE), 40);

        QuestionPlan plan = QuestionPlan.of(List.of(text, figure), Map.of(figure.chunkId(), done(figure, 5, BEFORE)),
                noFigures, Refresh.NONE, MODEL, PROMPT);

        assertThat(plan.selected()).containsExactly(text);
        assertThat(plan.delete()).containsExactly(figure.chunkId());
        assertThat(plan.counts().skippedKind()).isEqualTo(1);
    }

    @Test
    void missingKeepsDocumentOrder() {
        QuestionPlan plan = plan(List.of(text, figure), Map.of(text.chunkId(), failed(text)), Refresh.NONE);

        assertThat(plan.missing()).containsExactly(text, figure);
    }

    private static QuestionPlan plan(List<Candidate> chunks, Map<UUID, StoredSet> sets, Refresh refresh) {
        return QuestionPlan.of(chunks, sets, TEN, refresh, MODEL, PROMPT);
    }

    private static Candidate candidate(int ordinal, ChunkKind kind, int tokens) {
        return new Candidate(UUID.randomUUID(), ordinal, kind, "Manual", "text " + ordinal, tokens);
    }

    private static StoredSet done(Candidate c, int requested, Instant created) {
        return new StoredSet(c.chunkId(), GenerationStatus.DONE, requested, MODEL, PROMPT, created);
    }

    private static StoredSet failed(Candidate c) {
        return new StoredSet(c.chunkId(), GenerationStatus.FAILED, 10, MODEL, PROMPT, BEFORE);
    }
}
