package net.peaxy.gata.intake.common.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Hands {@code gata.text.*} to {@link StringCleaner} when the application starts, before any
 * worker runs a step. Text cleaned with other settings is only redone by a refresh from the step
 * that read it (step 400 for chunks).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(TextNormalizationProperties.class)
public class TextNormalizationConfig {

    private static final Logger LOG = LoggerFactory.getLogger(TextNormalizationConfig.class);

    public TextNormalizationConfig(TextNormalizationProperties props) {
        TextNormalization settings = props.toNormalization();
        StringCleaner.configure(settings);
        LOG.info("Text normalization: hyphen look-alikes {}, typographic spaces {}, NFC {}",
                onOff(settings.hyphens()), onOff(settings.spaces()), onOff(settings.nfc()));
    }

    private static String onOff(boolean on) {
        return on ? "on" : "off";
    }
}
