package dev.mwirigi.switchsandbox.saf;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongUnaryOperator;

/**
 * Computes bounded exponential backoff with full jitter (BR-08).
 */
public final class BackoffCalculator {

    private BackoffCalculator() {
    }

    public static long computeFullJitterDelayMs(int attemptNumber, long baseBackoffMs, long maxBackoffMs) {
        return computeFullJitterDelayMs(
                attemptNumber,
                baseBackoffMs,
                maxBackoffMs,
                bound -> bound <= 1L ? 0L : ThreadLocalRandom.current().nextLong(bound)
        );
    }

    public static long computeFullJitterDelayMs(
            int attemptNumber,
            long baseBackoffMs,
            long maxBackoffMs,
            LongUnaryOperator randomBelowBound
    ) {
        if (attemptNumber < 1) {
            throw new IllegalArgumentException("attemptNumber must be >= 1");
        }
        if (baseBackoffMs <= 0 || maxBackoffMs < baseBackoffMs) {
            throw new IllegalArgumentException("Invalid backoff bounds");
        }
        int shift = Math.min(attemptNumber - 1, 20);
        long exponential;
        try {
            exponential = Math.multiplyExact(baseBackoffMs, 1L << shift);
        } catch (ArithmeticException overflow) {
            exponential = maxBackoffMs;
        }
        long cap = Math.min(exponential, maxBackoffMs);
        long jitter = randomBelowBound.applyAsLong(cap + 1L);
        return Math.max(0L, Math.min(jitter, cap));
    }
}
