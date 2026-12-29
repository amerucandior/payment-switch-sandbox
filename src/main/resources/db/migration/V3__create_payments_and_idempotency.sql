-- V3: Payment transfers and merchant-scoped SHA-256 payload-bound idempotency records

CREATE TABLE payment_transfers (
    id UUID PRIMARY KEY,
    merchant_id UUID NOT NULL REFERENCES merchants(id) ON DELETE RESTRICT,
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    currency CHAR(3) NOT NULL CHECK (currency IN ('KES', 'USD', 'EUR')),
    status VARCHAR(24) NOT NULL CHECK (
        status IN ('ACCEPTED', 'FORWARDED', 'SETTLED', 'DECLINED', 'REVERSED', 'SUSPENSE_HOLD')
    ),
    beneficiary_code VARCHAR(32) NOT NULL,
    beneficiary_account_masked VARCHAR(34) NOT NULL,
    reference VARCHAR(64) NOT NULL,
    acquirer_reference VARCHAR(128) NULL,
    failure_reason VARCHAR(255) NULL,
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_payment_transfers_merchant_created
    ON payment_transfers (merchant_id, created_at DESC);

CREATE INDEX idx_payment_transfers_created_status
    ON payment_transfers (created_at, status);

ALTER TABLE journal_entries
    ADD CONSTRAINT fk_journal_entries_transfer_id
    FOREIGN KEY (transfer_id) REFERENCES payment_transfers(id) ON DELETE RESTRICT;

CREATE TABLE idempotency_records (
    id UUID PRIMARY KEY,
    merchant_id UUID NOT NULL REFERENCES merchants(id) ON DELETE RESTRICT,
    endpoint VARCHAR(64) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash_sha256 CHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('IN_PROGRESS', 'COMPLETED')),
    response_status INTEGER NULL,
    response_body TEXT NULL,
    transfer_id UUID NULL REFERENCES payment_transfers(id) ON DELETE RESTRICT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_idempotency_merchant_endpoint_key UNIQUE (merchant_id, endpoint, idempotency_key)
);
