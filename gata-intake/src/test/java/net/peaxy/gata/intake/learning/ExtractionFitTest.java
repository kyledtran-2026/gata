package net.peaxy.gata.intake.learning;

import net.peaxy.gata.intake.learning.ExtractionFitRepository.FitRow;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExtractionFitTest {

    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID MIL_STD = UUID.nameUUIDFromBytes("mil-std".getBytes());
    private static final UUID PETERBILT = UUID.nameUUIDFromBytes("peterbilt-service".getBytes());
    private static final LearningProperties.Fit SETTINGS = new LearningProperties.Fit(0.5, 50, 0.2, 10);
    private static final Instant START = Instant.parse("2026-12-01T00:00:00Z");

    /** Rows numbered from the most recent: row i completed i hours before the start. */
    private static FitRow row(int i, UUID profile, Double score, Double agreement) {
        String name = profile == null ? null : profile.equals(MIL_STD) ? "mil-std" : "peterbilt-service";
        return new FitRow(UUID.nameUUIDFromBytes(("doc" + i).getBytes()), "tm-" + i + ".pdf",
                UUID.nameUUIDFromBytes(("run" + i).getBytes()), START.minusSeconds(3600L * i), score, agreement,
                profile, name, profile == null ? 0 : 2);
    }

    /** {@code weak} weak documents among {@code n}, the weak ones the most recent. */
    private static List<FitRow> rows(int n, int weak) {
        List<FitRow> rows = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            rows.add(row(i, PETERBILT, i < weak ? 0.3 : 0.8, null));
        }
        return rows;
    }

    @Test
    void eachProfileGetsItsDocumentsMeansAndWeakCount() {
        List<FitRow> rows = List.of(row(0, MIL_STD, 0.4, 0.9), row(1, MIL_STD, 0.8, null), row(2, PETERBILT, 0.9, 0.7),
                row(3, MIL_STD, 0.6, 0.7), row(4, null, null, null));

        ExtractionFit fit = ExtractionFit.of(PROJECT, null, rows, SETTINGS, null);

        assertEquals(5, fit.documents());
        assertEquals(1, fit.unscored());
        assertEquals(List.of("mil-std", "peterbilt-service"), fit.profiles().stream().map(ExtractionFit.ProfileFit::name).toList());
        ExtractionFit.ProfileFit milStd = fit.profiles().getFirst();
        assertEquals(3, milStd.documents());
        assertEquals(0.6, milStd.meanScore(), 1e-9);
        assertEquals(0.8, milStd.meanAgreement(), 1e-9, "over the documents that have an agreement");
        assertEquals(1, milStd.weak());
        assertNull(ExtractionFit.of(PROJECT, null, List.of(row(0, MIL_STD, 0.7, null)), SETTINGS, null)
                .profiles().getFirst().meanAgreement());
    }

    @Test
    void theWindowIsTheMostRecentScoredDocuments() {
        List<FitRow> rows = new ArrayList<>();
        rows.add(row(0, null, null, null)); // an image: not in the window
        rows.addAll(rows(60, 0));
        rows.set(55, row(55, PETERBILT, 0.1, null)); // weak, but older than the window

        ExtractionFit fit = ExtractionFit.of(PROJECT, null, rows, SETTINGS, null);

        assertEquals(50, fit.recent().documents());
        assertEquals(0, fit.recent().weakCount());
        assertEquals(1, fit.profiles().getFirst().weak(), "the profile counts every scored document");
    }

    @Test
    void aWeakShareAboveTheLimitSuggestsASession() {
        ExtractionFit fit = ExtractionFit.of(PROJECT, null, rows(50, 11), SETTINGS, null);

        assertTrue(fit.learningSuggested());
        assertEquals(11, fit.recent().weakCount());
        assertEquals(0.22, fit.recent().weakShare(), 1e-9);
        assertEquals(11, fit.recent().weak().size());
        assertEquals("tm-0.pdf", fit.recent().weak().getFirst().filename(), "the most recent first");
        assertTrue(fit.reason().startsWith("11 of the last 50 scored documents (22%) fit their profile weakly"), fit.reason());
    }

    @Test
    void theLimitItselfDoesNotSuggest() {
        ExtractionFit fit = ExtractionFit.of(PROJECT, null, rows(50, 10), SETTINGS, null);

        assertFalse(fit.learningSuggested(), "20% is not above 20%");
        assertTrue(fit.reason().contains("a session is suggested above 20%"), fit.reason());
    }

    @Test
    void tooFewDocumentsSuggestNothing() {
        ExtractionFit fit = ExtractionFit.of(PROJECT, null, rows(9, 9), SETTINGS, null);

        assertFalse(fit.learningSuggested());
        assertEquals("9 scored documents; at least 10 are needed before a learning session is suggested.", fit.reason());
    }

    @Test
    void anOpenSessionIsNamedInsteadOfASuggestion() {
        UUID session = UUID.randomUUID();

        ExtractionFit fit = ExtractionFit.of(PROJECT, null, rows(50, 40), SETTINGS, session);

        assertFalse(fit.learningSuggested());
        assertEquals(session, fit.openSessionId());
        assertTrue(fit.reason().contains(session.toString()));
    }

    @Test
    void anEmptyProjectReportsNothing() {
        ExtractionFit fit = ExtractionFit.of(PROJECT, START, List.of(), SETTINGS, null);

        assertEquals(0, fit.documents());
        assertEquals(0, fit.recent().weakShare(), 1e-9);
        assertTrue(fit.profiles().isEmpty());
        assertEquals(START, fit.since());
        assertEquals(0.5, fit.settings().weakScore(), 1e-9);
    }
}
