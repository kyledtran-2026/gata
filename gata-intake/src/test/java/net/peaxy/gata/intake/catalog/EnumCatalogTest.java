package net.peaxy.gata.intake.catalog;

import net.peaxy.gata.intake.catalog.CatalogTestEnums.Broken;
import net.peaxy.gata.intake.catalog.CatalogTestEnums.Plain;
import net.peaxy.gata.intake.catalog.EnumCatalog.Spec;
import net.peaxy.gata.intake.ingestion.step.Step;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static net.peaxy.gata.intake.catalog.CatalogTestEnums.FINISH;
import static net.peaxy.gata.intake.catalog.CatalogTestEnums.PAINT_COLOR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class EnumCatalogTest {

    @Test
    void keepsDeclarationOrderAndSortsEntriesByName() {
        EnumCatalog catalog = EnumCatalog.of(List.of(PAINT_COLOR, FINISH));

        assertThat(catalog.entries()).extracting(CatalogEntry::name).containsExactly("finish", "paintColor");
        CatalogEntry colors = catalog.find("paintColor").orElseThrow();
        assertThat(colors.codes()).containsExactly("RED", "GREEN", "BLUE");
        assertThat(colors.values()).extracting(CatalogEntry.Value::order).containsExactly(1, 2, 3);
        assertThat(colors.values().getFirst().label()).isEqualTo("Red");
        assertThat(colors.columns()).containsExactly("paint.color");
        assertThat(catalog.find("finish").orElseThrow().values().get(1).attributes()).isEqualTo(Map.of("sheen", 90));
    }

    @Test
    void findsAnEnumByItsColumn() {
        EnumCatalog catalog = EnumCatalog.of(List.of(PAINT_COLOR, FINISH));

        assertThat(catalog.forColumn("paint.color")).map(CatalogEntry::name).contains("paintColor");
        assertThat(catalog.forColumn("paint.finish")).isEmpty();
        assertThat(catalog.columns()).containsExactly("paint.color");
    }

    @Test
    void refusesWhatIsNotACodedEnum() {
        Spec notAnEnum = new Spec(Object.class, "object", "Not an enum.", List.of());
        Spec plain = new Spec(Plain.class, "plain", "An enum without CodedValue.", List.of());

        assertThatIllegalStateException()
                .isThrownBy(() -> EnumCatalog.of(List.of(notAnEnum, plain)))
                .withMessageContaining("2 problems")
                .withMessageContaining("java.lang.Object is catalogued but not an enum")
                .withMessageContaining("Plain is catalogued but does not implement CodedValue");
    }

    @Test
    void refusesDuplicateNamesCodesAndColumnsAndEmptyText() {
        Spec sameName = new Spec(CatalogTestEnums.Finish.class, "paintColor", "Reuses a name.", List.of());
        Spec broken = new Spec(Broken.class, "broken", " ", List.of("paint.color", "Paint"));

        assertThatIllegalStateException()
                .isThrownBy(() -> EnumCatalog.of(List.of(PAINT_COLOR, sameName, broken)))
                .withMessageContaining("catalog name 'paintColor' is already used by")
                .withMessageContaining("Broken: the catalog description is empty")
                .withMessageContaining("column paint.color is already claimed by paintColor")
                .withMessageContaining("column 'Paint' is not table.column in lower case")
                .withMessageContaining("Broken.TWO: code 'same' is used by another constant")
                .withMessageContaining("Broken.THREE has no label");
    }

    @Test
    void specReadsTheAnnotation() {
        Spec spec = Spec.of(Step.class);

        assertThat(spec.name()).isEqualTo("step");
        assertThat(spec.columns()).isEmpty();
        assertThatIllegalArgumentException().isThrownBy(() -> Spec.of(Plain.class))
                .withMessageContaining("is not @Catalogued");
    }

    @Test
    void scanFindsTheApplicationsEnumsAndNoTestEnum() {
        EnumCatalog catalog = EnumCatalog.scan();

        CatalogEntry steps = catalog.find("step").orElseThrow();
        assertThat(steps.codes()).first().isEqualTo("upload");
        assertThat(steps.values()).hasSize(Step.values().length);
        assertThat(steps.values().get(6).attributes()).containsEntry("id", 310).containsEntry("phase", "ENRICHMENT").containsEntry("service", "VISION");
        assertThat(catalog.find("phase")).isPresent();
        // A paused service is a row of gata_service_status; each pause that ended, a row of gata_service_pauses.
        assertThat(catalog.find("modelService").orElseThrow().columns())
                .containsExactly("gata_service_status.service", "gata_service_pauses.service");
        assertThat(catalog.find("paintColor")).isEmpty();
    }
}
