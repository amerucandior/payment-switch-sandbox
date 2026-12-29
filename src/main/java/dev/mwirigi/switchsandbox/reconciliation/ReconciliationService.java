package dev.mwirigi.switchsandbox.reconciliation;

import dev.mwirigi.switchsandbox.shared.AuthenticatedPrincipal;

import java.time.LocalDate;
import java.util.UUID;

public interface ReconciliationService {

    ClearingBatchView reconcileFromDropDirectory(
            AuthenticatedPrincipal principal,
            String fileName,
            LocalDate settlementDate
    );

    ClearingBatchView reconcileUploadedCsv(
            AuthenticatedPrincipal principal,
            String fileName,
            byte[] rawCsvBytes,
            LocalDate settlementDate
    );

    ClearingBatchView getBatch(AuthenticatedPrincipal principal, UUID batchId);
}
