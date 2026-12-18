package net.peaxy.gata.intake.llm.failure;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.annotation.Validated;

/**
 * How model steps treat a failure of one item ({@code gata.llm.items.*}). One setting for every
 * step (300, 310, 320, 500, 600), so they behave the same way.
 *
 * @param maxConsecutiveTimeouts items in a row whose call may time out before the step stops and
 *                               retries ({@link TimeoutStreak}). A single timeout is the item's: it
 *                               fails and the step goes on.
 */
@Validated
@ConfigurationProperties("gata.llm.items")
public record ItemFailureProperties(@Positive @DefaultValue("3") int maxConsecutiveTimeouts) {

    /** Registers the properties; a nested class, so the record and its registration stay together. */
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ItemFailureProperties.class)
    static class Registration {
    }
}
