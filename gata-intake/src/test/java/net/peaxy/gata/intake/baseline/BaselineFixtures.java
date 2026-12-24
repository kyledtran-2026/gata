package net.peaxy.gata.intake.baseline;

import net.peaxy.gata.core.embedding.EmbeddingSpec;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** A run, an embedding space and drafts for the baseline tests. */
final class BaselineFixtures {

    static final UUID PROJECT = new UUID(0, 1);
    static final Instant COMPLETED = Instant.parse("2026-12-20T10:00:00Z");
    static final BaselineRun.Profile PROFILE = new BaselineRun.Profile(new UUID(0, 9), "generic", 3);

    private BaselineFixtures() {
    }

    static EmbeddingSpace space(int id) {
        EmbeddingSpec spec = EmbeddingSpec.of("test/model", "a".repeat(40), 3, EmbeddingSpec.Pooling.LAST_TOKEN, true,
                EmbeddingSpec.TEXT, "b".repeat(64));
        return new EmbeddingSpace((short) id, spec.name(), spec, "{instruction}{query}", "Find it", 8192, 1,
                EmbeddingSpace.IndexPrecision.HALFVEC, 16, 64, 0.999, EmbeddingSpace.SpaceStatus.ACTIVE, COMPLETED,
                COMPLETED, null);
    }

    static BaselineRun run(int no) {
        return run(no, "application/pdf", COMPLETED);
    }

    static BaselineRun run(int no, String contentType, @Nullable Instant completedAt) {
        return new BaselineRun(new UUID(1, no), "manual-" + no + ".pdf", new UUID(2, no), "runs/" + no + "/",
                contentType, completedAt, PROFILE);
    }

    static BaselineDraft draft(int ordinal, String text) {
        return new BaselineDraft(ordinal, "", "", text, 10, 0, 0, List.of("4-6"), List.of(ordinal));
    }
}
