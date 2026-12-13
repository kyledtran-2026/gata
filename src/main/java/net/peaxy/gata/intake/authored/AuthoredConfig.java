package net.peaxy.gata.intake.authored;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AuthoredProperties.class)
public class AuthoredConfig {
}
