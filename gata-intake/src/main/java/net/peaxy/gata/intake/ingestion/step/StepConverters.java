package net.peaxy.gata.intake.ingestion.step;

import org.springframework.boot.context.properties.ConfigurationPropertiesBinding;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;

/**
 * Lets request parameters, path variables, and configuration properties be typed {@link Step} and
 * written as an id or a code: {@code ?fromStep=chunk} and {@code ?fromStep=400} are the same request,
 * and {@code steps: [describe_images, 310]} is a valid lane list.
 *
 * <p>Spring Boot adds every {@link Converter} bean to the MVC conversion service, and those marked
 * {@link ConfigurationPropertiesBinding} to property binding as well. A converter for exactly
 * String to Step is found before Spring's generic String-to-enum factory, which only knows the
 * constant names.
 *
 * <p>The converters are classes, not lambdas: Spring reads a converter's source and target types
 * from its generic signature, which a lambda does not keep.
 */
@Configuration(proxyBeanMethods = false)
public class StepConverters {

    /** {@code "400"}, {@code "chunk"}, {@code "CHUNK"}; anything else fails with the known steps listed. */
    public static final class FromString implements Converter<String, Step> {
        @Override
        public Step convert(String source) {
            return Step.parse(source);
        }
    }

    /** A number in YAML ({@code 300}) reaches the binder as an Integer, not as text. */
    public static final class FromInteger implements Converter<Integer, Step> {
        @Override
        public Step convert(Integer source) {
            return Step.of(source);
        }
    }

    @Bean
    @ConfigurationPropertiesBinding
    static FromString stepFromString() {
        return new FromString();
    }

    @Bean
    @ConfigurationPropertiesBinding
    static FromInteger stepFromInteger() {
        return new FromInteger();
    }
}
