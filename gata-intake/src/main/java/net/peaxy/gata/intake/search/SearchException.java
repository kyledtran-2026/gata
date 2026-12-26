package net.peaxy.gata.intake.search;

import net.peaxy.gata.intake.baseline.BaselineLevel;
import net.peaxy.gata.intake.embedding.space.EmbeddingSpace;

import java.util.UUID;

/** Why a search, an evaluation, or an image request cannot be served. Sealed, so the exception handler maps every case. */
public sealed abstract class SearchException extends RuntimeException
        permits SearchException.Invalid, SearchException.ProjectNotFound, SearchException.NoActiveSpace,
        SearchException.SpaceNotServed, SearchException.ImageNotFound, SearchException.NotBuilt,
        SearchException.RerankerUnusable {

    private SearchException(String message) {
        super(message);
    }

    /** The request itself is wrong: empty query, no projects, a malformed question set. */
    public static final class Invalid extends SearchException {
        public Invalid(String message) {
            super(message);
        }
    }

    public static final class ProjectNotFound extends SearchException {
        public ProjectNotFound(UUID projectId) {
            super("Project " + projectId + " not found");
        }
    }

    /** Vector search needs an ACTIVE space; keyword search does not. */
    public static final class NoActiveSpace extends SearchException {
        public NoActiveSpace() {
            super("No embedding space is ACTIVE; use mode KEYWORD, or activate a space");
        }
    }

    /**
     * The ACTIVE space is not the configured model, so a query embedded here would be compared with
     * vectors of another model: meaningless distances, not an error the database would notice.
     */
    public static final class SpaceNotServed extends SearchException {
        public SpaceNotServed(EmbeddingSpace active) {
            super("The ACTIVE embedding space " + active.id() + " (" + active.name() + ") is not the configured"
                    + " model; configure its model, or activate the configured model's space, to search by vector");
        }
    }

    /** No image row with this id, or its file is no longer in the object store. */
    public static final class ImageNotFound extends SearchException {
        public ImageNotFound(UUID imageId) {
            super("Image " + imageId + " not found");
        }
    }

    /** An evaluation asks for the reranker, whose scores mean nothing. A search keeps the fused order instead. */
    public static final class RerankerUnusable extends SearchException {
        public RerankerUnusable(String message) {
            super(message);
        }
    }

    /** The baseline a search names has nothing of the project to search in the ACTIVE space. */
    public static final class NotBuilt extends SearchException {
        public NotBuilt(UUID projectId, BaselineLevel level) {
            super("Baseline " + level + " of project " + projectId + " is not built in the ACTIVE embedding space;"
                    + " POST /api/v1/projects/" + projectId + "/baseline?levels=" + level + " builds it");
        }
    }
}
