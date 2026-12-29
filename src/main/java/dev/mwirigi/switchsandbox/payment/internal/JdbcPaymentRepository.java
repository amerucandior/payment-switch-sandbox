package dev.mwirigi.switchsandbox.payment.internal;

import dev.mwirigi.switchsandbox.payment.PaymentTransfer;
import dev.mwirigi.switchsandbox.payment.PaymentTransferStatus;
import dev.mwirigi.switchsandbox.shared.CurrencyCode;
import dev.mwirigi.switchsandbox.shared.DomainException;
import dev.mwirigi.switchsandbox.shared.ReasonCode;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcPaymentRepository {

    private static final RowMapper<PaymentTransfer> ROW_MAPPER = (rs, rowNum) -> new PaymentTransfer(
            rs.getObject("id", UUID.class),
            rs.getObject("merchant_id", UUID.class),
            rs.getLong("amount_minor"),
            CurrencyCode.valueOf(rs.getString("currency").trim()),
            PaymentTransferStatus.valueOf(rs.getString("status")),
            rs.getString("beneficiary_code"),
            rs.getString("beneficiary_account_masked"),
            rs.getString("reference"),
            rs.getString("acquirer_reference"),
            rs.getString("failure_reason"),
            rs.getLong("version"),
            rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("updated_at").toInstant()
    );

    private final JdbcClient jdbc;

    JdbcPaymentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    PaymentTransfer insert(PaymentTransfer transfer) {
        return jdbc.sql("""
                INSERT INTO payment_transfers (
                    id, merchant_id, amount_minor, currency, status,
                    beneficiary_code, beneficiary_account_masked, reference,
                    acquirer_reference, failure_reason, version, created_at, updated_at
                ) VALUES (
                    :id, :merchantId, :amountMinor, :currency, :status,
                    :beneficiaryCode, :beneficiaryAccountMasked, :reference,
                    :acquirerReference, :failureReason, :version, :createdAt, :updatedAt
                )
                RETURNING id, merchant_id, amount_minor, currency, status,
                          beneficiary_code, beneficiary_account_masked, reference,
                          acquirer_reference, failure_reason, version, created_at, updated_at
                """)
                .param("id", transfer.id())
                .param("merchantId", transfer.merchantId())
                .param("amountMinor", transfer.amountMinor())
                .param("currency", transfer.currency().name())
                .param("status", transfer.status().name())
                .param("beneficiaryCode", transfer.beneficiaryCode())
                .param("beneficiaryAccountMasked", transfer.beneficiaryAccountMasked())
                .param("reference", transfer.reference())
                .param("acquirerReference", transfer.acquirerReference())
                .param("failureReason", transfer.failureReason())
                .param("version", transfer.version())
                .param("createdAt", Timestamp.from(transfer.createdAt()))
                .param("updatedAt", Timestamp.from(transfer.updatedAt()))
                .query(ROW_MAPPER)
                .single();
    }

    Optional<PaymentTransfer> findByMerchantAndId(UUID merchantId, UUID transferId) {
        return jdbc.sql("""
                SELECT id, merchant_id, amount_minor, currency, status,
                       beneficiary_code, beneficiary_account_masked, reference,
                       acquirer_reference, failure_reason, version, created_at, updated_at
                FROM payment_transfers
                WHERE merchant_id = :merchantId AND id = :id
                """)
                .param("merchantId", merchantId)
                .param("id", transferId)
                .query(ROW_MAPPER)
                .optional();
    }

    Optional<PaymentTransfer> findById(UUID transferId) {
        return jdbc.sql("""
                SELECT id, merchant_id, amount_minor, currency, status,
                       beneficiary_code, beneficiary_account_masked, reference,
                       acquirer_reference, failure_reason, version, created_at, updated_at
                FROM payment_transfers
                WHERE id = :id
                """)
                .param("id", transferId)
                .query(ROW_MAPPER)
                .optional();
    }

    Optional<PaymentTransfer> findByIdForUpdate(UUID transferId) {
        return jdbc.sql("""
                SELECT id, merchant_id, amount_minor, currency, status,
                       beneficiary_code, beneficiary_account_masked, reference,
                       acquirer_reference, failure_reason, version, created_at, updated_at
                FROM payment_transfers
                WHERE id = :id
                FOR UPDATE
                """)
                .param("id", transferId)
                .query(ROW_MAPPER)
                .optional();
    }

    PaymentTransfer updateStatusWithCas(
            UUID transferId,
            long expectedVersion,
            PaymentTransferStatus newStatus,
            String acquirerReference,
            String failureReason,
            Instant updatedAt
    ) {
        Optional<PaymentTransfer> updated = jdbc.sql("""
                UPDATE payment_transfers
                SET status = :status,
                    acquirer_reference = COALESCE(:acquirerReference, acquirer_reference),
                    failure_reason = COALESCE(:failureReason, failure_reason),
                    version = version + 1,
                    updated_at = :updatedAt
                WHERE id = :id AND version = :expectedVersion
                RETURNING id, merchant_id, amount_minor, currency, status,
                          beneficiary_code, beneficiary_account_masked, reference,
                          acquirer_reference, failure_reason, version, created_at, updated_at
                """)
                .param("id", transferId)
                .param("expectedVersion", expectedVersion)
                .param("status", newStatus.name())
                .param("acquirerReference", acquirerReference)
                .param("failureReason", failureReason)
                .param("updatedAt", Timestamp.from(updatedAt))
                .query(ROW_MAPPER)
                .optional();

        return updated.orElseThrow(() -> DomainException.conflict(
                ReasonCode.OPTIMISTIC_LOCK_CONFLICT,
                "Concurrent modification detected on transfer " + transferId + "."
        ));
    }

    List<PaymentTransfer> findBySettlementDate(LocalDate settlementDate) {
        Instant startOfDay = settlementDate.atStartOfDay().toInstant(ZoneOffset.UTC);
        Instant nextDay = settlementDate.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        return jdbc.sql("""
                SELECT id, merchant_id, amount_minor, currency, status,
                       beneficiary_code, beneficiary_account_masked, reference,
                       acquirer_reference, failure_reason, version, created_at, updated_at
                FROM payment_transfers
                WHERE created_at >= :startOfDay AND created_at < :nextDay
                ORDER BY created_at ASC
                """)
                .param("startOfDay", Timestamp.from(startOfDay))
                .param("nextDay", Timestamp.from(nextDay))
                .query(ROW_MAPPER)
                .list();
    }
}
