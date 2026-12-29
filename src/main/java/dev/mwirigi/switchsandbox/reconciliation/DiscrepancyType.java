package dev.mwirigi.switchsandbox.reconciliation;

public enum DiscrepancyType {
    MISSING_DOWNSTREAM,
    ORPHAN_DOWNSTREAM,
    AMOUNT_MISMATCH,
    CURRENCY_MISMATCH,
    STATUS_MISMATCH
}
