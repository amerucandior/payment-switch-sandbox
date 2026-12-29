package dev.mwirigi.switchsandbox.saf.internal;

import dev.mwirigi.switchsandbox.saf.SafDlqItemView;
import dev.mwirigi.switchsandbox.saf.SafOutboxStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcSafOutboxRepository {

    record ClaimedSafMessage(
            UUID id,
            UUID transferId,
            SafOutboxStatus status,
            int attemptCount,
            int maxAttempts,
            int replayCount,
            String payloadJson
    ) {
    }

    private static final RowMapper<SafDlqItemView> VIEW_MAPPER = (rs, rowNum) -> new SafDlqItemView(
            rs.getObject("id", UUID.class),
            rs.getObject("transfer_id", UUID.class),
            SafOutboxStatus.valueOf(rs.getString("status")),
            rs.getInt("attempt_count"),
            rs.getInt("max_attempts"),
            rs.getInt("replay_count"),
            rs.getString("last_error_code"),
            rs.getString("last_operator_reason"),
            rs.getTimestamp("next_attempt_at") != null ? rs.getTimestamp("next_attempt_at").toInstant() : null,
            rs.getTimestamp("created_at").toInstant()
    );

    private final JdbcClient jdbc;

    JdbcSafOutboxRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Short claim transaction using PostgreSQL FOR UPDATE SKIP LOCKED + lease recovery (ADR-002).
     * Commits before any outbound HTTP call starts.
     */
    @Transactional
    public List<ClaimedSafMessage> claimDueBatch(int batchSize, int leaseSeconds, Instant now) {
        List<ClaimedSafMessage> due = jdbc.sql("""
                SELECT id, transfer_id, status, attempt_count, max_attempts, replay_count, payload_json
                FROM saf_outbox_messages
                WHERE (status IN ('PENDING', 'RETRY_SCHEDULED') AND next_attempt_at <= :now)
                   OR (status = 'IN_PROGRESS' AND lease_until < :now)
                ORDER BY next_attempt_at ASC
                LIMIT :batchSize
                FOR UPDATE SKIP LOCKED
                """)
                .param("now", Timestamp.from(now))
                .param("batchSize", batchSize)
                .query((rs, rowNum) -> new ClaimedSafMessage(
                        rs.getObject("id", UUID.class),
                        rs.getObject("transfer_id", UUID.class),
                        SafOutboxStatus.valueOf(rs.getString("status")),
                        rs.getInt("attempt_count"),
                        rs.getInt("max_attempts"),
                        rs.getInt("replay_count"),
                        rs.getString("payload_json")
                ))
                .list();

        if (due.isEmpty()) {
            return List.of();
        }

        Instant leaseUntil = now.plusSeconds(leaseSeconds);
        List<UUID> ids = due.stream().map(ClaimedSafMessage::id).toList();
        jdbc.sql("""
                UPDATE saf_outbox_messages
                SET status = 'IN_PROGRESS',
                    lease_until = :leaseUntil,
                    updated_at = :now
                WHERE id IN (:ids)
                """)
                .param("leaseUntil", Timestamp.from(leaseUntil))
                .param("now", Timestamp.from(now))
                .param("ids", ids)
                .update();

        return due.stream()
                .map(m -> new ClaimedSafMessage(
                        m.id(), m.transferId(), SafOutboxStatus.IN_PROGRESS,
                        m.attemptCount(), m.maxAttempts(), m.replayCount(), m.payloadJson()))
                .toList();
    }

    void markDelivered(UUID id, int attemptCount, Instant now) {
        jdbc.sql("""
                UPDATE saf_outbox_messages
                SET status = 'DELIVERED',
                    attempt_count = :attemptCount,
                    lease_until = NULL,
                    last_error_code = NULL,
                    updated_at = :now
                WHERE id = :id
                """)
                .param("id", id)
                .param("attemptCount", attemptCount)
                .param("now", Timestamp.from(now))
                .update();
    }

    void markFailedPermanent(UUID id, int attemptCount, String errorCode, Instant now) {
        jdbc.sql("""
                UPDATE saf_outbox_messages
                SET status = 'FAILED_PERMANENT',
                    attempt_count = :attemptCount,
                    lease_until = NULL,
                    last_error_code = :errorCode,
                    updated_at = :now
                WHERE id = :id
                """)
                .param("id", id)
                .param("attemptCount", attemptCount)
                .param("errorCode", errorCode)
                .param("now", Timestamp.from(now))
                .update();
    }

    void scheduleRetry(UUID id, int attemptCount, Instant nextAttemptAt, String errorCode, Instant now) {
        jdbc.sql("""
                UPDATE saf_outbox_messages
                SET status = 'RETRY_SCHEDULED',
                    attempt_count = :attemptCount,
                    next_attempt_at = :nextAttemptAt,
                    lease_until = NULL,
                    last_error_code = :errorCode,
                    updated_at = :now
                WHERE id = :id
                """)
                .param("id", id)
                .param("attemptCount", attemptCount)
                .param("nextAttemptAt", Timestamp.from(nextAttemptAt))
                .param("errorCode", errorCode)
                .param("now", Timestamp.from(now))
                .update();
    }

    void markDeadLettered(UUID id, int attemptCount, String errorCode, Instant now) {
        jdbc.sql("""
                UPDATE saf_outbox_messages
                SET status = 'DEAD_LETTERED',
                    attempt_count = :attemptCount,
                    lease_until = NULL,
                    last_error_code = :errorCode,
                    updated_at = :now
                WHERE id = :id
                """)
                .param("id", id)
                .param("attemptCount", attemptCount)
                .param("errorCode", errorCode)
                .param("now", Timestamp.from(now))
                .update();
    }

    List<SafDlqItemView> listDeadLetter(int limit, int offset) {
        return jdbc.sql("""
                SELECT id, transfer_id, status, attempt_count, max_attempts, replay_count,
                       last_error_code, last_operator_reason, next_attempt_at, created_at
                FROM saf_outbox_messages
                WHERE status = 'DEAD_LETTERED'
                ORDER BY created_at DESC
                LIMIT :limit OFFSET :offset
                """)
                .param("limit", limit)
                .param("offset", offset)
                .query(VIEW_MAPPER)
                .list();
    }

    long countDeadLetter() {
        return jdbc.sql("SELECT COUNT(*) FROM saf_outbox_messages WHERE status = 'DEAD_LETTERED'")
                .query(Long.class)
                .single();
    }

    Optional<SafDlqItemView> findByIdForUpdate(UUID id) {
        return jdbc.sql("""
                SELECT id, transfer_id, status, attempt_count, max_attempts, replay_count,
                       last_error_code, last_operator_reason, next_attempt_at, created_at
                FROM saf_outbox_messages
                WHERE id = :id
                FOR UPDATE
                """)
                .param("id", id)
                .query(VIEW_MAPPER)
                .optional();
    }

    SafDlqItemView resetForOperatorReplay(UUID id, String operatorReason, Instant now) {
        return jdbc.sql("""
                UPDATE saf_outbox_messages
                SET status = 'PENDING',
                    attempt_count = 0,
                    replay_count = replay_count + 1,
                    next_attempt_at = :now,
                    lease_until = NULL,
                    last_operator_reason = :reason,
                    updated_at = :now
                WHERE id = :id
                RETURNING id, transfer_id, status, attempt_count, max_attempts, replay_count,
                          last_error_code, last_operator_reason, next_attempt_at, created_at
                """)
                .param("id", id)
                .param("reason", operatorReason)
                .param("now", Timestamp.from(now))
                .query(VIEW_MAPPER)
                .single();
    }
}
