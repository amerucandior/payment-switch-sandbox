package dev.mwirigi.switchsandbox.saf.internal;

import com.github.f4b6a3.uuid.UuidCreator;
import dev.mwirigi.switchsandbox.payment.PaymentOutboxPort;
import dev.mwirigi.switchsandbox.saf.SafOutboxStatus;
import dev.mwirigi.switchsandbox.shared.SwitchProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Persists the initial PENDING SAF outbox message inside the Payment Intake transaction (BR-06).
 */
@Component
class JdbcSafOutboxEnqueueAdapter implements PaymentOutboxPort {

    private final JdbcClient jdbc;
    private final SwitchProperties properties;

    JdbcSafOutboxEnqueueAdapter(JdbcClient jdbc, SwitchProperties properties) {
        this.jdbc = jdbc;
        this.properties = properties;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueueWithinCurrentTransaction(UUID transferId, String payloadJson) {
        jdbc.sql("""
                INSERT INTO saf_outbox_messages (
                    id, transfer_id, status, attempt_count, max_attempts, replay_count, next_attempt_at, payload_json
                ) VALUES (
                    :id, :transferId, :status, 0, :maxAttempts, 0, NOW(), :payloadJson
                )
                """)
                .param("id", UuidCreator.getTimeOrderedEpoch())
                .param("transferId", transferId)
                .param("status", SafOutboxStatus.PENDING.name())
                .param("maxAttempts", properties.saf().maxAttempts())
                .param("payloadJson", payloadJson)
                .update();
    }
}
