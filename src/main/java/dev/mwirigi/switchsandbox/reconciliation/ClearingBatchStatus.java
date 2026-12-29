package dev.mwirigi.switchsandbox.reconciliation;

public enum ClearingBatchStatus {
    INGESTED,
    PROCESSING,
    RECONCILED_CLEAN,
    RECONCILED_WITH_DISCREPANCIES,
    FAILED
}
