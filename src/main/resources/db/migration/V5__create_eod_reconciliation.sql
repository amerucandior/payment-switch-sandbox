-- V5: End-of-Day clearing reconciliation batches, records, and classified discrepancies

CREATE TABLE clearing_batches (
    id UUID PRIMARY KEY,
    settlement_date DATE NOT NULL,
    file_name VARCHAR(128) NOT NULL,
    file_sha256 CHAR(64) NOT NULL UNIQUE,
    status VARCHAR(32) NOT NULL CHECK (
        status IN ('INGESTED', 'PROCESSING', 'RECONCILED_CLEAN', 'RECONCILED_WITH_DISCREPANCIES', 'FAILED')
    ),
    total_records INTEGER NOT NULL DEFAULT 0 CHECK (total_records >= 0),
    matched_count INTEGER NOT NULL DEFAULT 0 CHECK (matched_count >= 0),
    discrepancy_count INTEGER NOT NULL DEFAULT 0 CHECK (discrepancy_count >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    completed_at TIMESTAMPTZ NULL
);

CREATE INDEX idx_clearing_batches_settlement_date
    ON clearing_batches (settlement_date DESC);

CREATE TABLE clearing_records (
    id UUID PRIMARY KEY,
    batch_id UUID NOT NULL REFERENCES clearing_batches(id) ON DELETE RESTRICT,
    row_number INTEGER NOT NULL CHECK (row_number > 0),
    transfer_id UUID NULL,
    acquirer_reference VARCHAR(128) NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    currency CHAR(3) NOT NULL,
    external_status VARCHAR(32) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_clearing_records_batch_id ON clearing_records (batch_id);

CREATE TABLE reconciliation_discrepancies (
    id UUID PRIMARY KEY,
    batch_id UUID NOT NULL REFERENCES clearing_batches(id) ON DELETE RESTRICT,
    transfer_id UUID NULL REFERENCES payment_transfers(id) ON DELETE RESTRICT,
    acquirer_reference VARCHAR(128) NULL,
    discrepancy_type VARCHAR(32) NOT NULL CHECK (
        discrepancy_type IN (
            'MISSING_DOWNSTREAM',
            'ORPHAN_DOWNSTREAM',
            'AMOUNT_MISMATCH',
            'CURRENCY_MISMATCH',
            'STATUS_MISMATCH'
        )
    ),
    expected_amount_minor BIGINT NULL,
    actual_amount_minor BIGINT NULL,
    expected_currency CHAR(3) NULL,
    actual_currency CHAR(3) NULL,
    detail VARCHAR(512) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_recon_discrepancies_batch_id ON reconciliation_discrepancies (batch_id);
