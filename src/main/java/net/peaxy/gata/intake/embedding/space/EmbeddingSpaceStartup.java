package net.peaxy.gata.intake.embedding.space;

import net.peaxy.gata.intake.llm.LlmException;
import net.peaxy.gata.intake.llm.LlmStartupCheckProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * At startup, builds the indexes of every space that receives vectors, then registers the
 * configured embedding model's space if it is new (canaries, indexes) and runs a canary check, so
 * a changed model, weights file, or server shows up in the startup log instead of in stored vectors.
 *
 * <p>The indexes need only the database, so they are built whatever the check mode; a space
 * registered before it had one index per variant gets its two here, and its single index is
 * dropped once both are valid. The check follows {@code gata.llm.startup-check.mode} like the chat
 * and vision check that runs before it ({@code @Order(0)}): OFF skips it, WARN logs problems and
 * starts anyway (registration then happens at the first embedding step or through POST
 * /api/v1/embedding-spaces/register), FAIL stops startup. Database errors always stop startup. An
 * ApplicationRunner, so it finishes before the ingestion worker starts on ApplicationReadyEvent.
 */
@Component
@Order(1)
public class EmbeddingSpaceStartup implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(EmbeddingSpaceStartup.class);

    private final EmbeddingSpaceService spaces;
    private final LlmStartupCheckProperties check;

    public EmbeddingSpaceStartup(EmbeddingSpaceService spaces, LlmStartupCheckProperties check) {
        this.spaces = spaces;
        this.check = check;
    }

    @Override
    public void run(ApplicationArguments args) {
        spaces.ensureReceivingIndexes();
        if (check.mode() == LlmStartupCheckProperties.Mode.OFF) {
            LOG.info("Embedding space check skipped (gata.llm.startup-check.mode=OFF)");
            return;
        }
        String problem;
        try {
            EmbeddingSpaceService.Registration registration = spaces.ensureConfigured();
            EmbeddingSpaceService.CheckOutcome outcome = registration.check() != null
                    ? registration.check()
                    : spaces.check(registration.space().id(), CheckContext.STARTUP);
            if (outcome.result().passed()) {
                return;
            }
            problem = "the embedding server does not reproduce space " + registration.space().id() + " ("
                    + registration.space().name() + "): lowest canary cosine " + "%.6f".formatted(outcome.result().minCosine());
        } catch (LlmException e) {
            problem = "the embedding server cannot be used: " + e.getMessage();
        }
        if (check.mode() == LlmStartupCheckProperties.Mode.FAIL) {
            throw new IllegalStateException("Embedding space check failed (gata.llm.startup-check.mode=FAIL): " + problem);
        }
        LOG.warn("Embedding space check: {}. Starting anyway (mode WARN); step 70 checks again before embedding.", problem);
    }
}
