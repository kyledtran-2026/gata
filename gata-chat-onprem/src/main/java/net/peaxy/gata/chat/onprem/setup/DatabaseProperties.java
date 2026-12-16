package net.peaxy.gata.chat.onprem.setup;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * GATA-CHAT's own database ({@code gata.chat.database.*}); {@code spring.datasource} connects to it.
 *
 * @param name     the only database migrations may run in, checked before Flyway starts. Limited to
 *                 characters that are safe inside a quoted identifier, because CREATE DATABASE takes
 *                 no bind parameter
 * @param adminUrl JDBC URL of the server's maintenance database, used only to create {@code name}
 */
@Validated
@ConfigurationProperties("gata.chat.database")
public record DatabaseProperties(@NotNull @Pattern(regexp = "[a-z][a-z0-9_-]{0,62}") String name,
                                 @NotBlank String adminUrl) {
}
