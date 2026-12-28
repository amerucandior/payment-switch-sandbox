# ADR-0002: PostgreSQL Transactional Outbox and SAF Worker Over Kafka

We implement asynchronous downstream Store-and-Forward (SAF) delivery using a PostgreSQL transactional outbox table (`saf_outbox_messages`) polled via `FOR UPDATE SKIP LOCKED` with lease recovery, exponential backoff + full jitter, and a Dead-Letter Queue (DLQ), rather than adding Kafka or Redpanda in v1.

Payment intake must commit the transfer record, double-entry reserve journal, idempotency record, and outbound dispatch intent atomically. Dual-writing directly to PostgreSQL and a broker introduces split-brain loss unless backed by a transactional outbox anyway. For a single downstream acquirer rail at `50-250 RPS`, a PostgreSQL `SKIP LOCKED` worker guarantees atomic commit semantics, eliminates broker RAM and Testcontainers flakiness, exposes exact SQL queue and DLQ depth metrics, and leaves the door open to attach Debezium CDC + Kafka later without changing intake or ledger code.

## Consequences

- `POST /v1/payments` stays fast and completely decoupled from downstream acquirer latency or outages (zero HTTP I/O inside `@Transactional`).
- Polling adds modest asynchronous dispatch latency (250ms default poll interval) and requires lease-expiry recovery for crashed workers.
- Exhausted retries (`max_attempts = 5`) transition messages to `DEAD_LETTERED` and hold transfers in `SUSPENSE_HOLD` rather than silently losing instructions or blindly auto-reversing unknown outcomes.
