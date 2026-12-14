package net.peaxy.gata.core.release;

import net.peaxy.gata.core.embedding.CanaryResult;
import org.jspecify.annotations.Nullable;

import java.util.Set;
import java.util.UUID;

/**
 * Why a package cannot be read or loaded, grouped by what the operator does about it. Sealed, so
 * a loader and an exception handler map every case with an exhaustive switch.
 */
public sealed abstract class ReleaseException extends RuntimeException
        permits ReleaseException.Corrupt, ReleaseException.Unsupported, ReleaseException.SignatureInvalid,
        ReleaseException.Unsigned, ReleaseException.ChannelRefused, ReleaseException.CanaryFailed,
        ReleaseException.UnknownRelease {

    private ReleaseException(String message, @Nullable Throwable cause) {
        super(message, cause);
    }

    /**
     * The package is damaged or was not written by a correct producer: an unreadable or invalid
     * record, a missing or unlisted entry, a size, hash or count that differs. Get the package again.
     */
    public static final class Corrupt extends ReleaseException {

        private final @Nullable String entry;

        public Corrupt(@Nullable String entry, String message) {
            this(entry, message, null);
        }

        public Corrupt(@Nullable String entry, String message, @Nullable Throwable cause) {
            super(entry == null ? message : entry + ": " + message, cause);
            this.entry = entry;
        }

        /** The entry that failed, such as {@code data/chunks.ndjson:1204}; null for the package as a whole. */
        public @Nullable String entry() {
            return entry;
        }
    }

    /** The package is of another format or a major version this reader does not know. Update the reader. */
    public static final class Unsupported extends ReleaseException {
        public Unsupported(String message) {
            super(message, null);
        }
    }

    /** A signature is present and does not verify against a trusted key. Never loaded, whatever the settings. */
    public static final class SignatureInvalid extends ReleaseException {
        public SignatureInvalid(String message, @Nullable Throwable cause) {
            super(message, cause);
        }
    }

    /** The package is unsigned and the install requires signatures. */
    public static final class Unsigned extends ReleaseException {
        public Unsigned() {
            super("The package is not signed, and this install requires signed releases", null);
        }
    }

    /** The release's channel is not one this install accepts. */
    public static final class ChannelRefused extends ReleaseException {

        private final Channel channel;

        public ChannelRefused(Channel channel, Set<Channel> accepted) {
            super("The release is for channel " + channel + "; this install accepts " + accepted, null);
            this.channel = channel;
        }

        public Channel channel() {
            return channel;
        }
    }

    /**
     * The install's embedding server does not reproduce the release's canaries closely enough, so
     * its query vectors would not be comparable with the stored ones. Fix the server or its model.
     */
    public static final class CanaryFailed extends ReleaseException {

        private final CanaryResult result;

        public CanaryFailed(CanaryResult result, double minCanaryCosine) {
            super("Canary " + result.worstCanaryNo() + " reached cosine " + result.minCosine()
                    + "; the release requires " + minCanaryCosine, null);
            this.result = result;
        }

        public CanaryResult result() {
            return result;
        }
    }

    /**
     * A feedback bundle names a release this GATA-IN did not build, or one of another project. The
     * bundle is refused whole: its answers were made from data this system cannot resolve.
     */
    public static final class UnknownRelease extends ReleaseException {

        private final UUID releaseId;

        public UnknownRelease(UUID releaseId, String reason) {
            super("Release " + releaseId + " " + reason, null);
            this.releaseId = releaseId;
        }

        public UUID releaseId() {
            return releaseId;
        }
    }
}
