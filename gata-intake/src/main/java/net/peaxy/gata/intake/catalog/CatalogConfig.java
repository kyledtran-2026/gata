package net.peaxy.gata.intake.catalog;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The enum catalog as a bean: scanned once, at startup, so a bad enum stops the application there. */
@Configuration
public class CatalogConfig {

    @Bean
    EnumCatalog enumCatalog() {
        return EnumCatalog.scan();
    }
}
