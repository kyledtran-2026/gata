package local.kdt.gata.questions;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Hypothetical question settings ({@code gata.questions.*}).
 *
 * @param defaultProfile built-in question profile used by a project that selects none. Checked at
 *                       startup against the built-ins, so a typo stops the application instead of
 *                       failing every step 60 later.
 */
@Validated
@ConfigurationProperties("gata.questions")
public record QuestionProperties(
        @NotBlank @DefaultValue("technician") String defaultProfile) {
}
