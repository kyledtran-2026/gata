package net.peaxy.gata.chat.onprem.store;

import net.peaxy.gata.core.release.ReleaseName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class SchemaNameTest {

    @Test
    void namesTheProjectAndTheRelease() {
        assertThat(SchemaName.of(new ReleaseName("acme-1a2b3c4d", "pump.manuals-5e6f7a8b", 14)))
                .hasToString("rel_pump_manuals_5e6f7a8b_r14");
    }

    @Test
    void aLongNameKeepsTheIdAndFitsPostgres() {
        String project = "a".repeat(100) + "-5e6f7a8b";
        assertThat(SchemaName.of(new ReleaseName("acme", project, 999_999_999)).value())
                .hasSizeLessThanOrEqualTo(63).endsWith("a_5e6f7a8b_r999999999");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "public", "catalog", "rel_", "rel_a; DROP SCHEMA catalog", "rel_A", "rel_a\"b", "rel_a\n"})
    void refusesEverythingElse(String name) {
        assertThatIllegalArgumentException().isThrownBy(() -> new SchemaName(name));
    }
}
