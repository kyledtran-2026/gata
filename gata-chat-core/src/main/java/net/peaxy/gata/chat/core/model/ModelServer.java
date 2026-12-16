package net.peaxy.gata.chat.core.model;

import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.util.Objects;

/**
 * One configured model: what it is used for, the OpenAI-compatible server, and the served name.
 *
 * @param url    including /v1, for example http://localhost:8001/v1
 * @param model  the name sent in requests
 * @param apiKey sent as a Bearer token; null when the server needs none
 */
public record ModelServer(Role role, URI url, String model, @Nullable String apiKey) {

    public enum Role { CHAT, EMBEDDING }

    public ModelServer {
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(url, "url");
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException(role + " model name is missing");
        }
        apiKey = apiKey == null || apiKey.isBlank() ? null : apiKey;
    }

    /** Never print the API key. */
    @Override
    public String toString() {
        return role + " model " + model + " at " + url;
    }
}
