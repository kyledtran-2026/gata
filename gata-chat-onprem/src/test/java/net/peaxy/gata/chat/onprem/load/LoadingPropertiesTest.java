package net.peaxy.gata.chat.onprem.load;

import net.peaxy.gata.core.release.Channel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;

import static org.assertj.core.api.Assertions.assertThat;

/** Wrong settings stop the start, rather than the first load weeks later. */
class LoadingPropertiesTest {

    @EnableConfigurationProperties(LoadingProperties.class)
    static class Config {
    }

    private final ApplicationContextRunner app = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
            .withUserConfiguration(Config.class);

    /** Empty values are what application.yaml passes on when .env does not set them. */
    @Test
    void theDefaultsAreStrict() {
        app.withPropertyValues("gata.chat.loading.folder=", "gata.chat.loading.trusted-keys=", "gata.chat.loading.work-dir=")
                .run(context -> {
                    LoadingProperties props = context.getBean(LoadingProperties.class);
                    assertThat(props.folder()).isNull();
                    assertThat(props.workDir()).isAbsolute();
                    assertThat(props.trustedKeys()).isEmpty();
                    assertThat(props.requireSignature()).isTrue();
                    assertThat(props.channels()).containsExactly(Channel.PRODUCTION);
                    assertThat(props.keepPrevious()).isEqualTo(1);
                });
    }

    @Test
    void listsAreSeparatedByCommas() {
        app.withPropertyValues("gata.chat.loading.channels=QA,PRODUCTION", "gata.chat.loading.trusted-keys=a.pem,b.pem",
                "gata.chat.loading.keep-previous=3").run(context -> {
                    LoadingProperties props = context.getBean(LoadingProperties.class);
                    assertThat(props.channels()).containsExactlyInAnyOrder(Channel.QA, Channel.PRODUCTION);
                    assertThat(props.trustedKeys()).hasSize(2);
                    assertThat(props.keepPrevious()).isEqualTo(3);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"keep-previous=0", "keep-previous=-1", "channels=", "channels=STAGING", "evaluation-margin=1.5"})
    void aWrongValueStopsTheStart(String setting) {
        app.withPropertyValues("gata.chat.loading." + setting).run(context -> assertThat(context).hasFailed());
    }

    @Test
    void theWorkDirectoryIsNotTheReleaseFolder() {
        app.withPropertyValues("gata.chat.loading.folder=releases", "gata.chat.loading.work-dir=other/../releases")
                .run(context -> assertThat(context).getFailure().rootCause().hasMessageContaining("must not be the release folder"));
    }
}
