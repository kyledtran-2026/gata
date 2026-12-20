package net.peaxy.gata.intake.learning.induction;

import net.peaxy.gata.intake.extraction.profile.ExtractionProfile;
import org.jspecify.annotations.Nullable;

import java.util.UUID;

/**
 * A block that may be a heading: a title block, or a paragraph whose first characters look numbered.
 *
 * @param text   the block's plain text, at most {@link HeadingCandidates#MAX_CHARS} characters
 * @param source which kind of block it is, as a heading rule's {@code in} names it
 * @param shape  its leading tokens; null when it has no number or keyword (an unnumbered title)
 */
public record HeadingCandidate(UUID documentId, String text, ExtractionProfile.Source source, int pageIdx,
                               @Nullable HeadingShape shape) {
}
