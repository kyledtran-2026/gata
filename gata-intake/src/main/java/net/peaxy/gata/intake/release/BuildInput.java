package net.peaxy.gata.intake.release;

import net.peaxy.gata.core.release.Channel;
import net.peaxy.gata.core.release.ReleaseName;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;

import java.time.Instant;
import java.util.UUID;

/** What the service decided before the build: handed to {@link ReleaseBuilder} on its own thread. */
record BuildInput(UUID releaseId, ReleaseRepository.ProjectInfo project, ReleaseName name, Channel channel,
                  ReleaseDecision decision, EmbeddingSpace space, String queryInstruction, Instant createdAt) {
}
