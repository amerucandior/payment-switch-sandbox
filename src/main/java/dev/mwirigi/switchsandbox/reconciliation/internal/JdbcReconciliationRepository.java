package dev.mwirigi.switchsandbox.reconciliation.internal;

import com.github.f4b6a3.uuid.UuidCreator;
import dev.mwirigi.switchsandbox.reconciliation.ClearingBatchStatus;
import dev.mwirigi.switchsandbox.reconciliation.ClearingBatchView;
import dev.mwirigi.switchsandbox.reconciliation.DiscrepancyClassifier;
import dev.mwirigi.switchsandbox.reconciliation.DiscrepancyType;
import dev.mwirigi.switchsandbox.reconciliation.ParsedClearingRow;
import dev.mwirigi.switchsandbox.reconciliation.ReconciliationDiscrepancyView;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcReconciliationRepository {

    private record BatchHeader(
            UUID id,
            LocalDate settlementDate,
            String fileName,
            String fileSha256,
            ClearingBatchStatus status,
            int totalRecords,
            int matchedCount,
            int discrepancyCount,
            Instant createdAt
    ) {
    }

    private final JdbcClient jdbc;

    JdbcReconciliationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<ClearingBatchView> findByFileSha256(String fileSha256, boolean markAsDuplicate) {
        return jdbc.sql("""
                SELECT id, settlement_date, file_name, file_sha256, status,
                       total_records, matched_count, discrepancy_count, created_at
                FROM clearing_batches
                WHERE file_sha256 = :sha256
                """)
                .param("sha256", fileSha256)
                .query(this::mapBatchHeader)
                .optional()
                .map(header -> hydrateView(header, markAsDuplicate));
    }

    Optional<ClearingBatchView> findById(UUID batchId) {
        return jdbc.sql("""
                SELECT id, settlement_date, file_name, file_sha256, status,
                       total_records, matched_count, discrepancy_count, created_at
                FROM clearing_batches
                WHERE id = :id
                """)
                .param("id", batchId)
                .query(this::mapBatchHeader)
                .optional()
                .map(header -> hydrateView(header, false));
    }

    ClearingBatchView persistCompletedBatch(
            LocalDate settlementDate,
            String fileName,
            String fileSha256,
            List<ParsedClearingRow> rows,
            DiscrepancyClassifier.ClassificationResult classification,
            Instant now
    ) {
        UUID batchId = UuidCreator.getTimeOrderedEpoch();
        ClearingBatchStatus finalStatus = classification.discrepancies().isEmpty()
                ? ClearingBatchStatus.RECONCILED_CLEAN
                : ClearingBatchStatus.RECONCILED_WITH_DISCREPANCIES;

        jdbc.sql("""
                INSERT INTO clearing_batches (
                    id, settlement_date, file_name, file_sha256, status,
                    total_records, matched_count, discrepancy_count, created_at, completed_at
                ) VALUES (
                    :id, :settlementDate, :fileName, :sha256, :status,
                    :totalRecords, :matchedCount, :discrepancyCount, :now, :now
                )
                """)
                .param("id", batchId)
                .param("settlementDate", Date.valueOf(settlementDate))
                .param("fileName", fileName)
                .param("sha256", fileSha256)
                .param("status", finalStatus.name())
                .param("totalRecords", rows.size())
                .param("matchedCount", classification.matchedCount())
                .param("discrepancyCount", classification.discrepancies().size())
                .param("now", Timestamp.from(now))
                .update();

        for (ParsedClearingRow row : rows) {
            jdbc.sql("""
                    INSERT INTO clearing_records (
                        id, batch_id, row_number, transfer_id, acquirer_reference,
                        amount_minor, currency, external_status, created_at
                    ) VALUES (
                        :id, :batchId, :rowNumber, :transferId, :acquirerRef,
                        :amountMinor, :currency, :externalStatus, :now
                    )
                    """)
                    .param("id", UuidCreator.getTimeOrderedEpoch())
                    .param("batchId", batchId)
                    .param("rowNumber", row.rowNumber())
                    .param("transferId", row.transferId())
                    .param("acquirerRef", row.acquirerReference())
                    .param("amountMinor", row.amountMinor())
                    .param("currency", row.currency())
                    .param("externalStatus", row.externalStatus())
                    .param("now", Timestamp.from(now))
                    .update();
        }

        for (DiscrepancyClassifier.ClassifiedDiscrepancy d : classification.discrepancies()) {
            jdbc.sql("""
                    INSERT INTO reconciliation_discrepancies (
                        id, batch_id, transfer_id, acquirer_reference, discrepancy_type,
                        expected_amount_minor, actual_amount_minor,
                        expected_currency, actual_currency, detail, created_at
                    ) VALUES (
                        :id, :batchId, :transferId, :acquirerRef, :type,
                        :expectedAmount, :actualAmount,
                        :expectedCurrency, :actualCurrency, :detail, :now
                    )
                    """)
                    .param("id", UuidCreator.getTimeOrderedEpoch())
                    .param("batchId", batchId)
                    .param("transferId", d.transferId())
                    .param("acquirerRef", d.acquirerReference())
                    .param("type", d.type().name())
                    .param("expectedAmount", d.expectedAmountMinor())
                    .param("actualAmount", d.actualAmountMinor())
                    .param("expectedCurrency", d.expectedCurrency())
                    .param("actualCurrency", d.actualCurrency())
                    .param("detail", d.detail())
                    .param("now", Timestamp.from(now))
                    .update();
        }

        return findById(batchId).orElseThrow();
    }

    private BatchHeader mapBatchHeader(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new BatchHeader(
                rs.getObject("id", UUID.class),
                rs.getDate("settlement_date").toLocalDate(),
                rs.getString("file_name"),
                rs.getString("file_sha256"),
                ClearingBatchStatus.valueOf(rs.getString("status")),
                rs.getInt("total_records"),
                rs.getInt("matched_count"),
                rs.getInt("discrepancy_count"),
                rs.getTimestamp("created_at").toInstant()
        );
    }

    private ClearingBatchView hydrateView(BatchHeader header, boolean duplicateBatch) {
        List<ReconciliationDiscrepancyView> discrepancies = jdbc.sql("""
                SELECT id, transfer_id, acquirer_reference, discrepancy_type,
                       expected_amount_minor, actual_amount_minor,
                       expected_currency, actual_currency, detail
                FROM reconciliation_discrepancies
                WHERE batch_id = :batchId
                ORDER BY created_at ASC
                """)
                .param("batchId", header.id())
                .query((rs, rowNum) -> new ReconciliationDiscrepancyView(
                        rs.getObject("id", UUID.class),
                        rs.getObject("transfer_id", UUID.class),
                        rs.getString("acquirer_reference"),
                        DiscrepancyType.valueOf(rs.getString("discrepancy_type")),
                        (Long) rs.getObject("expected_amount_minor"),
                        (Long) rs.getObject("actual_amount_minor"),
                        trimOrNull(rs.getString("expected_currency")),
                        trimOrNull(rs.getString("actual_currency")),
                        rs.getString("detail")
                ))
                .list();

        return new ClearingBatchView(
                header.id(),
                header.settlementDate(),
                header.fileName(),
                header.fileSha256(),
                header.status(),
                header.totalRecords(),
                header.matchedCount(),
                header.discrepancyCount(),
                duplicateBatch,
                discrepancies,
                header.createdAt()
        );
    }

    private static String trimOrNull(String val) {
        return val == null ? null : val.trim();
    }
}
