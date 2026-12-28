# Physical PostgreSQL Schema

Canonical Stage 6 physical data model (`erDiagram`), integrity constraints, indexing strategy, locking semantics, and Flyway migration plan for **Payment Switch Sandbox** (PostgreSQL 17, `JdbcClient`, Flyway-managed).

## 1. Physical Entity-Relationship Diagram

```mermaid
erDiagram
    merchants {
        uuid id PK
        varchar code UK
        varchar name
        varchar status
        timestamptz created_at
    }

    api_keys {
        uuid id PK
        uuid merchant_id FK
        varchar role
        varchar key_prefix
        char key_sha256 UK
        boolean active
        timestamptz created_at
    }

    ledger_accounts {
        uuid id PK
        uuid merchant_id FK
        varchar account_type
        char currency
        bigint available_balance_minor
        boolean allow_negative
        timestamptz created_at
        timestamptz updated_at
    }

    payment_transfers {
        uuid id PK
        uuid merchant_id FK
        bigint amount_minor
        char currency
        varchar status
        varchar beneficiary_code
        varchar beneficiary_account_masked
        varchar reference
        varchar acquirer_reference
        varchar failure_reason
        bigint version
        timestamptz created_at
        timestamptz updated_at
    }

    idempotency_records {
        uuid id PK
        uuid merchant_id FK
        varchar endpoint
        varchar idempotency_key
        char request_hash_sha256
        varchar status
        integer response_status
        text response_body
        uuid transfer_id FK
        timestamptz created_at
        timestamptz updated_at
    }

    journal_entries {
        uuid id PK
        uuid transfer_id FK
        varchar entry_type
        char currency
        varchar description
        timestamptz created_at
    }

    ledger_postings {
        uuid id PK
        uuid journal_entry_id FK
        uuid ledger_account_id FK
        varchar direction
        bigint amount_minor
        timestamptz created_at
    }

    saf_outbox_messages {
        uuid id PK
        uuid transfer_id FK
        varchar status
        integer attempt_count
        integer max_attempts
        integer replay_count
        timestamptz next_attempt_at
        timestamptz lease_until
        varchar last_error_code
        varchar last_operator_reason
        text payload_json
        timestamptz created_at
        timestamptz updated_at
    }

    callback_receipts {
        uuid id PK
        uuid transfer_id FK
        varchar provider_event_id UK
        varchar nonce UK
        bigint callback_timestamp_epoch
        char payload_sha256
        varchar cert_identity
        varchar outcome
        timestamptz received_at
    }

    clearing_batches {
        uuid id PK
        date settlement_date
        varchar file_name
        char file_sha256 UK
        varchar status
        integer total_records
        integer matched_count
        integer discrepancy_count
        timestamptz created_at
        timestamptz completed_at
    }

    clearing_records {
        uuid id PK
        uuid batch_id FK
        integer row_number
        uuid transfer_id
        varchar acquirer_reference
        bigint amount_minor
        char currency
        varchar external_status
        timestamptz created_at
    }

    reconciliation_discrepancies {
        uuid id PK
        uuid batch_id FK
        uuid transfer_id FK
        varchar acquirer_reference
        varchar discrepancy_type
        bigint expected_amount_minor
        bigint actual_amount_minor
        char expected_currency
        char actual_currency
        varchar detail
        timestamptz created_at
    }

    merchants ||--o{ api_keys : authenticates
    merchants ||--o{ ledger_accounts : owns
    merchants ||--o{ payment_transfers : initiates
    merchants ||--o{ idempotency_records : scopes
    payment_transfers ||--o| idempotency_records : created_by
    payment_transfers ||--o{ journal_entries : posts
    journal_entries ||--|{ ledger_postings : contains
    ledger_accounts ||--o{ ledger_postings : booked_to
    payment_transfers ||--|| saf_outbox_messages : enqueues
    payment_transfers ||--o{ callback_receipts : settled_by
    clearing_batches ||--|{ clearing_records : parses
    clearing_batches ||--o{ reconciliation_discrepancies : flags
    payment_transfers ||--o{ reconciliation_discrepancies : implicated_in
```

## 2. Core Integrity Constraints and Indexing

### 2.1 Financial and Domain Invariants

- **Strict integer minor units (`BR-01`)**: Every monetary column (`amount_minor`, `available_balance_minor`, `expected_amount_minor`, `actual_amount_minor`) uses `BIGINT`. Zero `FLOAT`, `DOUBLE`, or `REAL` columns exist.
  - `payment_transfers`: `CHECK (amount_minor > 0)` and `CHECK (currency IN ('KES', 'USD', 'EUR'))`.
  - `ledger_postings`: `CHECK (amount_minor > 0)` and `CHECK (direction IN ('DEBIT', 'CREDIT'))`.
  - `ledger_accounts`: `CHECK (currency IN ('KES', 'USD', 'EUR'))`, `CHECK (account_type IN ('MERCHANT_OPERATING', 'CLEARING_SUSPENSE', 'SETTLEMENT_CONTROL', 'SYSTEM_FUNDING_CONTRA'))`, and `CHECK (allow_negative OR available_balance_minor >= 0)`.
- **Append-only ledger protection (`BR-03`)**: All foreign keys into `journal_entries`, `ledger_postings`, `ledger_accounts`, `payment_transfers`, and `callback_receipts` specify `ON DELETE RESTRICT`. Application SQL never issues `UPDATE` or `DELETE` on `journal_entries` or `ledger_postings`.
- **Idempotency uniqueness (`BR-05`)**: `UNIQUE (merchant_id, endpoint, idempotency_key)` on `idempotency_records`.
- **SAF outbox uniqueness and polling index (`BR-06`, `BR-08`)**:
  - `UNIQUE (transfer_id)` on `saf_outbox_messages` (one SAF delivery record per transfer; operator replay resets the same row while incrementing `replay_count`).
  - Partial covering index for hot poller scans: `CREATE INDEX idx_saf_outbox_due ON saf_outbox_messages (next_attempt_at ASC) WHERE status IN ('PENDING', 'RETRY_SCHEDULED');`
  - Partial index for stale-lease recovery: `CREATE INDEX idx_saf_outbox_stale_lease ON saf_outbox_messages (lease_until ASC) WHERE status = 'IN_PROGRESS';`
  - Partial index for operator DLQ listing: `CREATE INDEX idx_saf_outbox_dlq ON saf_outbox_messages (created_at DESC) WHERE status = 'DEAD_LETTERED';`
- **Callback replay protection (`BR-10`, `BR-11`)**:
  - `UNIQUE (provider_event_id)` on `callback_receipts` (supports `ON CONFLICT (provider_event_id) DO NOTHING` idempotent deduplication).
  - `UNIQUE (nonce)` on `callback_receipts` (blocks replayed nonce even under a forged new event ID).
- **EOD clearing deduplication (`BR-13`)**:
  - `UNIQUE (file_sha256)` on `clearing_batches` (re-running an identical CSV returns the existing batch idempotently).
  - Index on `payment_transfers (created_at, status)` and `payment_transfers (merchant_id, created_at DESC)` for settlement-date reconciliation and merchant inquiries.

## 3. Locking and Isolation Rules

- **Default transaction isolation**: PostgreSQL `READ COMMITTED`.
- **Ledger balance reservation / reversal**: Always lock involved `ledger_accounts` rows with `SELECT id, currency, available_balance_minor, allow_negative FROM ledger_accounts WHERE id IN (:id1, :id2) ORDER BY id ASC FOR UPDATE`. Deterministic ascending UUID order eliminates AB-BA deadlocks while preventing overdrafts (`BR-04`).
- **SAF worker claim**: `SELECT ... FROM saf_outbox_messages WHERE (status IN ('PENDING', 'RETRY_SCHEDULED') AND next_attempt_at <= :now) OR (status = 'IN_PROGRESS' AND lease_until < :now) ORDER BY next_attempt_at ASC LIMIT :batchSize FOR UPDATE SKIP LOCKED`. Claim commits before any outbound HTTP call starts.
- **Transfer state transitions**: `SELECT ... FROM payment_transfers WHERE id = :id FOR UPDATE` + `WHERE id = :id AND version = :expectedVersion` incrementing `version = version + 1` on every update.

## 4. Expand/Contract-Ready Flyway Migration Plan

All schema evolution uses immutable forward Flyway SQL scripts under `src/main/resources/db/migration/` with companion rollback notes in `docs/data/migrations-rollback.md` (created in Build Phase 1):

1. `V1__create_merchants_and_api_keys.sql`: `merchants` and `api_keys` tables + role/hash constraints.
2. `V2__create_double_entry_ledger.sql`: `ledger_accounts`, `journal_entries`, `ledger_postings` + balance/currency/append-only `RESTRICT` constraints.
3. `V3__create_payments_and_idempotency.sql`: `payment_transfers` and `idempotency_records` + scoped unique idempotency constraint + status checks.
4. `V4__create_saf_outbox_and_callback_inbox.sql`: `saf_outbox_messages` (partial poller/lease/DLQ indexes) and `callback_receipts` (unique `provider_event_id` and `nonce`).
5. `V5__create_eod_reconciliation.sql`: `clearing_batches`, `clearing_records`, and `reconciliation_discrepancies` + unique `file_sha256`.

Back to [data index](README.md).
