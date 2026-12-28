# State Lifecycles

Canonical Stage 4 state machines (`stateDiagram-v2`) and forbidden-transition matrices for **Payment Switch Sandbox**. Every state transition is enforced inside the domain model and verified by pure unit and integration tests.

## 1. PaymentTransfer Lifecycle

```mermaid
stateDiagram-v2
    [*] --> ACCEPTED : submit_valid_transfer [reserve_posted + saf_enqueued]
    ACCEPTED --> FORWARDED : acquirer_ack [saf_delivered]
    ACCEPTED --> DECLINED : acquirer_permanent_4xx
    ACCEPTED --> SUSPENSE_HOLD : saf_retries_exhausted [dead_lettered]
    FORWARDED --> SETTLED : valid_settled_callback [clearing_posted]
    FORWARDED --> DECLINED : valid_declined_callback
    FORWARDED --> SUSPENSE_HOLD : callback_timeout_escalation
    DECLINED --> REVERSED : auto_compensating_reversal [reversal_posted]
    SUSPENSE_HOLD --> SETTLED : eod_clearing_match_or_operator_settle [clearing_posted]
    SUSPENSE_HOLD --> REVERSED : operator_confirmed_reversal [reversal_posted]
    SETTLED --> [*]
    REVERSED --> [*]
```

### PaymentTransfer Valid and Forbidden Transitions

| From state | Allowed target states | Trigger / Domain event | Forbidden transitions (must reject with `409 Conflict`) |
|---|---|---|---|
| `ACCEPTED` | `FORWARDED`, `DECLINED`, `SUSPENSE_HOLD` | `payment_transfer.forwarded`, `payment_transfer.declined`, `payment_transfer.held_in_suspense` | `ACCEPTED -> SETTLED` (cannot settle before dispatch), `ACCEPTED -> REVERSED` (must decline or hold first) |
| `FORWARDED` | `SETTLED`, `DECLINED`, `SUSPENSE_HOLD` | `payment_transfer.settled`, `payment_transfer.declined`, `payment_transfer.held_in_suspense` | `FORWARDED -> ACCEPTED` (no backward transition), `FORWARDED -> REVERSED` (must enter `DECLINED` or `SUSPENSE_HOLD` first) |
| `DECLINED` | `REVERSED` | `payment_transfer.reversed` (automatic compensating reversal in same unit of work) | `DECLINED -> SETTLED`, `DECLINED -> FORWARDED`, `DECLINED -> SUSPENSE_HOLD` |
| `SUSPENSE_HOLD` | `SETTLED`, `REVERSED` | `payment_transfer.settled`, `payment_transfer.reversed` (EOD clearing proof or `Clearing Operator` action) | `SUSPENSE_HOLD -> ACCEPTED` (operator SAF replay retries `SafOutboxMessage`, transitioning transfer to `FORWARDED` only if acquirer acknowledges) |
| `SETTLED` | None (terminal) | Terminal | Any transition out of `SETTLED` (`SETTLED -> DECLINED`, `SETTLED -> REVERSED`, `SETTLED -> SUSPENSE_HOLD`) |
| `REVERSED` | None (terminal) | Terminal | Any transition out of `REVERSED` (`REVERSED -> SETTLED`, `REVERSED -> FORWARDED`) |

Note on `SUSPENSE_HOLD` + operator SAF replay: When a `Clearing Operator` replays a `DEAD_LETTERED` `SafOutboxMessage`, the `PaymentTransfer` stays in `SUSPENSE_HOLD` while the replay runs, then transitions `SUSPENSE_HOLD -> SETTLED` (on valid settlement callback or EOD match) or `SUSPENSE_HOLD -> REVERSED` (on explicit terminal decline/reversal).

## 2. SafOutboxMessage Lifecycle

```mermaid
stateDiagram-v2
    [*] --> PENDING : enqueued_atomically_with_transfer
    PENDING --> IN_PROGRESS : worker_claim_skip_locked
    IN_PROGRESS --> DELIVERED : acquirer_2xx_ack
    IN_PROGRESS --> FAILED_PERMANENT : acquirer_4xx_non_retryable
    IN_PROGRESS --> RETRY_SCHEDULED : transient_fault_attempts_remaining
    IN_PROGRESS --> DEAD_LETTERED : transient_fault_max_attempts_reached
    RETRY_SCHEDULED --> IN_PROGRESS : next_attempt_at_due_skip_locked
    DEAD_LETTERED --> PENDING : operator_manual_replay [transfer_in_suspense_hold]
    DELIVERED --> [*]
    FAILED_PERMANENT --> [*]
```

### SafOutboxMessage Valid and Forbidden Transitions

| From state | Allowed target states | Trigger / Domain event | Forbidden transitions |
|---|---|---|---|
| `PENDING` | `IN_PROGRESS` | Worker lease claim via `FOR UPDATE SKIP LOCKED` | `PENDING -> DELIVERED`, `PENDING -> DEAD_LETTERED` (must be claimed first) |
| `IN_PROGRESS` | `DELIVERED`, `FAILED_PERMANENT`, `RETRY_SCHEDULED`, `DEAD_LETTERED` | Acquirer HTTP response or timeout outcome; `saf_outbox_message.dead_lettered` | `IN_PROGRESS -> PENDING` (except lease-expiry recovery on stale lock) |
| `RETRY_SCHEDULED` | `IN_PROGRESS` | Worker lease claim once `next_attempt_at <= now()` | `RETRY_SCHEDULED -> DELIVERED`, `RETRY_SCHEDULED -> DEAD_LETTERED` without attempt |
| `DEAD_LETTERED` | `PENDING` | `saf_outbox_message.replayed` (`Clearing Operator` only, requires linked `PaymentTransfer == SUSPENSE_HOLD`) | Replay when linked transfer is `SETTLED` or `REVERSED`; replay by `Originating Merchant` |
| `DELIVERED` | None (terminal) | Terminal | Any transition or replay out of `DELIVERED` |
| `FAILED_PERMANENT` | None (terminal) | Terminal | Any automatic retry or replay out of `FAILED_PERMANENT` |

## 3. ClearingBatch Lifecycle

```mermaid
stateDiagram-v2
    [*] --> INGESTED : file_hash_registered
    INGESTED --> PROCESSING : recon_engine_started
    PROCESSING --> RECONCILED_CLEAN : all_records_matched_zero_discrepancies
    PROCESSING --> RECONCILED_WITH_DISCREPANCIES : one_or_more_discrepancies_recorded
    PROCESSING --> FAILED : malformed_csv_or_unreadable_file
    RECONCILED_CLEAN --> [*]
    RECONCILED_WITH_DISCREPANCIES --> [*]
    FAILED --> [*]
```

### ClearingBatch Valid and Forbidden Transitions

| From state | Allowed target states | Trigger / Domain event | Forbidden transitions |
|---|---|---|---|
| `INGESTED` | `PROCESSING` | Reconciliation engine starts parsing | `INGESTED -> RECONCILED_CLEAN` without processing |
| `PROCESSING` | `RECONCILED_CLEAN`, `RECONCILED_WITH_DISCREPANCIES`, `FAILED` | `clearing_batch.reconciled` or `reconciliation_discrepancy.raised` | Re-opening a terminal batch (re-ingesting same SHA-256 file hash returns the existing batch idempotently) |
| `RECONCILED_CLEAN` | None (terminal) | Terminal | Any transition out of `RECONCILED_CLEAN` |
| `RECONCILED_WITH_DISCREPANCIES` | None (terminal) | Terminal | Any transition out of `RECONCILED_WITH_DISCREPANCIES` |
| `FAILED` | None (terminal) | Terminal | Re-using the failed batch ID (corrected CSV has a new SHA-256 digest and creates a new batch) |

Back to [architecture index](README.md).
