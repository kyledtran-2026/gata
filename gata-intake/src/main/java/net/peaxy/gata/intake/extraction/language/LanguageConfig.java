package net.peaxy.gata.intake.extraction.language;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Creates the one {@link LanguageDetection}, which is itself free of Spring so tests build it directly. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(LanguageProperties.class)
public class LanguageConfig {

    @Bean
    public LanguageDetection languageDetection(LanguageProperties settings) {
        return new LanguageDetection(settings);
    }
}
