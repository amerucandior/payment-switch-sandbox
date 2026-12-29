# Flyway Migrations Rollback and Expand/Contract Runbook

Forward Flyway migrations live under `src/main/resources/db/migration/` (`V1` through `V5`). Flyway Community runs forward-only migrations; every versioned migration below pairs with an explicit reverse SQL sequence for controlled rollback testing and pre-production recovery.

## Rollback Order (Reverse of Forward Application)

### Rollback V5 (`V5__create_eod_reconciliation.sql`)

```sql
DROP TABLE IF EXISTS reconciliation_discrepancies;
DROP TABLE IF EXISTS clearing_records;
DROP TABLE IF EXISTS clearing_batches;
```

### Rollback V4 (`V4__create_saf_outbox_and_callback_inbox.sql`)

```sql
DROP TABLE IF EXISTS callback_receipts;
DROP TABLE IF EXISTS saf_outbox_messages;
```

### Rollback V3 (`V3__create_payments_and_idempotency.sql`)

```sql
DROP TABLE IF EXISTS idempotency_records;
ALTER TABLE journal_entries DROP CONSTRAINT IF EXISTS fk_journal_entries_transfer_id;
DROP TABLE IF EXISTS payment_transfers;
```

### Rollback V2 (`V2__create_double_entry_ledger.sql`)

```sql
DROP TABLE IF EXISTS ledger_postings;
DROP TABLE IF EXISTS journal_entries;
DROP TABLE IF EXISTS ledger_accounts;
```

### Rollback V1 (`V1__create_merchants_and_api_keys.sql`)

```sql
DROP TABLE IF EXISTS api_keys;
DROP TABLE IF EXISTS merchants;
```

## Future Schema Evolution Rules

1. Never edit an applied `V*__*.sql` file after merge.
2. Add new columns as nullable or with constant defaults (Expand phase), backfill in batches, validate `NOT NULL` via `CHECK (...) NOT VALID` + `VALIDATE CONSTRAINT`, and drop deprecated columns only in a later release (Contract phase).
3. Add production indexes with `CREATE INDEX CONCURRENTLY` outside multi-statement transaction blocks.

Back to [data index](README.md).
