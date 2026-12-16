package net.peaxy.gata.chat.core.store;

import java.util.UUID;

/** A section of a release: {@code sectionNo} counts within its document, from 0 for the root. */
public record SectionKey(UUID documentId, int sectionNo) {
}
