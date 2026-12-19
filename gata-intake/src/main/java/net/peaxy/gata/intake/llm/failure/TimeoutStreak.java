package net.peaxy.gata.intake.llm.failure;

import net.peaxy.gata.core.llm.LlmException;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The timeouts of one step attempt's items, so every model step treats them the same way.
 *
 * <p>One timeout belongs to its item: often a long input or a model generating far past its usual
 * length. The item fails with its call recorded, and the step goes on. {@code limit} timeouts in a
 * row, with no answer between them, belong to the server or a gateway (a proxy timeout below what
 * the items need): going on would only make every remaining item wait out the same timeout, so the
 * step stops with Retry. Any answer, usable or not, resets the count.
 *
 * <p>One per step attempt, shared by the attempt's item threads.
 */
public final class TimeoutStreak {

    private final int limit;
    private final AtomicInteger inARow = new AtomicInteger();
    private final AtomicLong itemsTimedOut = new AtomicLong();

    /** @param limit timeouts in a row that stop the step ({@code gata.llm.items.max-consecutive-timeouts}) */
    public TimeoutStreak(int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be at least 1, not " + limit);
        }
        this.limit = limit;
    }

    /** The server answered an item, whatever the answer was. */
    public void answered() {
        inARow.set(0);
    }

    /**
     * An item's call timed out.
     *
     * @param itemLabel the item as errors name it, for the error that stops the step
     * @return the item's failed call (empty when the exception carries none), to store with its failure
     * @throws LlmException.TimedOut when this timeout makes {@code limit} in a row: a timeout,
     *                                not an unavailable server, so the step retries rather than
     *                                pausing the server, which answers
     */
    public List<FailedCall> timedOut(LlmException.TimedOut timeout, String itemLabel) {
        int n = inARow.incrementAndGet();
        if (n >= limit) {
            throw new LlmException.TimedOut(("%d items in a row timed out, which points at the server or a gateway"
                    + " timeout, not the items; last %s: %s").formatted(n, itemLabel, timeout.getMessage()), timeout);
        }
        itemsTimedOut.incrementAndGet();
        List<FailedCall> calls = new ArrayList<>(1);
        FailedCall.add(calls, FailedCall.Kind.TIMED_OUT, timeout);
        return calls;
    }

    /** Items that failed by timing out in this attempt; the timeout that stopped the step is not one. */
    public long count() {
        return itemsTimedOut.get();
    }
}
