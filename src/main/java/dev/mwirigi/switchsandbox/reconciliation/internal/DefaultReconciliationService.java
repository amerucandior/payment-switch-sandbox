package dev.mwirigi.switchsandbox.reconciliation.internal;

import dev.mwirigi.switchsandbox.payment.PaymentTransfer;
import dev.mwirigi.switchsandbox.payment.PaymentTransitionService;
import dev.mwirigi.switchsandbox.reconciliation.ClearingBatchView;
import dev.mwirigi.switchsandbox.reconciliation.DiscrepancyClassifier;
import dev.mwirigi.switchsandbox.reconciliation.ParsedClearingRow;
import dev.mwirigi.switchsandbox.reconciliation.ReconciliationService;
import dev.mwirigi.switchsandbox.shared.AuthenticatedPrincipal;
import dev.mwirigi.switchsandbox.shared.DomainException;
import dev.mwirigi.switchsandbox.shared.ReasonCode;
import dev.mwirigi.switchsandbox.shared.Sha256Util;
import dev.mwirigi.switchsandbox.shared.SwitchMetrics;
import dev.mwirigi.switchsandbox.shared.SwitchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
class DefaultReconciliationService implements ReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(DefaultReconciliationService.class);

    private final SftpDropDirectoryAdapter dropDirectoryAdapter;
    private final JdbcReconciliationRepository repository;
    private final PaymentTransitionService paymentTransitionService;
    private final SwitchProperties properties;
    private final SwitchMetrics metrics;
    private final Clock clock;

    DefaultReconciliationService(
            SftpDropDirectoryAdapter dropDirectoryAdapter,
            JdbcReconciliationRepository repository,
            PaymentTransitionService paymentTransitionService,
            SwitchProperties properties,
            SwitchMetrics metrics,
            Clock clock
    ) {
        this.dropDirectoryAdapter = dropDirectoryAdapter;
        this.repository = repository;
        this.paymentTransitionService = paymentTransitionService;
        this.properties = properties;
        this.metrics = metrics;
        this.clock = clock;
    }

    @Override
    @Transactional
    public ClearingBatchView reconcileFromDropDirectory(
            AuthenticatedPrincipal principal,
            String fileName,
            LocalDate settlementDate
    ) {
        principal.requireOperator();
        byte[] rawCsv = dropDirectoryAdapter.readConfinedFile(fileName);
        return executeReconciliation(fileName.trim(), rawCsv, settlementDate);
    }

    @Override
    @Transactional
    public ClearingBatchView reconcileUploadedCsv(
            AuthenticatedPrincipal principal,
            String fileName,
            byte[] rawCsvBytes,
            LocalDate settlementDate
    ) {
        principal.requireOperator();
        String safeName = (fileName == null || fileName.isBlank()) ? "uploaded-clearing.csv" : fileName.trim();
        if (safeName.length() > 128) {
            safeName = safeName.substring(0, 128);
        }
        return executeReconciliation(safeName, rawCsvBytes, settlementDate);
    }

    @Override
    @Transactional(readOnly = true)
    public ClearingBatchView getBatch(AuthenticatedPrincipal principal, UUID batchId) {
        principal.requireOperator();
        return repository.findById(batchId)
                .orElseThrow(() -> DomainException.notFound(
                        ReasonCode.CLEARING_BATCH_NOT_FOUND,
                        "Clearing batch " + batchId + " was not found."
                ));
    }

    private ClearingBatchView executeReconciliation(String fileName, byte[] rawBytes, LocalDate settlementDate) {
        String fileSha256 = Sha256Util.sha256Hex(rawBytes);
        Optional<ClearingBatchView> existing = repository.findByFileSha256(fileSha256, true);
        if (existing.isPresent()) {
            return existing.get();
        }

        List<ParsedClearingRow> rows = ClearingCsvParser.parse(rawBytes, properties.reconciliation().maxFileBytes());
        List<PaymentTransfer> internalTransfers = paymentTransitionService.findTransfersForSettlementDate(settlementDate);
        DiscrepancyClassifier.ClassificationResult result = DiscrepancyClassifier.classify(internalTransfers, rows);

        ClearingBatchView saved = repository.persistCompletedBatch(
                settlementDate, fileName, fileSha256, rows, result, clock.instant()
        );
        log.info("domain_event=clearing_batch.reconciled batchId={} status={} matched={} discrepancies={}",
                saved.batchId(), saved.status(), saved.matchedCount(), saved.discrepancyCount());
        if (saved.discrepancyCount() > 0) {
            saved.discrepancies().forEach(d -> metrics.recordReconDiscrepancy(d.type().name()));
            log.warn("domain_event=reconciliation_discrepancy.raised batchId={} count={}",
                    saved.batchId(), saved.discrepancyCount());
        }
        return saved;
    }
}
