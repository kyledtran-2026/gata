package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.CompletedDocument;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.ProfileRow;
import net.peaxy.gata.intake.extraction.profile.RerunSuggestionService.Suggestion;
import net.peaxy.gata.intake.extraction.profile.RerunSuggestionService.Suggestions;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.Block;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.RichText;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RerunSuggestionServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-20T12:00:00Z");
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final ProfileRow GENERIC = new ProfileRow(UUID.randomUUID(), null, "generic", 3, "Commercial manuals",
            "name: generic\n", "0".repeat(64), true, NOW);
    private static final ProfileRow INDUCED = new ProfileRow(UUID.randomUUID(), CUSTOMER, "peterbilt-service", 1,
            "Peterbilt Trucks service manuals", "name: peterbilt-service\n", "1".repeat(64), false, NOW);
    /** A PDF's steps: 310 is the first to build the structure. */
    private static final List<Step> PDF = List.of(Step.UPLOAD, Step.PARSE_MINERU, Step.DESCRIBE_IMAGES,
            Step.REREAD_TABLE_PAGES, Step.EXTRACT_TABLES, Step.CHUNK, Step.EMBED, Step.COMPLETED);
    /** A CSV's steps: no table steps, so chunking is the first. */
    private static final List<Step> CSV = List.of(Step.UPLOAD, Step.PARSE_AUTHORED, Step.CHUNK, Step.EMBED,
            Step.COMPLETED);

    private ExtractionProfileRepository repository;
    private ExtractionProfileService profiles;
    private ExtractionProfileResolver resolver;
    private ContentLists contentLists;
    private RerunSuggestionService service;

    /** Conventions with no heading rules: every profile builds the same structure in these tests. */
    private static PatternConventions conventions(String name) {
        return new PatternConventions(ProfileParser.parse(Map.of("name", name)));
    }

    private static ContentList list() {
        return new ContentList(List.of(new ContentList.Page(0, List.of(
                new Block.Title(new ElementRef(0, 0, BBox.NONE), RichText.of("CHAPTER 3 BRAKES"), 1),
                new Block.Paragraph(new ElementRef(0, 1, BBox.NONE), RichText.of("3-1. INTRODUCTION. This chapter."))))));
    }

    @BeforeEach
    void setUp() {
        repository = mock(ExtractionProfileRepository.class);
        profiles = mock(ExtractionProfileService.class);
        resolver = mock(ExtractionProfileResolver.class);
        contentLists = mock(ContentLists.class);
        service = new RerunSuggestionService(repository, profiles, resolver, contentLists);
        when(repository.projectCustomer(PROJECT)).thenReturn(Optional.of(CUSTOMER));
        when(profiles.row(GENERIC.id())).thenReturn(GENERIC);
        when(profiles.row(INDUCED.id())).thenReturn(INDUCED);
        when(profiles.conventions(GENERIC)).thenReturn(conventions("generic"));
        when(contentLists.load(any())).thenReturn(Optional.of(list()));
    }

    private static CompletedDocument document(String filename, UUID recorded, List<Step> steps) {
        return new CompletedDocument(UUID.randomUUID(), filename, null, UUID.randomUUID(), "runs/" + filename,
                recorded, steps);
    }

    private void nextIs(CompletedDocument d, ProfileRow row, ExtractionProfileResolver.Source source) {
        when(resolver.forDocument(eq(d.documentId()), any()))
                .thenReturn(new ExtractionProfileResolver.Resolved(row, conventions(row.name()), source));
    }

    private void pageIs(CompletedDocument... documents) {
        when(repository.completedDocuments(eq(PROJECT), anyInt(), anyInt())).thenReturn(List.of(documents));
    }

    @Test
    void aDocumentThatKeepsItsProfileIsNotSuggested() {
        CompletedDocument d = document("brakes.pdf", INDUCED.id(), PDF);
        pageIs(d);
        nextIs(d, INDUCED, ExtractionProfileResolver.Source.PROJECT);

        Suggestions s = service.suggest(PROJECT, null, null);

        assertThat(s.suggestions()).isEmpty();
        assertThat(s.checked()).isEqualTo(1);
        assertThat(s.more()).isFalse();
    }

    @Test
    void aDocumentThatChangesGivesBothProfilesTheirScoresAndTheStep() {
        CompletedDocument pdf = document("brakes.pdf", GENERIC.id(), PDF);
        CompletedDocument csv = document("torque.csv", GENERIC.id(), CSV);
        pageIs(pdf, csv);
        nextIs(pdf, INDUCED, ExtractionProfileResolver.Source.CANDIDATES);
        nextIs(csv, INDUCED, ExtractionProfileResolver.Source.PROJECT);

        Suggestions s = service.suggest(PROJECT, null, null);

        assertThat(s.suggestions()).hasSize(2);
        Suggestion first = s.suggestions().getFirst();
        assertThat(first.documentId()).isEqualTo(pdf.documentId());
        assertThat(first.runId()).isEqualTo(pdf.runId());
        assertThat(first.recorded().name()).isEqualTo("generic");
        assertThat(first.next().name()).isEqualTo("peterbilt-service");
        assertThat(first.source()).isEqualTo(ExtractionProfileResolver.Source.CANDIDATES);
        assertThat(first.fromStep()).as("the first step that builds the structure").isEqualTo(Step.REREAD_TABLE_PAGES);
        assertThat(first.recordedScore()).isBetween(0.0, 1.0);
        assertThat(first.nextScore()).isBetween(0.0, 1.0);
        assertThat(s.suggestions().get(1).fromStep()).isEqualTo(Step.CHUNK);
    }

    @Test
    void aRunThatRecordedNoProfileIsLeftOut() {
        CompletedDocument d = document("photo.png", null, PDF);
        pageIs(d);

        Suggestions s = service.suggest(PROJECT, null, null);

        assertThat(s.suggestions()).isEmpty();
        verify(resolver, never()).forDocument(any(), any());
    }

    @Test
    void aDocumentWhoseOutputIsGoneIsNoted() {
        CompletedDocument d = document("brakes.pdf", GENERIC.id(), PDF);
        pageIs(d);
        when(contentLists.load("runs/brakes.pdf")).thenReturn(Optional.empty());

        Suggestions s = service.suggest(PROJECT, null, null);

        assertThat(s.suggestions()).isEmpty();
        assertThat(s.notes()).singleElement().asString().startsWith("brakes.pdf: its parsing output is no longer stored");
    }

    @Test
    void pagesAskForOneMoreToKnowWhetherMoreFollow() {
        List<CompletedDocument> three = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            CompletedDocument d = document("tm-" + i + ".pdf", GENERIC.id(), PDF);
            nextIs(d, GENERIC, ExtractionProfileResolver.Source.PROJECT);
            three.add(d);
        }
        when(repository.completedDocuments(PROJECT, 4, 3)).thenReturn(three);

        Suggestions s = service.suggest(PROJECT, 4, 2);

        assertThat(s.more()).isTrue();
        assertThat(s.checked()).isEqualTo(2);
        assertThat(s.offset()).isEqualTo(4);
        verify(resolver, never()).forDocument(eq(three.get(2).documentId()), any());
    }

    @Test
    void theLimitIsBoundedAndAnUnknownProjectIsNotFound() {
        pageIs();

        service.suggest(PROJECT, -5, 10_000);

        verify(repository).completedDocuments(PROJECT, 0, RerunSuggestionService.MAX_LIMIT + 1);
        UUID unknown = UUID.randomUUID();
        when(repository.projectCustomer(unknown)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.suggest(unknown, null, null)).isInstanceOf(ResponseStatusException.class);
    }
}
