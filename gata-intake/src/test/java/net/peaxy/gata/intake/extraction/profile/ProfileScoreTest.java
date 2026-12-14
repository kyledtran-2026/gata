package net.peaxy.gata.intake.extraction.profile;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfileRepository.ProfileRow;
import net.peaxy.gata.intake.mineru.content.ContentList;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static net.peaxy.gata.intake.mineru.content.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class ProfileScoreTest {

    /** A small military manual: run-in numbered paragraphs that count up. */
    private static final ContentList MANUAL = contentList(page(
            title("CHAPTER 6"),
            paragraph("6-1. INTRODUCTION. This chapter covers maintenance."),
            paragraph("6-2. SAFETY. Observe all warnings."),
            paragraph("6-3. TOOLS. Use the tools listed in Table 6-1."),
            paragraph("6-3.1 Special Tools. The special tools are listed."),
            paragraph("6-3.2 Common Tools. Common tools are standard issue.")));

    /** A vendor manual's numbered steps read as titles: they jump and repeat. */
    private static final ContentList STEPS = contentList(page(
            title("Configure the driver"),
            title("6 Click OK"), paragraph("The dialog closes."),
            title("1 Click OK"), paragraph("The driver starts."),
            title("7 Click Apply"), paragraph("Settings are saved.")));

    @Test
    void militaryProfileScoresHigherOnAMilitaryManual() {
        ProfileScore mil = ProfileEvaluation.of(MANUAL, TestProfiles.MIL_STD).score();
        ProfileScore generic = ProfileEvaluation.of(MANUAL, TestProfiles.GENERIC).score();

        assertTrue(mil.score() > generic.score());
        assertEquals(1.0, mil.sequenceShare());
        assertTrue(mil.numberedShare() > 0.9);
    }

    @Test
    void numberingThatJumpsEarnsNothingForTheNumberedShare() {
        ProfileScore generic = ProfileEvaluation.of(STEPS, TestProfiles.GENERIC).score();

        assertEquals(3, generic.numberedSections());
        assertEquals(0.0, generic.sequenceShare()); // 6, 1, 7 never continue each other
    }

    @Test
    void builtInsComeFirstWithGenericLeadingSoItWinsTies() {
        List<ProfileRow> ordered = ExtractionProfileResolver.ordered(List.of(
                row("legal", false), row("mil-std", true), row("generic", true), row("contracts", false)));

        assertEquals(List.of("generic", "mil-std", "contracts", "legal"), ordered.stream().map(ProfileRow::name).toList());
    }

    private static ProfileRow row(String name, boolean builtin) {
        return new ProfileRow(UUID.randomUUID(), builtin ? null : UUID.randomUUID(), name, 1, "", "", "0".repeat(64),
                builtin, Instant.now());
    }
}
