# Request Flows

Canonical Stage 6 runtime `sequenceDiagram` flows for **Payment Switch Sandbox**. Every database transaction boundary (`ACID Tx`) is strictly separated from external HTTP I/O.

## 1. Idempotent Payment Submission and Atomic Reserve

```mermaid
sequenceDiagram
    actor Merchant as Originating Merchant
    participant Filter as Auth and Correlation Filter
    participant Controller as PaymentController
    participant Intake as PaymentIntakeService
    participant Ledger as LedgerService
    participant DB as PostgreSQL 17

    Merchant->>Filter: POST /v1/payments (X-API-Key, Idempotency-Key)
    Filter->>DB: Lookup SHA-256(X-API-Key)
    DB-->>Filter: Principal(merchantId, MERCHANT)
    Filter->>Controller: Forward request with X-Request-ID and traceparent
    Controller->>Intake: submit(principal, idempotencyKey, payload)
    Note over Intake,DB: Begin ACID Transaction (zero external HTTP)
    Intake->>DB: Insert IdempotencyRecord (IN_PROGRESS, payloadHash) ON CONFLICT DO NOTHING
    alt Duplicate key exists
        Intake->>DB: Select existing IdempotencyRecord
        alt Existing is IN_PROGRESS
            Intake-->>Controller: 409 IDEMPOTENCY_IN_FLIGHT
        else Hash differs
            Intake-->>Controller: 422 IDEMPOTENCY_PAYLOAD_MISMATCH
        else Hash matches and COMPLETED
            Intake-->>Controller: 202 Replay stored response
        end
    else New idempotency key acquired
        Intake->>Ledger: postReserve(merchantId, transferId, money)
        Ledger->>DB: SELECT ledger_accounts ORDER BY id ASC FOR UPDATE
        alt Insufficient operating balance
            Ledger-->>Intake: InsufficientFundsException (rollback)
            Intake-->>Controller: 422 INSUFFICIENT_FUNDS
        else Sufficient balance
            Ledger->>DB: INSERT journal_entries + 2 ledger_postings + UPDATE balances
            Intake->>DB: INSERT payment_transfers (ACCEPTED)
            Intake->>DB: INSERT saf_outbox_messages (PENDING)
            Intake->>DB: UPDATE idempotency_records (COMPLETED, response)
            Note over Intake,DB: Commit ACID Transaction
            Intake-->>Controller: 202 Accepted (Location + PaymentTransferResponse)
        end
    end
    Controller-->>Merchant: HTTP response + X-Request-ID
```

## 2. Asynchronous SAF Outbox Dispatch, Retry, and Suspense Hold

```mermaid
sequenceDiagram
    participant Worker as SafPollerWorker
    participant DB as PostgreSQL 17
    participant ACL as WireMockAcquirerAdapter
    participant Acquirer as WireMock Synthetic Acquirer
    participant Payment as PaymentTransitionService
    participant Ledger as LedgerService

    Note over Worker,DB: Short Claim Transaction
    Worker->>DB: SELECT due/stale saf_outbox_messages FOR UPDATE SKIP LOCKED
    Worker->>DB: UPDATE status = IN_PROGRESS, lease_until = now + 30s
    Note over Worker,DB: Commit Claim Transaction

    Note over Worker,Acquirer: Outside any DB transaction (2s connect, 5s read timeout)
    Worker->>ACL: dispatch(transferId, payload, traceparent)
    ACL->>Acquirer: POST /acquirer/transfers (X-Switch-Transfer-Id)
    Acquirer-->>ACL: 202 ACK / 422 Reject / 503-504 Timeout

    Note over Worker,DB: Short Finalize Transaction
    alt Acquirer 202 ACK
        Worker->>Payment: markForwarded(transferId, acquirerRef)
        Payment->>DB: UPDATE payment_transfers SET status = FORWARDED
        Worker->>DB: UPDATE saf_outbox_messages SET status = DELIVERED
    else Acquirer 422 Permanent Reject
        Worker->>Payment: declineAndReverseTransfer(transferId, reason)
        Payment->>Ledger: postReversal(transferId, money)
        Ledger->>DB: INSERT reversal journal + restore merchant balance
        Payment->>DB: UPDATE payment_transfers SET status = REVERSED
        Worker->>DB: UPDATE saf_outbox_messages SET status = FAILED_PERMANENT
    else Transient fault and attempts < maxAttempts
        Worker->>DB: UPDATE status = RETRY_SCHEDULED, next_attempt_at = backoff+jitter
    else Transient fault and attempts == maxAttempts
        Worker->>Payment: holdInSuspense(transferId, reason)
        Payment->>DB: UPDATE payment_transfers SET status = SUSPENSE_HOLD
        Worker->>DB: UPDATE saf_outbox_messages SET status = DEAD_LETTERED
    end
    Note over Worker,DB: Commit Finalize Transaction
```

## 3. Dual-Mode mTLS and HMAC-SHA256 Settlement Callback

```mermaid
sequenceDiagram
    participant Acquirer as Synthetic Acquirer
    participant Controller as CallbackController
    participant Verifier as CallbackSecurityVerifier
    participant Service as CallbackProcessingService
    participant Payment as PaymentTransitionService
    participant Ledger as LedgerService
    participant DB as PostgreSQL 17

    Acquirer->>Controller: POST /v1/callbacks/acquirer (mTLS + X-Signature + X-Timestamp + X-Nonce)
    Controller->>Verifier: verify(rawBody, headers, tlsCert)
    alt Invalid mTLS, bad HMAC, or expired timestamp (>300s)
        Verifier-->>Controller: 401 RFC 7807 (zero DB writes)
        Controller-->>Acquirer: 401 Unauthorized
    else Cryptographically valid
        Note over Service,DB: Begin ACID Transaction
        Service->>DB: INSERT callback_receipts ON CONFLICT (provider_event_id) DO NOTHING
        alt Duplicate provider_event_id
            Service-->>Controller: 200 OK (duplicate = true, 0 ledger postings)
        else Duplicate nonce on new event ID
            DB-->>Service: Unique violation on nonce
            Service-->>Controller: 409 CALLBACK_NONCE_REPLAYED
        else New verified callback
            Service->>Payment: applyCallbackOutcome(transferId, outcome)
            Payment->>DB: SELECT payment_transfers FOR UPDATE
            alt Conflicting terminal state (e.g. already SETTLED)
                Payment-->>Service: 409 INVALID_STATE_TRANSITION (rollback)
            else Valid SETTLED transition
                Payment->>Ledger: postSettlement(transferId, money)
                Ledger->>DB: INSERT clearing journal (DEBIT Suspense, CREDIT Settlement Control)
                Payment->>DB: UPDATE payment_transfers SET status = SETTLED
                Note over Service,DB: Commit ACID Transaction
                Service-->>Controller: 200 OK (duplicate = false)
            else Valid DECLINED transition
                Payment->>Ledger: postReversal(transferId, money)
                Ledger->>DB: INSERT reversal journal (DEBIT Suspense, CREDIT Merchant Operating)
                Payment->>DB: UPDATE payment_transfers SET status = REVERSED
                Note over Service,DB: Commit ACID Transaction
                Service-->>Controller: 200 OK (duplicate = false)
            end
        end
        Controller-->>Acquirer: HTTP response
    end
```

## 4. EOD Clearing CSV Reconciliation

```mermaid
sequenceDiagram
    actor Operator as Clearing Operator
    participant Controller as ReconciliationController
    participant Recon as ReconciliationService
    participant Source as ClearingFileSource
    participant DB as PostgreSQL 17

    Operator->>Controller: POST /v1/admin/reconciliation/batches (X-API-Key OPERATOR)
    Controller->>Recon: reconcile(fileName or stream, settlementDate)
    Recon->>Source: loadConfinedCsv(fileName) + computeSha256()
    Recon->>DB: SELECT clearing_batches WHERE file_sha256 = :sha256
    alt Already reconciled file digest
        Recon-->>Controller: 200 OK (duplicateBatch = true, existing summary)
    else New clearing CSV
        Note over Recon,DB: Begin ACID Transaction
        Recon->>DB: INSERT clearing_batches (PROCESSING)
        Recon->>Recon: Parse CSV rows + load internal transfers for settlementDate
        Recon->>Recon: Classify exact matches and 5 discrepancy types
        Recon->>DB: INSERT clearing_records + reconciliation_discrepancies
        Recon->>DB: UPDATE clearing_batches (RECONCILED_CLEAN or RECONCILED_WITH_DISCREPANCIES)
        Note over Recon,DB: Commit ACID Transaction
        Recon-->>Controller: 201 Created (ClearingBatchResponse)
    end
    Controller-->>Operator: HTTP response
```

Back to [architecture index](README.md).
