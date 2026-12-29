# STRIDE Threat Model

Code-grounded STRIDE threat model for **Payment Switch Sandbox** (baseline audited: Java 25, Spring Boot `4.0.6`, Spring Modulith `2.0.5`, PostgreSQL 17, Flyway `V1`..`V5`, multi-stage container build, and GitHub Actions CI). Every control below cites exact source classes, SQL constraints, and automated verification seams; unimplemented production controls are recorded explicitly under [Residual Risks](#residual-risks-and-production-gaps).

## Trust Boundaries and Attack Surface

```mermaid
flowchart LR
    merchant["Merchant Client"] -->|"TB-1: X-API-Key + Idempotency-Key"| edge["Auth & Validation Edge"]
    operator["Clearing Operator"] -->|"TB-2: X-API-Key (OPERATOR)"| edge
    acquirer["Synthetic Acquirer"] -->|"TB-3: mTLS + HMAC-SHA256 + Nonce"| cb["Callback Verifier & Inbox"]

    edge --> core["Switch Core (Payment, Ledger, SAF, Recon)"]
    cb --> core

    core -->|"TB-4: Outbound HTTP (2s/5s, outside Tx)"| acquirer
    core -->|"TB-5: Parameterized JdbcClient + Locks"| pg[("PostgreSQL 17 (V1-V5)")]
    core -->|"TB-6: Canonical Path-Confined CSV"| drop["SFTP-Drop Volume"]

    ci["TB-7: Maven + CycloneDX + Docker + CI"] -.->|"Digest-Pinned Image & SBOM"| core
```

### Boundary Inventory

| Boundary | Entry / Exit Seam | Primary Protected Assets |
|---|---|---|
| `TB-1` | `POST /v1/payments`, `GET /v1/payments/{transferId}` | Merchant operating balances, transfer state, idempotency locks, masked beneficiary records |
| `TB-2` | `/v1/admin/saf/**`, `/v1/admin/transfers/{id}/resolve`, `/v1/admin/reconciliation/**` | SAF dead-letter replay authority, `SUSPENSE_HOLD` fund settlement/reversal, EOD batch ingestion |
| `TB-3` | `POST /v1/callbacks/acquirer` | Terminal settlement integrity (`SETTLED` / `REVERSED`), clearing/reversal ledger postings, replay inbox |
| `TB-4` | Switch SAF worker -> `SWITCH_ACQUIRER_BASE_URL` (`/acquirer/transfers`) | HikariCP connection pool availability, outbound idempotency (`X-Switch-Transfer-Id`), worker threads |
| `TB-5` | Switch -> PostgreSQL 17 (`JdbcClient`, Flyway `V1`..`V5`) | Immutable double-entry ledger (`sum(debits) == sum(credits)`), hashed API keys, ACID invariants |
| `TB-6` | Switch -> `SWITCH_RECON_DROP_DIR` and multipart CSV upload | Host/container filesystem confidentiality, memory bounds, reconciliation batch accuracy |
| `TB-7` | `pom.xml`, `Dockerfile`, `compose.yaml`, `.github/workflows/ci.yml` | Dependency integrity, container runtime privilege boundary, CI action authenticity, SBOM provenance |

## STRIDE Threat Matrix

| ID | Boundary | STRIDE | Threat Scenario | Implemented Controls (Code and SQL) | Automated Proof | Status |
|---|---|---|---|---|---|---|
| `T-01` | `TB-1` | **Spoofing** | Attacker forges `merchant_id` or submits unauthenticated/revoked `X-API-Key` | `ApiKeyAuthFilter` + `JdbcApiKeyAuthenticator` hash raw key via `Sha256Util` and match `api_keys.key_sha256` where `active = TRUE` and `merchants.status = 'ACTIVE'`; `PaymentController` reads `merchantId` strictly from server-side `PrincipalContext` | `PaymentQuerySecurityIntegrationTest`, `PaymentIntakeIntegrationTest` | Mitigated |
| `T-02` | `TB-1` | **Elevation of Privilege** | Merchant A reads or alters Merchant B's transfer via UUID guessing (BOLA/IDOR) or accesses `/v1/admin/**` | `ApiKeyAuthFilter` enforces `ActorRole.MERCHANT` on `/v1/payments*` and `ActorRole.OPERATOR` on `/v1/admin/*`; `JdbcPaymentRepository.findByMerchantAndId` scopes queries with `WHERE merchant_id = :merchantId AND id = :id` (returning `404`, no existence oracle) | `PaymentQuerySecurityIntegrationTest`, `ReconciliationIntegrationTest` | Mitigated |
| `T-03` | `TB-1` | **Tampering** | Caller reuses an `Idempotency-Key` with a higher amount or different beneficiary, or races concurrent identical requests to double-debit | `DefaultPaymentIntakeService` hashes canonical request fields via SHA-256; `IdempotencyLockService` enforces `uq_idempotency_merchant_endpoint_key` (`V3`) with short `REQUIRES_NEW` locks returning `422 IDEMPOTENCY_PAYLOAD_MISMATCH`, `409 IDEMPOTENCY_IN_FLIGHT`, or exact `202` replay | `PaymentIdempotencyIntegrationTest`, `EndToEndFailureInjectionIntegrationTest` | Mitigated |
| `T-04` | `TB-1`, `TB-5` | **Tampering** | Concurrent submissions from the same merchant overdraft operating funds or trigger deadlocks (TOCTOU race) | `JdbcLedgerRepository.postBalancedEntry` locks all involved `ledger_accounts` in ascending UUID order (`ORDER BY id ASC FOR UPDATE`), uses `Math.addExact` on integer `BIGINT` minor units, and enforces `chk_ledger_balance_non_negative` (`V2`) | `LedgerConcurrencyIntegrationTest`, `JournalEntryTest`, `MoneyTest` | Mitigated |
| `T-05` | `TB-2` | **Elevation / Repudiation** | Merchant replays DLQ messages or operator releases `SUSPENSE_HOLD` funds without an attributable reason | `ApiKeyAuthFilter` + service-layer `principal.requireOperator()` (`DefaultSafDlqService`, `DefaultPaymentTransitionService`); `@NotBlank @Size(min = 5, max = 255) operatorReason` persisted in `saf_outbox_messages.last_operator_reason` and `payment_transfers.failure_reason` + structured `domain_event` logs | `SafDlqReplayIntegrationTest`, `PaymentAdminController` validation | Mitigated |
| `T-06` | `TB-3` | **Spoofing / Tampering** | External attacker forges a `SETTLED` callback or mutates callback amount/currency in transit | `MtlsIdentityVerifier` enforces X.509 client cert (`DIRECT_TLS` profile) or fail-closed allowlisted proxy headers (`SwitchProperties.Callback` rejects empty allowlists at startup); `HmacReplayVerifier` checks constant-time `MessageDigest.isEqual` over `timestamp.nonce.rawBody`; `CallbackTransactionalApplier` verifies `amountMinor` and `currency` match the recorded transfer | `CallbackSecurityIntegrationTest`, `HmacReplayVerifierTest`, live `scripts/demo-mtls-callback.sh` | Mitigated (see `R-02` for proxy mode) |
| `T-07` | `TB-3` | **Tampering / Repudiation** | Attacker replays an authentic signed callback (within or outside the window) or sends conflicting `DECLINED` after `SETTLED` | `HmacReplayVerifier` enforces `+/- 300s` epoch window; `callback_receipts` (`V4`) enforces `UNIQUE (provider_event_id)` and `UNIQUE (nonce)` via `INSERT ... ON CONFLICT DO NOTHING`; `PaymentTransferStateMachine` rejects mutations on terminal transfers (`SETTLED`/`REVERSED`) | `CallbackSecurityIntegrationTest`, `CallbackIdempotencyIntegrationTest`, `PaymentTransferStateMachineTest` | Mitigated |
| `T-08` | `TB-4` | **Denial of Service / Ambiguous Double-Pay** | Hanging acquirer sockets exhaust HikariCP DB connections, or `504` timeout triggers blind auto-refund causing double payment | `DefaultSafDlqService` runs `WireMockAcquirerAdapter.dispatch` strictly outside `@Transactional` with `2s` connect and `5s` read timeouts, `FOR UPDATE SKIP LOCKED` + `30s` leases, exponential backoff + full jitter (`max_attempts = 5`), deterministic `X-Switch-Transfer-Id`, and `DEAD_LETTERED -> SUSPENSE_HOLD` (no blind refund) | `SafWorkerIntegrationTest`, `SafFailureInjectionIntegrationTest`, `BackoffCalculatorTest` | Mitigated |
| `T-09` | `TB-5` | **Tampering / Info Disclosure** | SQL injection, silent ledger deletion/modification, or stack-trace/SQL leakage in error responses and logs | Parameterized `JdbcClient` queries exclusively; `ON DELETE RESTRICT` across `V1`..`V5` foreign keys; `AccountMasker` masks beneficiary account numbers before storing in `payment_transfers` and `saf_outbox_messages.payload_json`; `ProblemDetailExceptionHandler` + `server.error.include-stacktrace: never` emit sanitized RFC 7807 errors; `logback-spring.xml` sanitizes CR/LF/quotes | `ObservabilityContractIntegrationTest`, `LedgerConcurrencyIntegrationTest`, static `rg` sweep | Mitigated |
| `T-10` | `TB-6` | **Info Disclosure / DoS** | Operator input uses `../` or symlinks to read `/etc/passwd` from SFTP drop directory, or uploads oversized/malformed CSV | `SftpDropDirectoryAdapter` rejects `/`, `\`, `..`, resolves canonical `toRealPath()`, verifies `Path.startsWith(realRoot)` and `getParent().equals(realRoot)`, enforces `10 MB` cap (`max-file-bytes` + Spring multipart cap); `ClearingCsvParser` validates strict 5-column header and types; `clearing_batches.file_sha256 UNIQUE` (`V5`) prevents duplicate batch replays | `ReconciliationIntegrationTest`, `DiscrepancyClassifierTest` | Mitigated |
| `T-11` | `TB-7` | **Tampering / Supply Chain** | Compromised upstream container tag, poisoned GitHub Action tag, or unpatched vulnerable Maven transitive dependency | Multi-stage `Dockerfile` and `compose.yaml` images pinned by SHA256 digest; `ci.yml` actions pinned by 40-char commit SHA; `cyclonedx-maven-plugin` emits `target/bom.json` SBOM; `.github/dependabot.yml` tracks Maven/Docker/Actions; Trivy filesystem + container image scan job in `ci.yml` | Local `./mvnw -B package -DskipTests` SBOM verification, local container build, `.github/workflows/ci.yml` | Mitigated |
| `T-12` | `TB-7` | **Elevation of Privilege** | Container escape or runtime filesystem tampering if JVM process is compromised | Dedicated non-root UID `10001` (`switch`), layered JAR runtime, `compose.yaml` enforces `read_only: true`, `tmpfs` `/tmp` (`noexec,nosuid`), `cap_drop: ["ALL"]`, `security_opt: ["no-new-privileges:true"]`, and `pids_limit` | Local container build + runtime `id` and read-only write-rejection verification | Mitigated |

## Residual Risks and Production Gaps

These risks are deliberately accepted for a local synthetic sandbox and **must be closed** before adapting this architecture to any real payment environment:

| ID | Category | Residual Risk | Current Sandbox Boundary | Required Production Control |
|---|---|---|---|---|
| `R-01` | **DoS (OWASP API4)** | No JVM-level HTTP rate limiting on `/v1/payments`, `/v1/callbacks/acquirer`, or `/v1/admin/**` | Omitted intentionally so containerized `k6` measures raw JVM + PostgreSQL throughput (`99.98 RPS`) | Enforce per-merchant and per-IP token-bucket rate limiting and request body ceilings at an upstream API gateway/WAF |
| `R-02` | **Spoofing (`TB-3`)** | Default `PROXY_HEADER` mTLS mode trusts `X-Client-Cert-Fingerprint` / `X-Client-Cert-Subject` headers if exposed directly without a trusted ingress | Layered HMAC-SHA256 prevents forgery unless the HMAC secret also leaks; `--spring.profiles.active=mtls` proves real Tomcat `DIRECT_TLS` | Run `DIRECT_TLS` end-to-end or enforce ingress header stripping + mutual TLS between ingress and switch |
| `R-03` | **Info Disclosure (`TB-1`, `TB-5`)** | `/actuator/prometheus`, `/actuator/health`, and `/swagger-ui.html` bypass `ApiKeyAuthFilter` for local ergonomics | Safe on loopback/local Compose; `/actuator/env`, `/heapdump`, `/mappings` return `404` (`ObservabilityContractIntegrationTest`) | Bind management endpoints to a separate internal management port/network and disable Swagger UI in production |
| `R-04` | **Isolation / Crypto (`TB-5`, `TB-3`)** | No PostgreSQL `FORCE ROW LEVEL SECURITY`, no DB column encryption-at-rest, no dual-key HMAC rotation, and no `api_keys.expires_at` | Application queries enforce `WHERE merchant_id = :merchantId`; raw beneficiary accounts are never stored (`AccountMasker`) | Add PostgreSQL RLS (`SET LOCAL`), KMS-managed envelope encryption / TDE, dual-secret HMAC rotation, and expiring API keys |
| `R-05` | **SSRF (`TB-4`)** | `WireMockAcquirerAdapter` trusts operator-supplied `SWITCH_ACQUIRER_BASE_URL` without enforcing `https://` or blocking private-IP redirects | URL is static environment config, never caller-controlled | Enforce `https://` with pinned acquirer CA truststore, disable HTTP redirects, and restrict egress via network policies |
| `R-06` | **Runtime Surface (`TB-7`)** | Alpine JRE 25 runtime (`eclipse-temurin:25-jre-alpine`) still contains `/bin/sh` and `wget` (retained for `HEALTHCHECK` and full Java 25 TLS/OTel compatibility) | Mitigated by digest pinning, UID `10001`, `read_only: true`, `cap_drop: ["ALL"]`, `no-new-privileges:true`, and Trivy scanning | For strict zero-shell production clusters, build a custom `jlink` runtime on `gcr.io/distroless/base-debian12:nonroot` and move probes to Kubernetes `httpGet` |

Back to [security index](README.md).
