package net.peaxy.gata.intake.source;

import net.peaxy.gata.intake.ingestion.model.ProjectRef;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * A source's settings as a connector sees them: the {@code config} JSON object, the resolved
 * credential, and the project with the object names that place it in shared storage. Values come
 * from JSON, so a connector reads them through the typed accessors here, which turn a wrong shape
 * into {@link SourceException.Misconfigured} rather than a ClassCastException.
 *
 * @param sourceId null while a source is being created and its config is validated
 */
public record SourceConfig(@Nullable UUID sourceId, ProjectRef project, Map<String, Object> values,
                           @Nullable String secret) {

    public SourceConfig {
        Objects.requireNonNull(project, "project");
        values = values == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    public String requiredString(String key) {
        String value = string(key);
        if (value == null || value.isBlank()) {
            throw new SourceException.Misconfigured("config." + key + " is required");
        }
        return value;
    }

    public @Nullable String string(String key) {
        Object value = values.get(key);
        if (value == null || value instanceof String) {
            return (String) value;
        }
        throw new SourceException.Misconfigured("config." + key + " must be a string, not " + value);
    }

    /** A list of strings; a single string is read as a list of one. Empty when absent. */
    public List<String> strings(String key) {
        Object value = values.get(key);
        return switch (value) {
            case null -> List.of();
            case String s -> List.of(s);
            case List<?> list -> list.stream().map(item -> {
                if (item instanceof String s) {
                    return s;
                }
                throw new SourceException.Misconfigured("config." + key + " must hold strings, not " + item);
            }).toList();
            default -> throw new SourceException.Misconfigured("config." + key + " must be a list of strings, not " + value);
        };
    }

    public String requiredSecret() {
        if (secret == null || secret.isBlank()) {
            throw new SourceException.Misconfigured("This source needs a credential: set secretRef to the name of the "
                    + "environment variable that holds it");
        }
        return secret;
    }

    /** Never prints the secret. */
    @Override
    public String toString() {
        return "SourceConfig[sourceId=" + sourceId + ", project=" + project.projectId() + ", values=" + values
                + ", secret=" + (secret == null ? null : "******") + "]";
    }
}
