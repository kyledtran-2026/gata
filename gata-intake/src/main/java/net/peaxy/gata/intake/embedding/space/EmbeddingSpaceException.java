package net.peaxy.gata.intake.embedding.space;

import net.peaxy.gata.core.embedding.CanaryResult;

/**
 * Problems with embedding spaces. Sealed, so the exception handler maps every case to a status and
 * step 700 decides with an exhaustive switch whether to fail or retry.
 */
public sealed abstract class EmbeddingSpaceException extends RuntimeException
        permits EmbeddingSpaceException.NotFound, EmbeddingSpaceException.NotServed,
        EmbeddingSpaceException.InvalidState, EmbeddingSpaceException.NotReady,
        EmbeddingSpaceException.CanaryMismatch {

    private EmbeddingSpaceException(String message) {
        super(message);
    }

    public static final class NotFound extends EmbeddingSpaceException {
        public NotFound(short id) {
            super("Embedding space " + id + " not found");
        }
    }

    /**
     * The space is not the configured model, so this instance cannot embed in it: its canaries
     * cannot be checked, and it cannot be activated, because queries would be embedded by another model.
     */
    public static final class NotServed extends EmbeddingSpaceException {
        public NotServed(EmbeddingSpace space, String configuredFingerprint) {
            super("Embedding space " + space.id() + " (" + space.name() + ") is not the configured model (fingerprint "
                    + configuredFingerprint.substring(0, 12) + "); configure its model to use it");
        }
    }

    /** The operation does not fit the space's status, for example retiring the ACTIVE space. */
    public static final class InvalidState extends EmbeddingSpaceException {
        public InvalidState(String message) {
            super(message);
        }
    }

    /** The space cannot be activated yet: active chunks lack vectors, or it has no passing check. */
    public static final class NotReady extends EmbeddingSpaceException {
        public NotReady(String message) {
            super(message);
        }
    }

    /**
     * The server's vectors differ from the space's canaries: a different weights file, quantization,
     * or server version. Retrying does not help; stored vectors would not match.
     */
    public static final class CanaryMismatch extends EmbeddingSpaceException {
        private final CanaryResult result;

        public CanaryMismatch(EmbeddingSpace space, CanaryResult result) {
            super("The embedding server does not reproduce space %d (%s): canary %d has cosine %.6f, below %.6f"
                    .formatted(space.id(), space.name(), result.worstCanaryNo(), result.minCosine(), space.minCanaryCosine()));
            this.result = result;
        }

        public CanaryResult result() {
            return result;
        }
    }
}
