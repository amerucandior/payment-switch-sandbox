package dev.mwirigi.switchsandbox.reconciliation;

import java.util.UUID;

public record ReconciliationDiscrepancyView(
        UUID discrepancyId,
        UUID transferId,
        String acquirerReference,
        DiscrepancyType type,
        Long expectedAmountMinor,
        Long actualAmountMinor,
        String expectedCurrency,
        String actualCurrency,
        String detail
) {
}
