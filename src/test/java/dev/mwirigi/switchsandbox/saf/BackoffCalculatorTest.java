package dev.mwirigi.switchsandbox.saf;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class BackoffCalculatorTest {

    @Test
    void scalesExponentiallyAndCapsAtMaxBackoffWithFullJitter() {
        // Max random (bound - 1) reveals exact exponential cap per attempt
        assertThat(BackoffCalculator.computeFullJitterDelayMs(1, 1000L, 16000L, bound -> bound - 1)).isEqualTo(1000L);
        assertThat(BackoffCalculator.computeFullJitterDelayMs(2, 1000L, 16000L, bound -> bound - 1)).isEqualTo(2000L);
        assertThat(BackoffCalculator.computeFullJitterDelayMs(3, 1000L, 16000L, bound -> bound - 1)).isEqualTo(4000L);
        assertThat(BackoffCalculator.computeFullJitterDelayMs(4, 1000L, 16000L, bound -> bound - 1)).isEqualTo(8000L);
        assertThat(BackoffCalculator.computeFullJitterDelayMs(5, 1000L, 16000L, bound -> bound - 1)).isEqualTo(16000L);
        assertThat(BackoffCalculator.computeFullJitterDelayMs(10, 1000L, 16000L, bound -> bound - 1)).isEqualTo(16000L);

        // Zero jitter floor
        assertThat(BackoffCalculator.computeFullJitterDelayMs(3, 1000L, 16000L, bound -> 0L)).isEqualTo(0L);
    }
}
