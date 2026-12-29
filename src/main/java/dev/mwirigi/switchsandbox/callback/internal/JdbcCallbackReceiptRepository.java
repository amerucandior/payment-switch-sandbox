package dev.mwirigi.switchsandbox.callback.internal;

import com.github.f4b6a3.uuid.UuidCreator;
import dev.mwirigi.switchsandbox.callback.CallbackOutcome;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcCallbackReceiptRepository {

    record StoredReceipt(
            UUID id,
            UUID transferId,
            String providerEventId,
            String nonce,
            String payloadSha256,
            CallbackOutcome outcome
    ) {
    }

    private final JdbcClient jdbc;

    JdbcCallbackReceiptRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<StoredReceipt> findByProviderEventId(String providerEventId) {
        return jdbc.sql("""
                SELECT id, transfer_id, provider_event_id, nonce, payload_sha256, outcome
                FROM callback_receipts
                WHERE provider_event_id = :eventId
                """)
                .param("eventId", providerEventId)
                .query((rs, rowNum) -> new StoredReceipt(
                        rs.getObject("id", UUID.class),
                        rs.getObject("transfer_id", UUID.class),
                        rs.getString("provider_event_id"),
                        rs.getString("nonce"),
                        rs.getString("payload_sha256"),
                        CallbackOutcome.valueOf(rs.getString("outcome"))
                ))
                .optional();
    }

    int insertIgnoreConflict(
            UUID transferId,
            String providerEventId,
            String nonce,
            long callbackTimestampEpoch,
            String payloadSha256,
            String certIdentity,
            CallbackOutcome outcome
    ) {
        return jdbc.sql("""
                INSERT INTO callback_receipts (
                    id, transfer_id, provider_event_id, nonce,
                    callback_timestamp_epoch, payload_sha256, cert_identity, outcome
                ) VALUES (
                    :id, :transferId, :eventId, :nonce,
                    :ts, :payloadHash, :certIdentity, :outcome
                )
                ON CONFLICT DO NOTHING
                """)
                .param("id", UuidCreator.getTimeOrderedEpoch())
                .param("transferId", transferId)
                .param("eventId", providerEventId)
                .param("nonce", nonce)
                .param("ts", callbackTimestampEpoch)
                .param("payloadHash", payloadSha256)
                .param("certIdentity", certIdentity)
                .param("outcome", outcome.name())
                .update();
    }
}
