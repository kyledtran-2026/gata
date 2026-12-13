package net.peaxy.gata.intake.ingestion.model;

import java.util.List;

/** A supported extension, the content types accepted for it, and whether it has a step list. */
public record DocType(String ext, List<String> contentTypes, boolean hasSteps) {
}
