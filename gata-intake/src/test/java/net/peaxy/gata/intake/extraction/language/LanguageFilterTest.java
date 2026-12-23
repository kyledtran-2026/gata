package net.peaxy.gata.intake.extraction.language;

import net.peaxy.gata.intake.extraction.structure.AdmonitionKind;
import net.peaxy.gata.intake.extraction.structure.Caption;
import net.peaxy.gata.intake.extraction.structure.LanguageFilter;
import net.peaxy.gata.intake.extraction.structure.LanguageFilter.Dropped;
import net.peaxy.gata.intake.extraction.structure.LanguageFilter.Result;
import net.peaxy.gata.intake.extraction.structure.Section;
import net.peaxy.gata.intake.extraction.structure.SectionKind;
import net.peaxy.gata.intake.extraction.structure.Unit;
import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.ElementRef;
import net.peaxy.gata.intake.mineru.content.HtmlTable;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

import static net.peaxy.gata.intake.extraction.language.ProjectLanguage.ENGLISH;
import static net.peaxy.gata.intake.extraction.language.ProjectLanguage.FRENCH;
import static org.assertj.core.api.Assertions.assertThat;

/** With the real detector, on a tree like that of the Peterbilt Trucks steer axle manual: English, then French. */
class LanguageFilterTest {

    private static final LanguageDetection DETECTION = new LanguageDetection(new LanguageProperties(30, 0.10, 15));
    private static final LanguageFilter ENGLISH_ONLY = LanguageFilterSource.of(ENGLISH, DETECTION);

    private static final Unit ENGLISH_TEXT = prose(1, "Apply grease to the king pin bushings until fresh grease comes out of the seals.");
    private static final Unit FRENCH_TEXT = prose(2, "Appliquer de la graisse sur les bagues de pivot jusqu'à ce que de la graisse neuve sorte des joints.");

    @Test
    void keepsTheEnglishHalfAndLeavesOutTheFrenchOne() {
        Section english = section("Lubrication", ENGLISH_TEXT);
        Section french = section("Lubrification", FRENCH_TEXT,
                new Unit.Admonition(AdmonitionKind.WARNING, "Ne jamais travailler sous un véhicule soutenu uniquement par un cric.", refs(3)));

        Result r = ENGLISH_ONLY.apply(root(english, french));

        assertThat(r.root().children()).isEqualTo(List.of(english));
        assertThat(r.root().children().getFirst()).as("unchanged sections are the same objects").isSameAs(english);
        assertThat(r.summary().sections()).isEqualTo(List.of("Lubrification"));
        Dropped dropped = r.summary().dropped().get(FRENCH);
        assertThat(dropped.texts()).isEqualTo(2);
        assertThat(r.summary().documentInOtherLanguage()).isNull();
    }

    @Test
    void aSectionLeftOutWithItsSubsectionsIsNamedOnce() {
        Section french = new Section(SectionKind.TITLED, null, "Entretien", 1, false, List.of(FRENCH_TEXT),
                List.of(section("Lubrification", FRENCH_TEXT), section("Inspection", FRENCH_TEXT)));

        Result r = ENGLISH_ONLY.apply(root(section("Lubrication", ENGLISH_TEXT), french));

        assertThat(r.summary().sections()).isEqualTo(List.of("Entretien"));
    }

    @Test
    void anEnglishDocumentIsTheSameObject() {
        Section root = root(section("Lubrication", ENGLISH_TEXT), section("Notes"),
                section("Codes", prose(4, "PACCAR"), prose(5, "Y53-6076-1B1")));

        Result r = ENGLISH_ONLY.apply(root);

        assertThat(r.root()).isSameAs(root);
        assertThat(r.summary().dropped().size()).isEqualTo(0);
        assertThat(LanguageFilter.NONE.apply(root(section("Lubrification", FRENCH_TEXT))).summary().dropped().size()).isEqualTo(0);
    }

    @Test
    void listsAreJudgedWholeThenByItem() {
        Unit french = new Unit.ListUnit(List.of("Graisse", "Clé dynamométrique", "Lunettes de sécurité"), false, ref(6));
        Unit mixed = new Unit.ListUnit(List.of("Check the tie rod ends for wear and looseness.",
                "Vérifier l'usure et le jeu des embouts de barre d'accouplement."), false, ref(7));

        Section s = ENGLISH_ONLY.apply(root(section("Tools", ENGLISH_TEXT, french, mixed))).root().children().getFirst();

        assertThat(s.units().size()).isEqualTo(2);
        assertThat(((Unit.ListUnit) s.units().get(1)).items())
                .isEqualTo(List.of("Check the tie rod ends for wear and looseness."));
    }

    @Test
    void shortFrenchLinesGoWithTheirSection() {
        Unit first = prose(8, "Voir la figure 3.");
        Unit second = prose(9, "Serrer les écrous de roue.");

        Result alone = ENGLISH_ONLY.apply(root(section("Lubrification", FRENCH_TEXT, first, second)));
        Result besideEnglish = ENGLISH_ONLY.apply(root(section("Lubrication", ENGLISH_TEXT, FRENCH_TEXT, first)));

        assertThat(alone.root().children().size()).isEqualTo(0);
        assertThat(besideEnglish.root().children().getFirst().units()).isEqualTo(List.of(ENGLISH_TEXT, first));
    }

    @Test
    void figuresStayWithTheirLabel() {
        Unit figure = new Unit.Figure(Unit.FigureKind.IMAGE,
                Caption.parse("Figure 3 Emplacement des graisseurs de l'essieu directeur"), "", "images/a.jpg", "", false, ref(10));

        Result r = ENGLISH_ONLY.apply(root(section("Lubrication", ENGLISH_TEXT), section("Lubrification", FRENCH_TEXT, figure)));

        Section kept = r.root().children().get(1);
        assertThat(kept.units().size()).isEqualTo(1);
        Unit.Figure f = (Unit.Figure) kept.units().getFirst();
        assertThat(f.caption().text()).isEqualTo("Figure 3");
        assertThat(f.caption().number()).isEqualTo("3");
        assertThat(f.imagePath()).isEqualTo("images/a.jpg");
        assertThat(r.summary().captionsCut()).isEqualTo(1);
    }

    @Test
    void aFrenchTableGoesAndABilingualOneStays() {
        List<String> en = List.of("Component", "Grease the king pin bushings", "Inspect the wheel bearings", "Check the steering arm bolts");
        List<String> fr = List.of("Composant", "Graisser les bagues de pivot", "Inspecter les roulements de roue", "Vérifier les boulons du bras de direction");
        List<String> miles = List.of("km", "24 000", "48 000", "96 000");

        assertThat(kept(table("Tableau des intervalles de lubrification", columns(fr, miles)))).isEqualTo(false);
        assertThat(kept(table("Lubrication intervals", columns(en, miles)))).isEqualTo(true);
        assertThat(kept(table("", columns(en, fr, miles)))).as("side by side").isEqualTo(true);
        assertThat(kept(table("", List.of(
                List.of("Grease the king pin bushings every week", "24 000"),
                List.of("Graisser les bagues de pivot de fusée chaque semaine", "24 000"),
                List.of("Inspect the wheel bearings and the seals", "48 000"),
                List.of("Inspecter les roulements de roue et les joints", "48 000"))))).as("rows in turn").isEqualTo(true);
        assertThat(kept(table("", List.of(List.of("K037-1234-5", "M12", "60"), List.of("D1002-R6020", "M16", "81")))))
                .as("part numbers").isEqualTo(true);
    }

    @Test
    void aFrenchDocumentIsReported() {
        Result french = ENGLISH_ONLY.apply(root(section("Lubrification", FRENCH_TEXT), section("PACCAR", prose(11, "Y53-6076-1B1"))));
        Result partNumbers = ENGLISH_ONLY.apply(root(section("Codes", prose(12, "Y53-6076-1B1"))));
        Result inFrenchProject = LanguageFilterSource.of(FRENCH, DETECTION).apply(root(section("Lubrification", FRENCH_TEXT)));

        assertThat(french.summary().documentInOtherLanguage()).isEqualTo(FRENCH);
        assertThat(partNumbers.summary().documentInOtherLanguage()).isNull();
        assertThat(inFrenchProject.summary().documentInOtherLanguage()).isNull();
    }

    @Test
    void theRootIsKeptWhenNothingIsLeft() {
        Section root = new Section(SectionKind.ROOT, null, "", 0, false, List.of(FRENCH_TEXT), List.of());

        Result r = ENGLISH_ONLY.apply(root);

        assertThat(r.root().kind()).isEqualTo(SectionKind.ROOT);
        assertThat(r.root().units().size()).isEqualTo(0);
        assertThat(r.summary().documentInOtherLanguage()).isEqualTo(FRENCH);
    }

    // ---------------------------------------------------------------- fixture

    private static boolean kept(Unit table) {
        Section s = ENGLISH_ONLY.apply(root(section("Intervals", ENGLISH_TEXT, table))).root().children().getFirst();
        return s.units().contains(table);
    }

    private static Unit table(String caption, List<List<String>> rows) {
        HtmlTable grid = HtmlTable.of(rows);
        return new Unit.Table(Caption.parse(caption), "", grid,
                List.of(new Unit.TablePart(ref(20), null, Unit.TablePart.Status.EXTRACTED, grid)));
    }

    @SafeVarargs
    private static List<List<String>> columns(List<String>... columns) {
        return IntStream.range(0, columns[0].size())
                .mapToObj(r -> Arrays.stream(columns).map(c -> c.get(r)).toList())
                .toList();
    }

    private static Section root(Section... sections) {
        return new Section(SectionKind.ROOT, null, "", 0, false, List.of(), List.of(sections));
    }

    private static Section section(String title, Unit... units) {
        return new Section(SectionKind.TITLED, null, title, 1, false, List.of(units), List.of());
    }

    private static Unit prose(int element, String text) {
        return new Unit.Prose(text, refs(element));
    }

    private static List<ElementRef> refs(int element) {
        return List.of(ref(element));
    }

    private static ElementRef ref(int element) {
        return new ElementRef(0, element, BBox.NONE);
    }
}
