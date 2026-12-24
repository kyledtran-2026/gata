package net.peaxy.gata.intake.extraction.language;

import net.peaxy.gata.intake.extraction.profile.ContentLists;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.ProfileRow;
import net.peaxy.gata.intake.extraction.profile.ExtractionProfileResolver;
import net.peaxy.gata.intake.extraction.profile.TestProfiles;
import net.peaxy.gata.intake.ingestion.step.RunContext;
import net.peaxy.gata.intake.ingestion.step.Step;
import net.peaxy.gata.intake.ingestion.step.StepResult;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.Block;
import net.peaxy.gata.intake.mineru.content.ContentList;
import net.peaxy.gata.intake.mineru.content.ContentListException;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.RichText;
import net.peaxy.gata.intake.objectstore.ObjectStoreException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static net.peaxy.gata.intake.extraction.language.ProjectLanguage.ENGLISH;
import static net.peaxy.gata.intake.extraction.language.ProjectLanguage.FRENCH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** With the real detector, filter and structure builder; what is loaded and the run's language are mocks. */
class LanguageCheckStepHandlerTest {

    private static final UUID RUN = UUID.fromString("0195f0c2-0000-7000-8000-000000000215");
    private static final String PREFIX = "peterbilt/service-manuals/steer-axle/v1/r1/";
    private static final LanguageDetection DETECTION = new LanguageDetection(new LanguageProperties(30, 0.10, 15));

    private static final String ENGLISH_TEXT = "Apply grease to the king pin bushings until fresh grease comes out of the seals.";
    private static final String FRENCH_TEXT = "Appliquer de la graisse sur les bagues de pivot jusqu'à ce que de la graisse neuve sorte des joints.";

    private ContentLists contentLists;
    private LanguageFilterSource languageFilters;
    private LanguageCheckStepHandler handler;

    @BeforeEach
    void setUp() {
        contentLists = mock(ContentLists.class);
        languageFilters = mock(LanguageFilterSource.class);
        ExtractionProfileResolver resolver = mock(ExtractionProfileResolver.class);
        ProfileRow generic = new ProfileRow(UUID.randomUUID(), null, "generic", 1, "", "", "", true, Instant.EPOCH);
        when(resolver.forRun(eq(RUN), any())).thenReturn(new ExtractionProfileResolver.Resolved(generic,
                TestProfiles.GENERIC, ExtractionProfileResolver.Source.AUTO));
        when(languageFilters.forRun(RUN)).thenReturn(LanguageFilterSource.of(ENGLISH, DETECTION));
        handler = new LanguageCheckStepHandler(contentLists, resolver, languageFilters);
    }

    @Test
    void aFrenchManualInAnEnglishProjectFails() {
        stored("Lubrification", FRENCH_TEXT, "PACCAR", "Y53-6076-1B1");

        StepResult result = handler.execute(context());

        assertThat(result).isInstanceOf(StepResult.Fail.class);
        assertThat(((StepResult.Fail) result).reason()).isEqualTo("Document is fr, project is en");
    }

    @Test
    void theSameManualPassesInAFrenchProject() {
        stored("Lubrification", FRENCH_TEXT);
        when(languageFilters.forRun(RUN)).thenReturn(LanguageFilterSource.of(FRENCH, DETECTION));

        assertThat(handler.execute(context())).isInstanceOf(StepResult.Done.class);
    }

    @Test
    void aBilingualManualPassesAndSaysWhatWillBeLeftOut() {
        stored("Lubrication", ENGLISH_TEXT, "Lubrification", FRENCH_TEXT);

        StepResult result = handler.execute(context());

        assertThat(result).isInstanceOf(StepResult.Done.class);
        Map<?, ?> language = (Map<?, ?>) ((StepResult.Done) result).details().get("language");
        assertThat(language.get("project")).isEqualTo("en");
        assertThat(language.get("sections")).isEqualTo(List.of("Lubrification"));
    }

    @Test
    void aDocumentWithoutTextToJudgePasses() {
        stored("Codes", "Y53-6076-1B1");

        assertThat(handler.execute(context())).isInstanceOf(StepResult.Done.class);
    }

    @Test
    void aMissingOrUnreadableListFails() {
        when(contentLists.load(PREFIX)).thenReturn(Optional.empty());
        assertThat(handler.execute(context())).isInstanceOf(StepResult.Fail.class);

        when(contentLists.load(PREFIX)).thenThrow(new ContentListException("not a list"));
        assertThat(handler.execute(context())).isInstanceOf(StepResult.Fail.class);
    }

    @Test
    void anObjectStoreErrorIsRetried() {
        when(contentLists.load(PREFIX)).thenThrow(new ObjectStoreException("MinIO down"));

        assertThat(handler.execute(context())).isInstanceOf(StepResult.Retry.class);
    }

    @Test
    void handlesItsOwnStep() {
        assertThat(handler.step()).isEqualTo(Step.CHECK_LANGUAGE);
    }

    /** A document of titles, each followed by one paragraph. */
    private void stored(String... titlesAndTexts) {
        List<Block> blocks = new ArrayList<>();
        for (int i = 0; i < titlesAndTexts.length; i++) {
            ElementRef ref = new ElementRef(0, i, new BBox(100, 100 + 60 * i, 900, 140 + 60 * i));
            RichText text = RichText.of(titlesAndTexts[i]);
            blocks.add(i % 2 == 0 ? new Block.Title(ref, text, 2) : new Block.Paragraph(ref, text));
        }
        when(contentLists.load(PREFIX)).thenReturn(Optional.of(new ContentList(List.of(new ContentList.Page(0, blocks)))));
    }

    private static RunContext context() {
        return new RunContext(RUN, "worker-1", Step.CHECK_LANGUAGE, 1, PREFIX,
                UUID.fromString("0195f0c2-0000-7000-8000-00000000d0c1"), "steer-axle", "Steer-Axle.pdf", "pdf", 1,
                "sources/steer-axle.pdf", 4_200_000L, "application/pdf", "job_1", null, () -> true);
    }
}
