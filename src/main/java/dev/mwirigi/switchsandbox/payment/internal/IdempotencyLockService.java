package dev.mwirigi.switchsandbox.payment.internal;

import com.github.f4b6a3.uuid.UuidCreator;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Manages short REQUIRES_NEW idempotency locks so concurrent in-flight duplicates immediately
 * receive 409 IDEMPOTENCY_IN_FLIGHT without holding blocking DB locks across business retries (BR-05).
 */
@Service
class IdempotencyLockService {

    sealed interface AcquireOutcome permits Acquired, CompletedReplay, InFlightConflict, PayloadHashMismatch {
    }

    record Acquired(UUID recordId) implements AcquireOutcome {
    }

    record CompletedReplay(int responseStatus, String responseBody, UUID transferId) implements AcquireOutcome {
    }

    record InFlightConflict() implements AcquireOutcome {
    }

    record PayloadHashMismatch() implements AcquireOutcome {
    }

    private record ExistingRow(
            UUID id,
            String requestHashSha256,
            String status,
            Integer responseStatus,
            String responseBody,
            UUID transferId
    ) {
    }

    private final JdbcClient jdbc;

    IdempotencyLockService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public AcquireOutcome tryAcquire(UUID merchantId, String endpoint, String idempotencyKey, String payloadHash) {
        UUID recordId = UuidCreator.getTimeOrderedEpoch();
        int inserted = jdbc.sql("""
                INSERT INTO idempotency_records (
                    id, merchant_id, endpoint, idempotency_key, request_hash_sha256, status
                ) VALUES (
                    :id, :merchantId, :endpoint, :key, :hash, 'IN_PROGRESS'
                )
                ON CONFLICT (merchant_id, endpoint, idempotency_key) DO NOTHING
                """)
                .param("id", recordId)
                .param("merchantId", merchantId)
                .param("endpoint", endpoint)
                .param("key", idempotencyKey)
                .param("hash", payloadHash)
                .update();

        if (inserted == 1) {
            return new Acquired(recordId);
        }

        ExistingRow existing = jdbc.sql("""
                SELECT id, request_hash_sha256, status, response_status, response_body, transfer_id
                FROM idempotency_records
                WHERE merchant_id = :merchantId
                  AND endpoint = :endpoint
                  AND idempotency_key = :key
                """)
                .param("merchantId", merchantId)
                .param("endpoint", endpoint)
                .param("key", idempotencyKey)
                .query((rs, rowNum) -> new ExistingRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("request_hash_sha256"),
                        rs.getString("status"),
                        (Integer) rs.getObject("response_status"),
                        rs.getString("response_body"),
                        rs.getObject("transfer_id", UUID.class)
                ))
                .single();

        if (!existing.requestHashSha256().equals(payloadHash)) {
            return new PayloadHashMismatch();
        }
        if ("IN_PROGRESS".equals(existing.status())) {
            return new InFlightConflict();
        }
        return new CompletedReplay(
                existing.responseStatus() != null ? existing.responseStatus() : 202,
                existing.responseBody(),
                existing.transferId()
        );
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void completeWithinCurrentTransaction(
            UUID recordId,
            UUID transferId,
            int responseStatus,
            String responseBody
    ) {
        jdbc.sql("""
                UPDATE idempotency_records
                SET status = 'COMPLETED',
                    transfer_id = :transferId,
                    response_status = :responseStatus,
                    response_body = :responseBody,
                    updated_at = NOW()
                WHERE id = :id
                """)
                .param("id", recordId)
                .param("transferId", transferId)
                .param("responseStatus", responseStatus)
                .param("responseBody", responseBody)
                .update();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void releaseOnFailure(UUID recordId) {
        jdbc.sql("DELETE FROM idempotency_records WHERE id = :id AND status = 'IN_PROGRESS'")
                .param("id", recordId)
                .update();
    }
}
