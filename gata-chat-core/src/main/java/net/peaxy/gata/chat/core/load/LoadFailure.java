package net.peaxy.gata.chat.core.load;

import net.peaxy.gata.chat.core.error.ChatException;
import net.peaxy.gata.core.llm.LlmException;
import net.peaxy.gata.core.release.ReleaseException;
import net.peaxy.gata.core.release.source.SyncFailure;

/**
 * Why a load failed, by what an administrator does about it. The exception's message has the detail.
 */
public enum LoadFailure {

    /** Damaged, or not written by a correct producer. Get the package again. */
    PACKAGE_INVALID(false),
    /** A format or vector size this version of GATA-CHAT cannot load. Update GATA-CHAT. */
    UNSUPPORTED(false),
    /** Signed, but not by a trusted key, or changed after signing. */
    SIGNATURE_INVALID(false),
    /** Unsigned, and this install requires signatures. */
    UNSIGNED(false),
    /** For a channel this install does not accept. */
    CHANNEL_REFUSED(false),
    /** The embedding server answers, but not with the release's model. Fix the server, then load again. */
    CANARY_FAILED(false),
    /** The embedding server refuses the canaries or returns vectors of another size. */
    EMBEDDING_REJECTED(false),
    /** The release is loaded already, or the state of its project does not allow it. */
    CONFLICT(false),
    /** The embedding server, the file store or the package's source does not answer. */
    UNAVAILABLE(true),
    /** Anything else; the server log has the cause. */
    INTERNAL(false);

    private final boolean transientFailure;

    LoadFailure(boolean transientFailure) {
        this.transientFailure = transientFailure;
    }

    /** Whether the same package can load later without anyone changing something. */
    public boolean isTransient() {
        return transientFailure;
    }

    /** Exhaustive over each sealed hierarchy, so a new failure does not compile until it is placed. */
    public static LoadFailure of(Throwable failure) {
        return switch (failure) {
            case ReleaseException r -> switch (r) {
                case ReleaseException.Corrupt c -> PACKAGE_INVALID;
                case ReleaseException.Unsupported u -> UNSUPPORTED;
                case ReleaseException.SignatureInvalid s -> SIGNATURE_INVALID;
                case ReleaseException.Unsigned u -> UNSIGNED;
                case ReleaseException.ChannelRefused c -> CHANNEL_REFUSED;
                case ReleaseException.CanaryFailed c -> CANARY_FAILED;
                case ReleaseException.UnknownRelease u -> PACKAGE_INVALID;
            };
            case LlmException l -> switch (l) {
                case LlmException.Unavailable u -> UNAVAILABLE;
                case LlmException.Rejected r -> EMBEDDING_REJECTED;
            };
            case SyncFailure s -> switch (s) {
                case SyncFailure.Unavailable u -> UNAVAILABLE;
                case SyncFailure.HashMismatch h -> UNAVAILABLE; // the file changed between listing and copying
                case SyncFailure.NotFound n -> UNAVAILABLE;
                case SyncFailure.Unauthorized u -> INTERNAL;
                case SyncFailure.Rejected r -> INTERNAL;
            };
            case ChatException c -> switch (c) {
                case ChatException.Unavailable u -> UNAVAILABLE;
                case ChatException.Conflict x -> CONFLICT;
                case ChatException.NotFound n -> CONFLICT;
                case ChatException.InvalidRequest i -> INTERNAL;
                case ChatException.NotSignedIn n -> INTERNAL;
                case ChatException.Forbidden f -> INTERNAL;
            };
            default -> INTERNAL;
        };
    }
}
