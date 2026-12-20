package net.peaxy.gata.intake.learning.extraction;

import net.peaxy.gata.intake.extraction.profile.ProfileEvaluation;
import net.peaxy.gata.intake.extraction.profile.TestProfiles;
import net.peaxy.gata.intake.learning.extraction.ProfileEvaluator.Result;
import net.peaxy.gata.intake.learning.extraction.ProfileEvaluator.Sample;
import net.peaxy.gata.intake.mineru.content.ContentList;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static net.peaxy.gata.intake.mineru.content.Fixtures.contentList;
import static net.peaxy.gata.intake.mineru.content.Fixtures.page;
import static net.peaxy.gata.intake.mineru.content.Fixtures.paragraph;
import static net.peaxy.gata.intake.mineru.content.Fixtures.title;
import static org.assertj.core.api.Assertions.assertThat;

class ProfileEvaluatorTest {

    /** Run-in numbered paragraphs that count up, as in ProfileScoreTest. */
    private static final ContentList MANUAL = contentList(page(
            title("CHAPTER 6"),
            paragraph("6-1. INTRODUCTION. This chapter covers maintenance."),
            paragraph("6-2. SAFETY. Observe all warnings."),
            paragraph("6-3. TOOLS. Use the tools listed in Table 6-1."),
            paragraph("6-3.1 Special Tools. The special tools are listed."),
            paragraph("6-3.2 Common Tools. Common tools are standard issue.")));

    /** Numbered steps read as titles: they jump and repeat. */
    private static final ContentList STEPS = contentList(page(
            title("Configure the driver"),
            title("6 Click OK"), paragraph("The dialog closes."),
            title("1 Click OK"), paragraph("The driver starts."),
            title("7 Click Apply"), paragraph("Settings are saved.")));

    @Test
    void eachDocumentIsScoredAsProfileEvaluationScoresIt() {
        Result result = ProfileEvaluator.evaluate(List.of(sample("manual", MANUAL)), TestProfiles.MIL_STD);

        ProfileEvaluation alone = ProfileEvaluation.of(MANUAL, TestProfiles.MIL_STD);
        assertThat(result.documents()).singleElement().satisfies(d -> {
            assertThat(d.score()).isEqualTo(alone.score());
            assertThat(d.agreement()).isEqualTo(alone.agreement());
            assertThat(d.buildMillis()).isNotNegative();
        });
        assertThat(result.meanScore()).isEqualTo(alone.score().score());
    }

    @Test
    void documentsCountEquallyInTheMean() {
        Result result = ProfileEvaluator.evaluate(List.of(sample("manual", MANUAL), sample("steps", STEPS)),
                TestProfiles.GENERIC);

        double manual = ProfileEvaluation.of(MANUAL, TestProfiles.GENERIC).score().score();
        double steps = ProfileEvaluation.of(STEPS, TestProfiles.GENERIC).score().score();
        assertThat(result.meanScore()).isEqualTo((manual + steps) / 2);
        assertThat(result.documents()).extracting(ProfileEvaluator.DocumentResult::name).containsExactly("manual", "steps");
    }

    @Test
    void withoutPageLabelsOrContentsThereIsNoAgreementToAverage() {
        Result result = ProfileEvaluator.evaluate(List.of(sample("manual", MANUAL)), TestProfiles.MIL_STD);

        assertThat(result.meanPageLabelAgreement()).isNull();
        assertThat(result.meanContentsAgreement()).isNull();
        assertThat(result.meanAgreement()).isNull();
    }

    private static Sample sample(String name, ContentList list) {
        return new Sample(UUID.nameUUIDFromBytes(name.getBytes()), name, list);
    }
}
