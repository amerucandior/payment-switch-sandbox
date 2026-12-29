package dev.mwirigi.switchsandbox.reconciliation;

import java.util.UUID;

public record ParsedClearingRow(
        int rowNumber,
        UUID transferId,
        String acquirerReference,
        long amountMinor,
        String currency,
        String externalStatus
) {
}
