package net.peaxy.gata.intake.authored;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.util.unit.DataSize;

import static org.assertj.core.api.Assertions.assertThat;

class AuthoredPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(AuthoredConfig.class);

    @Test
    void defaults() {
        runner.run(ctx -> {
            AuthoredProperties p = ctx.getBean(AuthoredProperties.class);
            assertThat(p.maxBytes()).isEqualTo(DataSize.ofMegabytes(50));
            assertThat(p.maxCells()).isEqualTo(1_000_000);
        });
    }

    @Test
    void overrides() {
        runner.withPropertyValues("gata.authored.max-bytes=5MB", "gata.authored.max-cells=10").run(ctx -> {
            AuthoredProperties p = ctx.getBean(AuthoredProperties.class);
            assertThat(p.maxBytes()).isEqualTo(DataSize.ofMegabytes(5));
            assertThat(p.maxCells()).isEqualTo(10);
        });
    }

    @Test
    void aCellLimitBelowOneStopsStartup() {
        runner.withPropertyValues("gata.authored.max-cells=0").run(ctx -> assertThat(ctx).hasFailed());
    }
}
