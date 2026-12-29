package dev.mwirigi.switchsandbox.saf;

import java.time.Instant;
import java.util.UUID;

public record SafDlqItemView(
        UUID messageId,
        UUID transferId,
        SafOutboxStatus status,
        int attemptCount,
        int maxAttempts,
        int replayCount,
        String lastErrorCode,
        String lastOperatorReason,
        Instant nextAttemptAt,
        Instant createdAt
) {
}
