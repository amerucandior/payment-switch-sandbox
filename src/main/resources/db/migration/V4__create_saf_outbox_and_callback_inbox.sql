-- V4: Transactional SAF outbox queue and signed callback replay-defense inbox

CREATE TABLE saf_outbox_messages (
    id UUID PRIMARY KEY,
    transfer_id UUID NOT NULL UNIQUE REFERENCES payment_transfers(id) ON DELETE RESTRICT,
    status VARCHAR(24) NOT NULL CHECK (
        status IN ('PENDING', 'IN_PROGRESS', 'DELIVERED', 'RETRY_SCHEDULED', 'FAILED_PERMANENT', 'DEAD_LETTERED')
    ),
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    max_attempts INTEGER NOT NULL DEFAULT 5 CHECK (max_attempts > 0),
    replay_count INTEGER NOT NULL DEFAULT 0 CHECK (replay_count >= 0),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    lease_until TIMESTAMPTZ NULL,
    last_error_code VARCHAR(64) NULL,
    last_operator_reason VARCHAR(255) NULL,
    payload_json TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_saf_outbox_due
    ON saf_outbox_messages (next_attempt_at ASC)
    WHERE status IN ('PENDING', 'RETRY_SCHEDULED');

CREATE INDEX idx_saf_outbox_stale_lease
    ON saf_outbox_messages (lease_until ASC)
    WHERE status = 'IN_PROGRESS';

CREATE INDEX idx_saf_outbox_dlq
    ON saf_outbox_messages (created_at DESC)
    WHERE status = 'DEAD_LETTERED';

CREATE TABLE callback_receipts (
    id UUID PRIMARY KEY,
    transfer_id UUID NOT NULL REFERENCES payment_transfers(id) ON DELETE RESTRICT,
    provider_event_id VARCHAR(128) NOT NULL UNIQUE,
    nonce VARCHAR(128) NOT NULL UNIQUE,
    callback_timestamp_epoch BIGINT NOT NULL,
    payload_sha256 CHAR(64) NOT NULL,
    cert_identity VARCHAR(255) NOT NULL,
    outcome VARCHAR(16) NOT NULL CHECK (outcome IN ('SETTLED', 'DECLINED')),
    received_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_callback_receipts_transfer_id ON callback_receipts (transfer_id);
