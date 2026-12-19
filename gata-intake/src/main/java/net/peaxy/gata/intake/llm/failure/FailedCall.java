package net.peaxy.gata.intake.llm.failure;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import net.peaxy.gata.core.llm.LlmCall;
import net.peaxy.gata.core.llm.LlmException;
import tools.jackson.core.JacksonException;

import java.util.List;
import java.util.Objects;

/**
 * One model call that failed for an item: why, and the call itself. A step collects them while it
 * works on the item (a cut-off and its retry are two) and hands them to
 * {@link LlmFailureRepository#replace} with the item's result.
 *
 * @param kind  the stored kind
 * @param error the message as the step reports it
 * @param call  the request as sent and what came back
 */
public record FailedCall(Kind kind, String error, LlmCall call) {

    /** Why the call failed; the value stored in gata_llm_failures.kind. */
    @Catalogued(name = "failureKind", description = "Why a model call failed.", columns = "gata_llm_failures.kind")
    public enum Kind implements CodedValue {

        TRUNCATED("Cut off",
                "The answer was cut off at max_tokens: a repetition loop or a reasoning pass that did not end."),
        INVALID_JSON("Invalid JSON", "The answer is not JSON of the requested shape."),
        NO_USABLE_ANSWER("No usable answer",
                "Valid JSON the step could not use, for example no question that survived cleaning."),
        REJECTED("Rejected", "The server answered with a 4xx error, no choices, or empty content."),
        TIMED_OUT("Timed out", "No answer within GATA's request timeout, or a gateway answered 504.");

        private final String label;
        private final String description;

        Kind(String label, String description) {
            this.label = label;
            this.description = description;
        }

        @Override
        public String code() {
            return name();
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String description() {
            return description;
        }
    }

    public FailedCall {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(error, "error");
        Objects.requireNonNull(call, "call");
    }

    /**
     * The kind of a rejection. Invalid JSON is told apart by its cause, the parser's exception,
     * not by its message, so rewording the message cannot change the kind.
     */
    public static Kind kindOf(LlmException.Rejected e) {
        return switch (e) {
            case LlmException.Truncated t -> Kind.TRUNCATED;
            case LlmException.Rejected r -> r.getCause() instanceof JacksonException ? Kind.INVALID_JSON : Kind.REJECTED;
        };
    }

    /**
     * Adds the exception's call to {@code calls} as a failure of the given kind. An exception
     * without a call (a mock in a test, an embedding call) adds nothing: there is no request to keep.
     */
    public static void add(List<FailedCall> calls, Kind kind, LlmException e) {
        if (e.call() != null) {
            calls.add(new FailedCall(kind, e.getMessage(), e.call()));
        }
    }

    /** {@link #add(List, Kind, LlmException)} with the kind of the rejection. */
    public static void add(List<FailedCall> calls, LlmException.Rejected e) {
        add(calls, kindOf(e), e);
    }
}
