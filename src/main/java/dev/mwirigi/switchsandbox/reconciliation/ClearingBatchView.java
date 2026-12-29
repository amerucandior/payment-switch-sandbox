package dev.mwirigi.switchsandbox.reconciliation;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record ClearingBatchView(
        UUID batchId,
        LocalDate settlementDate,
        String fileName,
        String fileSha256,
        ClearingBatchStatus status,
        int totalRecords,
        int matchedCount,
        int discrepancyCount,
        boolean duplicateBatch,
        List<ReconciliationDiscrepancyView> discrepancies,
        Instant createdAt
) {
}
