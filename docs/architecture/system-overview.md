# System Overview

Canonical Stage 5 system topology and trust boundaries (`flowchart LR`) for **Payment Switch Sandbox**. See the Nexus dock HLD (`payment-switch-sandbox-notes/architecture/hld.md`) for the Capacity Math Gate, Quality Attribute Scenarios, STRIDE threat matrix, and failure blast-radius table.

```mermaid
flowchart LR
    subgraph external_callers [External Callers]
        merchant["Originating Merchant / k6 Runner"]
        operator["Clearing Operator"]
    end

    subgraph switch_boundary [Payment Switch Sandbox - Java 25 / Spring Boot 4 / Modulith]
        direction TB
        auth_edge["Auth and Security Edge - API Key + Dual-Mode mTLS + HMAC"]
        payment_mod["Payment Intake and Idempotency Module"]
        ledger_mod["Double-Entry Ledger Module"]
        saf_mod["SAF Outbox Worker - SKIP LOCKED"]
        cb_mod["Callback Verification and Inbox Module"]
        recon_mod["EOD Clearing Reconciliation Module"]

        auth_edge --> payment_mod
        auth_edge --> cb_mod
        auth_edge --> recon_mod
        auth_edge --> saf_mod
        payment_mod --> ledger_mod
        cb_mod --> payment_mod
        cb_mod --> ledger_mod
        saf_mod --> payment_mod
        saf_mod --> ledger_mod
        recon_mod --> payment_mod
        recon_mod --> ledger_mod
    end

    subgraph data_plane [Persistence and File Drop]
        pg[("PostgreSQL 17 Primary - Flyway Managed")]
        sftp_drop["Local SFTP-Drop Directory - EOD CSVs"]
    end

    subgraph downstream_rail [Synthetic Downstream Rail]
        acquirer["WireMock Synthetic Acquirer"]
    end

    subgraph observability_profile [Optional Compose Observability Profile]
        jaeger["Jaeger OTLP Traces"]
        prom["Prometheus Metrics"]
        grafana["Grafana Dashboards"]
        prom --> grafana
    end

    merchant -->|"TB-1: HTTPS/HTTP + X-API-Key + Idempotency-Key"| auth_edge
    operator -->|"TB-2: X-API-Key OPERATOR"| auth_edge
    acquirer -->|"TB-3: Dual-Mode mTLS + HMAC-SHA256 + Nonce"| auth_edge

    payment_mod -->|"TB-5: JdbcClient ACID Tx"| pg
    ledger_mod -->|"SELECT FOR UPDATE"| pg
    saf_mod -->|"FOR UPDATE SKIP LOCKED"| pg
    cb_mod -->|"Inbox Unique Constraint"| pg
    recon_mod -->|"Batch Dedupe + Discrepancies"| pg
    recon_mod -->|"TB-6: Confined Path Read"| sftp_drop

    saf_mod -->|"TB-4: Outbound HTTP ACL - 2s/5s Timeouts"| acquirer

    switch_boundary -.->|"OTLP Spans"| jaeger
    prom -.->|"Scrape /actuator/prometheus"| switch_boundary
```

## Trust Boundaries Summary

- **TB-1 (Merchant API Edge)**: Server-side SHA-256 `X-API-Key` lookup resolves `merchant_id` and `MERCHANT` role; never trusts client-supplied merchant identifiers.
- **TB-2 (Operator Admin Edge)**: Enforces `OPERATOR` role and mandatory audit reason for DLQ replay and suspense resolution.
- **TB-3 (Acquirer Callback Edge)**: Dual-mode synthetic mTLS client identity + constant-time HMAC-SHA256 (`timestamp.nonce.rawBody`) + `+/- 300s` replay window + unique `provider_event_id`/`nonce` inbox.
- **TB-4 (Outbound Acquirer ACL)**: Executes strictly outside `@Transactional` with bounded timeouts (`2s` connect, `5s` read) and deterministic `X-Switch-Transfer-Id` idempotency header.
- **TB-5 (PostgreSQL Data Plane)**: Parameterized `JdbcClient` SQL, integer minor-unit `BIGINT` amounts, `CHECK`/`UNIQUE`/`RESTRICT` constraints, Flyway-only schema evolution.
- **TB-6 (EOD Clearing Drop Seam)**: Canonical path confinement inside configured drop directory, `10 MB` file cap, SHA-256 batch deduplication.

Back to [architecture index](README.md).
