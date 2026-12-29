-- V2: Append-only integer minor-unit double-entry ledger

CREATE TABLE ledger_accounts (
    id UUID PRIMARY KEY,
    merchant_id UUID NULL REFERENCES merchants(id) ON DELETE RESTRICT,
    account_type VARCHAR(32) NOT NULL CHECK (
        account_type IN (
            'MERCHANT_OPERATING',
            'CLEARING_SUSPENSE',
            'SETTLEMENT_CONTROL',
            'SYSTEM_FUNDING_CONTRA'
        )
    ),
    currency CHAR(3) NOT NULL CHECK (currency IN ('KES', 'USD', 'EUR')),
    available_balance_minor BIGINT NOT NULL DEFAULT 0,
    allow_negative BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_ledger_balance_non_negative CHECK (
        allow_negative OR available_balance_minor >= 0
    ),
    CONSTRAINT chk_ledger_merchant_account_scope CHECK (
        (account_type = 'MERCHANT_OPERATING' AND merchant_id IS NOT NULL)
        OR (account_type <> 'MERCHANT_OPERATING' AND merchant_id IS NULL)
    )
);

CREATE UNIQUE INDEX uq_ledger_merchant_operating_currency
    ON ledger_accounts (merchant_id, currency)
    WHERE account_type = 'MERCHANT_OPERATING';

CREATE UNIQUE INDEX uq_ledger_system_account_type_currency
    ON ledger_accounts (account_type, currency)
    WHERE merchant_id IS NULL;

CREATE TABLE journal_entries (
    id UUID PRIMARY KEY,
    transfer_id UUID NULL,
    entry_type VARCHAR(24) NOT NULL CHECK (
        entry_type IN ('FUNDING', 'RESERVE', 'SETTLEMENT', 'REVERSAL')
    ),
    currency CHAR(3) NOT NULL CHECK (currency IN ('KES', 'USD', 'EUR')),
    description VARCHAR(255) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_journal_entries_transfer_id ON journal_entries (transfer_id)
    WHERE transfer_id IS NOT NULL;

CREATE TABLE ledger_postings (
    id UUID PRIMARY KEY,
    journal_entry_id UUID NOT NULL REFERENCES journal_entries(id) ON DELETE RESTRICT,
    ledger_account_id UUID NOT NULL REFERENCES ledger_accounts(id) ON DELETE RESTRICT,
    direction VARCHAR(8) NOT NULL CHECK (direction IN ('DEBIT', 'CREDIT')),
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_ledger_postings_journal_id ON ledger_postings (journal_entry_id);
CREATE INDEX idx_ledger_postings_account_id ON ledger_postings (ledger_account_id, created_at DESC);
