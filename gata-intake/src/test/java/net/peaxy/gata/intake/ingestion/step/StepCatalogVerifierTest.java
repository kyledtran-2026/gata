package net.peaxy.gata.intake.ingestion.step;

import net.peaxy.gata.intake.ingestion.step.StepCatalogVerifier.CatalogRow;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class StepCatalogVerifierTest {

    private static List<CatalogRow> catalog() {
        return new ArrayList<>(StepCatalogVerifier.expected());
    }

    @Test
    void aMatchingCatalogHasNoProblems() {
        assertThat(StepCatalogVerifier.problems(catalog(), 100, 1000)).isEmpty();
    }

    @Test
    void aMissingStepIsNamed() {
        List<CatalogRow> rows = catalog();
        rows.removeIf(row -> row.id() == 310);
        assertThat(StepCatalogVerifier.problems(rows, 100, 1000))
                .containsExactly("step 310 (reread_table_pages) is not in the catalog");
    }

    @Test
    void anExtraStepIsNamed() {
        List<CatalogRow> rows = catalog();
        rows.add(new CatalogRow(450, "summarize"));
        assertThat(StepCatalogVerifier.problems(rows, 100, 1000))
                .containsExactly("catalog step 450 (summarize) is not in the enum");
    }

    @Test
    void aChangedCodeIsNamed() {
        List<CatalogRow> rows = catalog();
        rows.replaceAll(row -> row.id() == 400 ? new CatalogRow(400, "chunking") : row);
        assertThat(StepCatalogVerifier.problems(rows, 100, 1000))
                .containsExactly("step 400 is 'chunking' in the catalog and 'chunk' in the enum");
    }

    @Test
    void theSqlBoundsMustBeTheEnumsFirstAndLast() {
        assertThat(StepCatalogVerifier.problems(catalog(), 200, 700)).containsExactly(
                "gata_first_step() is 200, the enum's first step is 100 (upload)",
                "gata_last_step() is 700, the enum's last step is 1000 (completed)");
    }
}
