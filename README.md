# Payment Switch Sandbox

A public, 100% synthetic-data regulated payment switch reference implementation in **Java 25**, **Spring Boot 4.0.6**, **Spring Modulith 2.0.5**, **PostgreSQL 17**, **Flyway**, **OpenTelemetry**, and containerized **`grafana/k6`**.

Built to demonstrate real payment-rail failure-mode engineering that CRUD payment demos omit:

- **Immutable Double-Entry Ledger**: Append-only `journal_entries` and `ledger_postings` using strictly positive `BIGINT` integer minor units (`KES`, `USD`, `EUR`; zero floating-point math), balanced invariants (`sum(debits) == sum(credits)`), and ascending-UUID `SELECT ... FOR UPDATE` row locking to eliminate deadlocks and concurrent overdrafts.
- **Payload-Bound Idempotency**: Merchant-scoped `(merchant_id, endpoint, idempotency_key)` with canonical SHA-256 payload fingerprinting (`202` exact replay, `409` in-flight duplicate, `422` payload mismatch, cross-merchant isolation).
- **Store-and-Forward (SAF) Transactional Outbox**: Atomic commit of transfer, reserve journal, idempotency lock, and `PENDING` outbox row drained asynchronously via PostgreSQL `FOR UPDATE SKIP LOCKED` with `30s` lease recovery, exponential backoff + full jitter (`max_attempts = 5`), fail-fast permanent `4xx` auto-reversal, and `DEAD_LETTERED` -> `SUSPENSE_HOLD` (no blind auto-reversal on ambiguous downstream timeout).
- **Dual-Mode Synthetic mTLS + HMAC-SHA256 Replay Defense**: Async settlement callbacks enforce live Tomcat X.509 client certificates (`--spring.profiles.active=mtls` with local synthetic CA script) or fail-closed allowlisted proxy headers (`PROXY_HEADER`), layered with constant-time HMAC-SHA256 over `timestamp.nonce.rawBody`, `+/- 300s` replay window, and `ON CONFLICT DO NOTHING` inbox deduplication.
- **End-of-Day (EOD) Clearing CSV Reconciliation**: Path-confined SFTP-drop directory ingestion (canonical `toRealPath()` traversal defense) and multipart upload classifying all five discrepancy types (`MISSING_DOWNSTREAM`, `ORPHAN_DOWNSTREAM`, `AMOUNT_MISMATCH`, `CURRENCY_MISMATCH`, `STATUS_MISMATCH`) with SHA-256 batch deduplication.
- **Observability & Contract Hygiene**: RFC 7807 `application/problem+json` errors with machine-readable `reason_code`s, `X-Request-ID` + W3C `traceparent` structured logs, Micrometer Prometheus RED + HikariCP + SAF/DLQ metrics, OpenAPI 3.1 contract, and an opt-in Jaeger/Prometheus/Grafana Compose profile.

> **Synthetic Data Notice**: Every merchant, acquirer, certificate, API key, ledger account, and clearing CSV in this repository is 100% synthetic greenfield test data.

## Architecture

```mermaid
flowchart LR
    merchant["Originating Merchant / k6"] -->|"X-API-Key + Idempotency-Key"| switch["Payment Switch Sandbox (Java 25 / Spring Modulith)"]
    operator["Clearing Operator"] -->|"X-API-Key (OPERATOR)"| switch
    acquirer["WireMock Synthetic Acquirer"] -->|"Dual-Mode mTLS + HMAC-SHA256 + Nonce"| switch
    switch -->|"ACID Tx / FOR UPDATE / SKIP LOCKED"| pg[("PostgreSQL 17 + Flyway V1-V5")]
    switch -->|"Outbound ACL (2s/5s timeouts, outside Tx)"| acquirer
    switch -->|"Path-Confined CSV Read"| drop["Local SFTP-Drop Directory"]
    switch -.->|"OTLP + /actuator/prometheus"| obs["Optional Jaeger + Prometheus + Grafana"]
```

### Design & Decision Documentation

- [System Overview](docs/architecture/system-overview.md) and [State Lifecycles](docs/architecture/state-lifecycles.md)
- [End-to-End Request Flows](docs/architecture/request-flows.md)
- [OpenAPI 3.1 Contract](docs/api/openapi.yaml)
- [Physical PostgreSQL Schema](docs/data/schema.md) and [Migrations Rollback Runbook](docs/data/migrations-rollback.md)
- [Security Policy](SECURITY.md), [STRIDE Threat Model](docs/security/stride-threat-model.md), and [Compliance & Traceability Control Mapping](docs/security/control-mapping.md)
- Architecture Decision Records:
  - [ADR-0001: Modular Monolith on Java 25, Spring Boot 4, JdbcClient, and Flyway](docs/adr/0001-modular-monolith-java25-jdbc-flyway.md)
  - [ADR-0002: PostgreSQL Transactional Outbox and SAF Worker Over Kafka](docs/adr/0002-postgres-transactional-outbox-saf-over-kafka.md)
  - [ADR-0003: Double-Entry Integer-Cent Ledger, Payload-Bound Idempotency, and Dual-Mode mTLS + HMAC Callbacks](docs/adr/0003-double-entry-ledger-idempotency-and-mtls-hmac-callbacks.md)

## Verified Failure-Injection & Test Suite

Run the full automated suite (requires Java 25 and Docker or rootless Podman for PostgreSQL 17 Testcontainers):

```bash
./mvnw -B test-compile test
```

Latest verified local execution: **`75 tests run, 0 failures, 0 errors, 0 skipped`** (`BUILD SUCCESS` in `27.3s`), covering:

| Verification seam | Proof |
|---|---|
| `EndToEndFailureInjectionIntegrationTest` (`AC-13`) | Duplicate merchant submit + 2x WireMock `503` outage + SAF retry recovery + duplicate signed mTLS/HMAC `SETTLED` callback + EOD CSV recon = **`0` double charges**, **`100%` balanced ledger**, **`100%` `RECONCILED_CLEAN`** |
| `LedgerConcurrencyIntegrationTest` (`AC-05`) | 10 concurrent threads submitting `30,000` USD against `100,000` balance = exactly `3` accepted, `7` `INSUFFICIENT_FUNDS`, `0` overdraft, `ON DELETE RESTRICT` verified |
| `SafWorkerIntegrationTest` & `SafFailureInjectionIntegrationTest` (`AC-07`..`AC-09`) | Transient `503` recovery with consistent `X-Switch-Transfer-Id`, permanent `422` auto-reversal, exhausted `504` -> `DEAD_LETTERED` + `SUSPENSE_HOLD` (no blind refund) |
| `CallbackSecurityIntegrationTest` & `CallbackIdempotencyIntegrationTest` (`AC-10`, `AC-11`) | Rejects missing/unlisted mTLS identity (`401`), tampered HMAC (`401`), stale timestamp `> 300s` (`401`), replayed nonce (`409`), and conflicting terminal callback (`409`); deduplicates valid `providerEventId` (`200`, `0` extra postings) |
| `ReconciliationIntegrationTest` (`AC-14`) | Classifies all 5 discrepancy types, deduplicates identical CSV SHA-256 (`200`), blocks `../` path traversal (`422`) and merchant role (`403`) |
| `ObservabilityContractIntegrationTest` (`AC-15`) | Verifies `X-Request-ID`, W3C `traceparent` -> `traceId`, liveness/readiness probes, `/actuator/prometheus` domain metrics, and confirms `/actuator/env`, `/heapdump`, `/mappings` return `404` |
| `ModulithArchitectureTest` | Verifies acyclic Spring Modulith package encapsulation across all 6 modules (`shared`, `ledger`, `payment`, `saf`, `callback`, `reconciliation`) |

## Containerized `k6` Load Benchmark

Measured on **2026-12-29** using the containerized `docker.io/grafana/k6:0.56.0` script ([k6/payment-load.js](k6/payment-load.js) via [scripts/run-k6-benchmark.sh](scripts/run-k6-benchmark.sh)) targeting `POST /v1/payments` (full ACID transaction: SHA-256 API key auth + idempotency lock + `SELECT ... FOR UPDATE` double-entry reserve + SAF outbox enqueue) against packaged `payment-switch-sandbox-0.1.0-SNAPSHOT.jar` and PostgreSQL 17.

- **Host environment**: Linux (Fedora), AMD Ryzen 5 PRO 5650U (12 logical cores), 14 GiB RAM, OpenJDK `25.0.5.1`, PostgreSQL `17` container, `grafana/k6:0.56.0` container
- **Workload**: `5s @ 50 RPS` warm-up followed by `30s @ 100 RPS` constant-arrival-rate alternating across 2 synthetic merchants and 3 currencies (`KES`, `USD`, `EUR`)

| Metric | Measured Result | Target (`NFR-05`) |
|---|---|---|
| Sustained Throughput | **`99.98 RPS`** (`3,000 / 3,000` requests, `0` dropped) | `>= 50 RPS` |
| Latency `p50` (median) | **`17.74 ms`** | N/A |
| Latency `p90` | **`22.21 ms`** | N/A |
| Latency `p95` | **`23.05 ms`** | `< 150 ms` |
| Latency `p99` | **`34.07 ms`** | N/A |
| Latency `avg` / `max` | **`19.07 ms`** / `161.37 ms` | N/A |
| HTTP Error Rate (`http_req_failed`) | **`0.00%`** (`0 / 3,000`) | `0%` unexpected `5xx` |
| Check Pass Rate (`202` + `ACCEPTED`) | **`100.00%`** (`6,000 / 6,000`) | `> 99%` |
| Post-Benchmark Ledger Integrity | `transfers = saf_outbox = reserve_journals = 3,251`, **`unbalanced_journals = 0`** | `0` unbalanced |

Reproduce locally:

```bash
./scripts/run-k6-benchmark.sh
```

## Live Synthetic X.509 mTLS Handshake Verification

Generate ephemeral local synthetic CA, server keystore, client keystore, and truststore (`./certs`, gitignored), boot with `--spring.profiles.active=mtls` on port `8443`, and verify both TLS handshake rejection without a client certificate and live `200 OK` settlement with the synthetic acquirer certificate + HMAC-SHA256:

```bash
./scripts/gen-synthetic-mtls.sh ./certs
./mvnw -B spring-boot:run -Dspring-boot.run.profiles=mtls
./scripts/demo-mtls-callback.sh ./certs <forwarded-transfer-uuid>
```

## Quickstart (Docker / Podman Compose)

1. Copy synthetic local defaults:

```bash
cp .env.example .env
```

2. Start core stack (PostgreSQL 17, WireMock synthetic acquirer, Payment Switch Sandbox):

```bash
docker compose up --build
```

3. Optional: enable Jaeger (`http://localhost:16686`), Prometheus (`http://localhost:9090`), and pre-provisioned Grafana dashboard (`http://localhost:3000`):

```bash
OTEL_TRACING_ENABLED=true docker compose --profile observability up --build
```

4. Interactive Swagger UI: `http://localhost:8080/swagger-ui.html`

## API Surface Summary

| Method & Path | Role / Auth | Purpose |
|---|---|---|
| `POST /v1/payments` | `MERCHANT` (`X-API-Key` + `Idempotency-Key`) | Idempotent payment transfer intake + atomic reserve + SAF enqueue |
| `GET /v1/payments/{transferId}` | `MERCHANT` (`X-API-Key`, own transfers only) | Transfer status inquiry (`404` on foreign merchant IDs) |
| `POST /v1/callbacks/acquirer` | Synthetic Acquirer (mTLS + HMAC-SHA256 + timestamp + nonce) | Signed async `SETTLED` / `DECLINED` settlement callback |
| `GET /v1/admin/saf/dlq` | `OPERATOR` (`X-API-Key`) | Paginated inspection of `DEAD_LETTERED` SAF outbox items |
| `POST /v1/admin/saf/dlq/{messageId}/replay` | `OPERATOR` (`X-API-Key`) | Controlled replay of a `DEAD_LETTERED` message in `SUSPENSE_HOLD` |
| `POST /v1/admin/transfers/{transferId}/resolve` | `OPERATOR` (`X-API-Key`) | Explicitly `SETTLE` or `REVERSE` a `SUSPENSE_HOLD` transfer |
| `POST /v1/admin/reconciliation/batches` | `OPERATOR` (`X-API-Key`) | Reconcile an EOD CSV file from the confined SFTP-drop directory |
| `POST /v1/admin/reconciliation/batches/upload` | `OPERATOR` (`X-API-Key`) | Upload and reconcile an EOD clearing CSV file |
| `GET /v1/admin/reconciliation/batches/{batchId}` | `OPERATOR` (`X-API-Key`) | Retrieve clearing batch summary and classified discrepancies |

## Security, Threat Model & Supply Chain

- **Security Policy & Disclosure**: [SECURITY.md](SECURITY.md) covers synthetic-data scope boundaries, private vulnerability reporting, and key/certificate rotation expectations.
- **Code-Grounded STRIDE Threat Model**: [docs/security/stride-threat-model.md](docs/security/stride-threat-model.md) maps `TB-1`..`TB-7` threats to exact Java classes, Flyway SQL constraints, integration tests, and explicit residual risks (`R-01`..`R-06`).
- **Compliance & Traceability Mapping**: [docs/security/control-mapping.md](docs/security/control-mapping.md) maps implemented controls and explicit production gaps against the Kenya Data Protection Act (2019), PCI-DSS v4.0 architectural concepts, and ISO 20022 traceability primitives (`UETR`, `EndToEndId`, `pacs.008`, `pacs.002`, `camt.053`), with zero certification claim.
- **CycloneDX SBOM Generation**: `./mvnw -B package -DskipTests` produces a runtime/compile CycloneDX JSON SBOM at `target/bom.json` via `org.cyclonedx:cyclonedx-maven-plugin:2.9.3`.
- **Container & CI Supply-Chain Hardening**:
  - [Dockerfile](Dockerfile) extracts Spring Boot layers onto SHA256-digest-pinned `eclipse-temurin:25-jre-alpine`, runs as explicit non-root UID/GID `10001` (`switch`), and includes OCI labels and OOM exit guards.
  - [compose.yaml](compose.yaml) pins every container image by multi-arch SHA256 digest and enforces `read_only: true`, `tmpfs` `/tmp` (`noexec,nosuid`), `cap_drop: ["ALL"]`, `security_opt: ["no-new-privileges:true"]`, and `pids_limit`.
  - [ci.yml](.github/workflows/ci.yml) pins every GitHub Action to a verified 40-char commit SHA, uploads `target/bom.json`, and runs Trivy filesystem, secret, misconfiguration, and container image scans; [dependabot.yml](.github/dependabot.yml) monitors Maven, Docker, and GitHub Actions weekly.

## CI Workflow Note

[ci.yml](.github/workflows/ci.yml) runs `./mvnw -B test-compile test`, `./mvnw -B package -DskipTests` (with CycloneDX SBOM upload), and Trivy filesystem + container image scans on Java 25 (`temurin`). Maven tests, CycloneDX SBOM generation, and hardened container builds are verified green locally; remote GitHub Actions execution is pending GitHub account Actions billing clearance.

## License

MIT. See [LICENSE](LICENSE).
