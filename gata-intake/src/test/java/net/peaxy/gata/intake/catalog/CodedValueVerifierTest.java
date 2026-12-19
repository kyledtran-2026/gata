package net.peaxy.gata.intake.catalog;

import net.peaxy.gata.intake.catalog.CodedValueVerifier.Constraint;
import net.peaxy.gata.intake.catalog.CodedValueVerifier.Report;
import org.junit.jupiter.api.Test;

import java.util.List;

import static net.peaxy.gata.intake.catalog.CatalogTestEnums.FINISH;
import static net.peaxy.gata.intake.catalog.CatalogTestEnums.PAINT_COLOR;
import static org.assertj.core.api.Assertions.assertThat;

class CodedValueVerifierTest {

    /** paintColor claims paint.color; finish claims no column. */
    private static final EnumCatalog CATALOG = EnumCatalog.of(List.of(PAINT_COLOR, FINISH));

    private static Constraint color(String... values) {
        StringBuilder array = new StringBuilder();
        for (String v : values) {
            array.append(array.isEmpty() ? "" : ", ").append('\'').append(v).append("'::character varying");
        }
        return new Constraint("paint", "paint_color_ck",
                "CHECK (((color)::text = ANY ((ARRAY[" + array + "])::text[])))");
    }

    @Test
    void matchingListsPass() {
        Report report = CodedValueVerifier.check(CATALOG, List.of(color("RED", "GREEN", "BLUE")), true);

        assertThat(report.failures()).isEmpty();
        assertThat(report.warnings()).isEmpty();
    }

    @Test
    void aValueTheEnumLacksFails() {
        Report report = CodedValueVerifier.check(CATALOG, List.of(color("RED", "GREEN", "BLUE", "PINK")), false);

        assertThat(report.failures())
                .containsExactly("paint.color: the CHECK allows PINK, which enum paintColor does not have");
    }

    @Test
    void aValueTheCheckLacksFails() {
        Report report = CodedValueVerifier.check(CATALOG, List.of(color("RED", "GREEN")), false);

        assertThat(report.failures())
                .containsExactly("paint.color: enum paintColor has BLUE, which the CHECK does not allow");
    }

    @Test
    void aSubsetInAConditionAddsNothing() {
        Constraint subset = new Constraint("paint", "paint_color_dry_ck",
                "CHECK (((dry = true) = COALESCE(((color)::text = ANY ((ARRAY['RED'::character varying])::text[])), false)))");

        Report report = CodedValueVerifier.check(CATALOG, List.of(color("RED", "GREEN", "BLUE"), subset), true);

        assertThat(report.failures()).isEmpty();
    }

    @Test
    void anUnclaimedListAndAClaimedColumnWithoutOneAreWarningsUntilStrict() {
        Constraint unclaimed = new Constraint("paint", "paint_finish_ck",
                "CHECK ((finish = ANY (ARRAY['matte'::text, 'gloss'::text])))");
        Constraint numbers = new Constraint("paint", "paint_coats_ck", "CHECK ((coats = ANY (ARRAY[1, 2, 3])))");

        Report lenient = CodedValueVerifier.check(CATALOG, List.of(unclaimed, numbers), false);

        assertThat(lenient.failures()).isEmpty();
        assertThat(lenient.warnings()).containsExactly(
                "paint.color: enum paintColor names this column, which has no CHECK list",
                "paint.finish: the CHECK lists matte, gloss, but no catalogued enum names this column");

        Report strict = CodedValueVerifier.check(CATALOG, List.of(unclaimed, numbers), true);

        assertThat(strict.failures()).hasSize(2);
        assertThat(strict.warnings()).isEmpty();
    }
}
