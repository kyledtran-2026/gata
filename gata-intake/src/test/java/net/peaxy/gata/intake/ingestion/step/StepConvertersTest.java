package net.peaxy.gata.intake.ingestion.step;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.core.convert.ConversionFailedException;
import org.springframework.core.convert.support.DefaultConversionService;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StepConvertersTest {

    private static DefaultConversionService conversions() {
        // Spring's defaults include the generic String-to-enum factory, which knows only constant
        // names; the converters must win over it, as they do in the application.
        DefaultConversionService service = new DefaultConversionService();
        service.addConverter(new StepConverters.FromString());
        service.addConverter(new StepConverters.FromInteger());
        return service;
    }

    @Test
    void requestParametersTakeAnIdOrACode() {
        DefaultConversionService service = conversions();
        assertThat(service.convert("400", Step.class)).isSameAs(Step.CHUNK);
        assertThat(service.convert("chunk", Step.class)).isSameAs(Step.CHUNK);
        assertThat(service.convert("CHUNK", Step.class)).isSameAs(Step.CHUNK);
        assertThat(service.convert(300, Step.class)).isSameAs(Step.DESCRIBE_IMAGES);
    }

    @Test
    void anUnknownStepNamesTheKnownOnes() {
        assertThatThrownBy(() -> conversions().convert("chop", Step.class))
                .isInstanceOf(ConversionFailedException.class)
                .hasRootCauseMessage("Unknown step 'chop'; use an id or a code: " + String.join(", ",
                        List.of(Step.values()).stream().map(Step::toString).toList()));
    }

    @Test
    void configurationListsMixIdsAndCodes() {
        // YAML numbers reach the binder as Integers, YAML words as Strings.
        MapConfigurationPropertySource source = new MapConfigurationPropertySource(Map.of(
                "lane.steps[0]", 300, "lane.steps[1]", "reread_table_pages", "lane.steps[2]", "320"));
        Binder binder = new Binder(List.of(source), null, conversions());
        assertThat(binder.bind("lane.steps", Bindable.listOf(Step.class)).get())
                .containsExactly(Step.DESCRIBE_IMAGES, Step.REREAD_TABLE_PAGES, Step.EXTRACT_TABLES);
    }
}
