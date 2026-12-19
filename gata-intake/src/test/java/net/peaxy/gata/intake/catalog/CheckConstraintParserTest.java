package net.peaxy.gata.intake.catalog;

import net.peaxy.gata.intake.catalog.CheckConstraintParser.ValueList;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/** Definitions as {@code pg_get_constraintdef} returns them for the constraints in the migrations. */
class CheckConstraintParserTest {

    @Test
    void varcharList() {
        String definition = "CHECK (((status)::text = ANY ((ARRAY['RUNNING'::character varying, "
                + "'DONE'::character varying, 'FAILED'::character varying])::text[])))";

        assertThat(CheckConstraintParser.lists(definition))
                .containsExactly(new ValueList("status", List.of("RUNNING", "DONE", "FAILED"), true));
    }

    @Test
    void textListWithLowerCaseCodes() {
        String definition = "CHECK ((index_precision = ANY (ARRAY['halfvec'::text, 'vector'::text])))";

        assertThat(CheckConstraintParser.lists(definition))
                .containsExactly(new ValueList("index_precision", List.of("halfvec", "vector"), true));
    }

    @Test
    void integerList() {
        assertThat(CheckConstraintParser.lists("CHECK ((rotation = ANY (ARRAY[0, 90, 180, 270])))"))
                .containsExactly(new ValueList("rotation", List.of("0", "90", "180", "270"), false));
    }

    @Test
    void theStepLogOutcomeCheckGivesTheFullListAndItsSubset() {
        String definition = "CHECK ((((outcome IS NULL) OR ((outcome)::text = ANY ((ARRAY['DONE'::character varying, "
                + "'SKIPPED'::character varying, 'RETRY'::character varying, 'GAVE_UP'::character varying, "
                + "'FAIL'::character varying, 'LEASE_LOST'::character varying, 'INTERRUPTED'::character varying])"
                + "::text[]))) AND (((status)::text = 'RUNNING'::text) = (outcome IS NULL)) AND "
                + "(((status)::text = 'DONE'::text) = COALESCE(((outcome)::text = ANY ((ARRAY['DONE'::character "
                + "varying, 'SKIPPED'::character varying])::text[])), false))))";

        assertThat(CheckConstraintParser.lists(definition)).extracting(ValueList::column, ValueList::values)
                .containsExactly(
                        tuple("outcome", List.of("DONE", "SKIPPED", "RETRY",
                                "GAVE_UP", "FAIL", "LEASE_LOST", "INTERRUPTED")),
                        tuple("outcome", List.of("DONE", "SKIPPED")));
    }

    @Test
    void aFunctionResultIsNotAColumn() {
        String definition = "CHECK (((num_nulls(items_total, items_ok, items_failed, items_skipped) = ANY "
                + "(ARRAY[0, 4])) AND ((items_total IS NULL) OR (items_ok >= 0))))";

        assertThat(CheckConstraintParser.lists(definition)).isEmpty();
    }

    @Test
    void aQuoteInsideALiteral() {
        assertThat(CheckConstraintParser.lists("CHECK ((note = ANY (ARRAY['it''s'::text, 'a, b'::text])))"))
                .extracting(ValueList::values)
                .containsExactly(List.of("it's", "a, b"));
    }

    @Test
    void constraintsWithoutListsGiveNothing() {
        assertThat(CheckConstraintParser.lists("CHECK ((attempt > 0))")).isEmpty();
        assertThat(CheckConstraintParser.lists("CHECK ((jsonb_typeof(details) = 'object'::text))")).isEmpty();
        assertThat(CheckConstraintParser.lists("CHECK (((object_name)::text ~ '^[a-z0-9][a-z0-9._-]*$'::text))"))
                .isEmpty();
    }
}
