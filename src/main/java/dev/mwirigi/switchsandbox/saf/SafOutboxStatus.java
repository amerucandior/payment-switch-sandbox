package dev.mwirigi.switchsandbox.saf;

public enum SafOutboxStatus {
    PENDING,
    IN_PROGRESS,
    DELIVERED,
    RETRY_SCHEDULED,
    FAILED_PERMANENT,
    DEAD_LETTERED
}
