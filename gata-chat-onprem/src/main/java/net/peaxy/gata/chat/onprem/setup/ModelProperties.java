package net.peaxy.gata.chat.onprem.setup;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import net.peaxy.gata.chat.core.model.ModelServer;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.net.URI;
import java.time.Duration;
import java.util.List;

/** The model servers GATA-CHAT calls ({@code gata.chat.models.*}). */
@Validated
@ConfigurationProperties("gata.chat.models")
public record ModelProperties(@Valid @NotNull Endpoint chat, @Valid @NotNull Endpoint embedding,
                              @Valid @NotNull @DefaultValue StartupCheck startupCheck) {

    /** An OpenAI-compatible server and the name it serves the model under. */
    public record Endpoint(@NotNull URI url, @NotBlank String model, @Nullable String apiKey) {

        /** Never print the API key. */
        @Override
        public String toString() {
            return "Endpoint[url=" + url + ", model=" + model + "]";
        }
    }

    /**
     * @param mode    OFF, WARN (log problems and start anyway) or FAIL (stop startup)
     * @param timeout limit for each server
     */
    public record StartupCheck(@NotNull @DefaultValue("WARN") Mode mode,
                               @NotNull @DefaultValue("10s") Duration timeout) {

        public enum Mode { OFF, WARN, FAIL }
    }

    public List<ModelServer> servers() {
        return List.of(
                new ModelServer(ModelServer.Role.CHAT, chat.url(), chat.model(), chat.apiKey()),
                new ModelServer(ModelServer.Role.EMBEDDING, embedding.url(), embedding.model(), embedding.apiKey()));
    }
}
