package net.peaxy.gata.chat.onprem.store;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings of the Postgres store ({@code gata.chat.store.*}). The search defaults are GATA-Intake's,
 * which its evaluation baselines are measured with.
 *
 * @param efSearch          HNSW candidates examined per vector search; higher finds more of the true
 *                          neighbors and takes longer. Raised to the rows a search asks for
 * @param questionOverfetch question rows read per chunk asked for: the nearest questions often belong
 *                          to the same chunk, which counts once
 * @param indexBuildMemory  memory for building one index of a new release; a vector index builds many
 *                          times faster when it fits
 * @param indexBuildWorkers extra processes per index build. In a container, Postgres then needs a
 *                          shared memory size ({@code shm_size}) above {@code indexBuildMemory}; Docker's
 *                          default is 64 MB, so 0 is the default here
 */
@Validated
@ConfigurationProperties("gata.chat.store")
public record StoreProperties(
        @Positive @Max(PostgresReleaseIndex.MAX_EF_SEARCH) @DefaultValue("100") int efSearch,
        @Positive @DefaultValue("5") int questionOverfetch,
        @NotNull @Pattern(regexp = "[1-9][0-9]*(MB|GB)") @DefaultValue("512MB") String indexBuildMemory,
        @PositiveOrZero @DefaultValue("0") int indexBuildWorkers) {
}
