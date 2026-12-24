package net.peaxy.gata.intake.baseline;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(BaselineProperties.class)
public class BaselineConfig {
}
