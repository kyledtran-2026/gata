package net.peaxy.gata.intake.release;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(ReleaseProperties.class)
public class ReleaseConfig {
}
