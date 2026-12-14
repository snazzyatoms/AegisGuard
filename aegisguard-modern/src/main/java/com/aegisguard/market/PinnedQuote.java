package com.aegisguard.market;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * One-shot pinned numeric quote for a market confirm screen.
 *
 * <p>Plot sales (#225) and auction bids (#224) both show a number and charge
 * later. The holder keeps the number the player saw. {@link #tryConsume(long)}
 * is the only transition that may begin a debit: call it under the plot lock
 * before {@code withdraw}. It fails after cancel, expiry, or a previous
 * consume, so a double-click or a late timeout cannot charge twice.
 * {@link #reopen()} is the only way back to OPEN, and only after a withdraw
 * that moved no money. Compare the live number with
 * {@link #valuesMatch(double, double)} and run the re-read plus the debit
 * inside {@link #underPlotLock} so another region thread cannot reprice or
 * settle the same plot in between.
 *
 * <p>#224 must use this quote (pin, consume, lock, compare) rather than a
 * second confirm mechanism.
 */
public final class PinnedQuote {

    public enum State {
        OPEN,
        CONSUMED,
        CANCELLED,
        EXPIRED
    }

    private final UUID plotId;
    private final UUID playerId;
    private final double pinnedValue;
    /** When false, the charge is the live value read under the plot lock. */
    private final boolean pinValue;
    private final long expiresAtMillis;
    private final AtomicReference<State> state = new AtomicReference<>(State.OPEN);

    private PinnedQuote(UUID plotId, UUID playerId, double pinnedValue,
                        boolean pinValue, long expiresAtMillis) {
        this.plotId = plotId;
        this.playerId = playerId;
        this.pinnedValue = pinnedValue;
        this.pinValue = pinValue;
        this.expiresAtMillis = expiresAtMillis;
    }

    /**
     * Pin {@code value} until {@code timeoutMillis} elapses. A non-positive
     * timeout never expires on the clock (the player can still cancel).
     */
    public static PinnedQuote pin(UUID plotId, UUID playerId, double value,
                                  long nowMillis, long timeoutMillis) {
        long expires = timeoutMillis <= 0L ? Long.MAX_VALUE : nowMillis + timeoutMillis;
        return new PinnedQuote(plotId, playerId, value, true, expires);
    }

    /**
     * Accept whatever finite positive price is on the plot when the lock is
     * held. Used only when sale confirmation is turned off.
     */
    public static PinnedQuote live(UUID plotId, UUID playerId) {
        return new PinnedQuote(plotId, playerId, Double.NaN, false, Long.MAX_VALUE);
    }

    public UUID plotId() { return plotId; }
    public UUID playerId() { return playerId; }
    public double pinnedValue() { return pinnedValue; }
    public boolean pinsValue() { return pinValue; }
    public long expiresAtMillis() { return expiresAtMillis; }
    public State state() { return state.get(); }

    public static boolean valuesMatch(double pinned, double live) {
        return Double.isFinite(pinned) && Double.isFinite(live) && Double.compare(pinned, live) == 0;
    }

    /** True when {@code live} is still the number this quote is allowed to charge. */
    public boolean matchesLive(double live) {
        if (!pinValue) return Double.isFinite(live) && live > 0.0D;
        return valuesMatch(pinnedValue, live);
    }

    /** The amount to debit when {@link #matchesLive(double)} is true. */
    public double chargeAmount(double live) {
        return pinValue ? pinnedValue : live;
    }

    /**
     * Move OPEN → CONSUMED. This is the only transition that may begin a debit,
     * and it must happen before any withdraw. Fails when the quote was
     * cancelled, already consumed, or {@code nowMillis} is at or past the
     * deadline (that path records EXPIRED and must not be followed by a charge).
     */
    public boolean tryConsume(long nowMillis) {
        if (nowMillis >= expiresAtMillis) {
            state.compareAndSet(State.OPEN, State.EXPIRED);
            return false;
        }
        return state.compareAndSet(State.OPEN, State.CONSUMED);
    }

    /**
     * Move CONSUMED → OPEN after a withdraw that transferred nothing, so the
     * same confirm can be retried. Does not run for a cancelled or expired
     * quote. Callers that already took money must refund that amount once
     * instead of reopening.
     */
    public boolean reopen() {
        return state.compareAndSet(State.CONSUMED, State.OPEN);
    }

    /** Move OPEN → CANCELLED. A consumed or expired quote stays as it is. */
    public boolean tryCancel() {
        return state.compareAndSet(State.OPEN, State.CANCELLED);
    }

    /** Clock expiry. Does nothing before the deadline or when timeout is off. */
    public boolean tryExpire(long nowMillis) {
        if (expiresAtMillis == Long.MAX_VALUE || nowMillis < expiresAtMillis) return false;
        return state.compareAndSet(State.OPEN, State.EXPIRED);
    }

    /**
     * The scheduler task fired, which is the deadline even if the wall clock
     * is a tick behind. No-op when this quote does not expire.
     */
    public boolean expireFromScheduler() {
        if (expiresAtMillis == Long.MAX_VALUE) return false;
        return state.compareAndSet(State.OPEN, State.EXPIRED);
    }

    /**
     * Run {@code body} while holding the shared per-plot lock. Returns false
     * when the lock is not available; the body is not called and must not
     * have charged anyone. The lock is a non-blocking {@code tryLock} so a
     * Folia region thread never waits on another region (#122).
     */
    public static boolean underPlotLock(PlotAuctionService auctions, UUID plotId, Runnable body) {
        if (auctions == null || plotId == null || body == null) return false;
        if (!auctions.tryLockPlot(plotId)) return false;
        try {
            body.run();
            return true;
        } finally {
            auctions.unlockPlot(plotId);
        }
    }
}
