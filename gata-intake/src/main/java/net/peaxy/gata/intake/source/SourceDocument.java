package net.peaxy.gata.intake.source;

import net.peaxy.gata.intake.ingestion.model.DocumentStatus;
import net.peaxy.gata.intake.ingestion.model.RetireReason;
import org.jspecify.annotations.Nullable;

import java.util.UUID;

/** What a sync needs to know about one of its source's documents. */
public record SourceDocument(UUID id, String externalId, DocumentStatus status, @Nullable RetireReason retiredReason,
                             @Nullable UUID parentId) {

    public boolean active() {
        return status == DocumentStatus.ACTIVE;
    }

    public boolean retiredByHand() {
        return status == DocumentStatus.RETIRED && retiredReason == RetireReason.MANUAL;
    }
}
