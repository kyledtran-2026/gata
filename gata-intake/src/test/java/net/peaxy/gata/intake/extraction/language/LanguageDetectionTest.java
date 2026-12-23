package net.peaxy.gata.intake.extraction.language;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static net.peaxy.gata.intake.extraction.language.ProjectLanguage.ENGLISH;
import static net.peaxy.gata.intake.extraction.language.ProjectLanguage.FRENCH;
import static net.peaxy.gata.intake.extraction.language.ProjectLanguage.PORTUGUESE;
import static net.peaxy.gata.intake.extraction.language.ProjectLanguage.SPANISH;
import static org.assertj.core.api.Assertions.assertThat;

/** With the real detector and the default settings, on text like the Peterbilt Trucks manuals'. */
class LanguageDetectionTest {

    /** The defaults of {@link LanguageProperties}. */
    private static final LanguageDetection DETECTION = new LanguageDetection(new LanguageProperties(30, 0.10, 15));

    private static final List<String> ENGLISH_TEXTS = List.of(
            "In cold weather, fast engine starting helps relieve the loads on the electrical system.",
            "Tighten the mounting bolts to 60-75 lb-ft (81-102 Nm).",
            "Torque specifications for wheel end fasteners",
            "Tie rod end, drag link, steering arm, knuckle, hub assembly",
            "WARNING! NEVER WORK UNDER A VEHICLE SUPPORTED ONLY BY A JACK.");

    private static final List<String> FRENCH_TEXTS = List.of(
            "Ne pas utiliser le véhicule si le témoin de basse pression d'air reste allumé.",
            "Serrer les boulons de fixation à un couple de 81 à 102 Nm.",
            "Graisseurs de l'essieu directeur et intervalles de lubrification",
            "AVERTISSEMENT! NE JAMAIS TRAVAILLER SOUS UN VÉHICULE SOUTENU UNIQUEMENT PAR UN CRIC.");

    private static final List<String> SPANISH_TEXTS = List.of(
            "No opere el vehículo si la luz de advertencia de baja presión de aire permanece encendida.",
            "Quite el tapón de drenaje y deje que el aceite salga a un recipiente adecuado.");

    @Test
    void findsFrenchAndSpanishInAnEnglishProject() {
        FRENCH_TEXTS.forEach(t -> assertThat(DETECTION.otherLanguage(t, ENGLISH)).as(t).isEqualTo(FRENCH));
        SPANISH_TEXTS.forEach(t -> assertThat(DETECTION.otherLanguage(t, ENGLISH)).as(t).isEqualTo(SPANISH));
    }

    @Test
    void keepsTheProjectsLanguage() {
        ENGLISH_TEXTS.forEach(t -> assertThat(DETECTION.otherLanguage(t, ENGLISH)).as(t).isNull());
        FRENCH_TEXTS.forEach(t -> assertThat(DETECTION.otherLanguage(t, FRENCH)).as(t).isNull());
    }

    /** Spanish and Portuguese are close, so a short phrase may get the other's name. */
    @Test
    void aShortSpanishPhraseIsDroppedFromEnglishAndKeptInSpanish() {
        String phrase = "Indicador de temperatura del refrigerante del motor";

        assertThat(DETECTION.otherLanguage(phrase, ENGLISH)).isIn(SPANISH, PORTUGUESE);
        assertThat(DETECTION.otherLanguage(phrase, SPANISH)).isNull();
    }

    @Test
    void theProjectsLanguageDecidesNotEnglish() {
        assertThat(DETECTION.otherLanguage(ENGLISH_TEXTS.getFirst(), FRENCH)).isEqualTo(ENGLISH);
    }

    @Test
    void keepsLetterSpacedEnglish() {
        // The filter runs before the letter-spacing repair, so it sees the text as MinerU read it.
        assertKept("I n cold weathe r, fast e ng i n e sta rti ng hel ps rel ieve the loads on the el ectri ca l syste m");
        assertKept("S tee r axl e gr ea se f it ting s an d lub rica ti on inter val s");
    }

    @Test
    void keepsPartNumbersNamesAndShortText() {
        assertKept("");
        assertKept("12 34");
        assertKept("Essieu directeur");
        assertKept("Y53-6076-1B1, K037-1234-5, 20-13427-000, D1002-R6020, SK3402-11");
        assertKept("PACCAR MX-13, Cummins ISX15, Eaton Fuller FRO-16210C, Bendix AD-9, Allison 3000 RDS");
        assertKept("Loctite 242, Permatex Anti-Seize, Chevron Delo 400, Shell Rotella, Mobil Delvac, Castrol");
    }

    @Test
    void keepsMixedText() {
        assertKept("Steer Axle / Essieu directeur - Operator's Manual / Manuel de l'opérateur");
        // Reads as French as a whole; the first sentence keeps it.
        assertKept("Replace the fuel filter element every 15,000 miles. Remplacer l'élément du filtre à carburant"
                + " tous les 24 000 km. Serrer le frein de stationnement et caler les roues.");
    }

    @Test
    void theBestLanguageScoresOne() {
        // Why the rule is a gap to the project's language and not a minimum score.
        assertThat(DETECTION.scores(FRENCH_TEXTS.getFirst())).containsEntry(FRENCH, 1.0);
        assertThat(DETECTION.scores("5W-30 10W-30 15W-40 API CK-4 ISO VG 46 NLGI 2 EP")).containsValue(1.0);
        assertThat(DETECTION.scores("12 34")).isEmpty();
    }

    @Test
    void oneInstanceServesManyThreads() throws Exception {
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<ProjectLanguage>> french = new ArrayList<>();
            List<Future<ProjectLanguage>> english = new ArrayList<>();
            for (int i = 0; i < 200; i++) {
                String f = FRENCH_TEXTS.get(i % FRENCH_TEXTS.size());
                String e = ENGLISH_TEXTS.get(i % ENGLISH_TEXTS.size());
                french.add(threads.submit(() -> DETECTION.otherLanguage(f, ENGLISH)));
                english.add(threads.submit(() -> DETECTION.otherLanguage(e, ENGLISH)));
            }
            for (Future<ProjectLanguage> f : french) {
                assertThat(f.get()).isEqualTo(FRENCH);
            }
            for (Future<ProjectLanguage> e : english) {
                assertThat(e.get()).isNull();
            }
        }
    }

    private static void assertKept(String text) {
        assertThat(DETECTION.otherLanguage(text, ENGLISH)).as(text).isNull();
    }
}
