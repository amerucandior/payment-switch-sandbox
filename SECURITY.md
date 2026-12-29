# Security Policy

## Scope and Synthetic-Data Notice

**Payment Switch Sandbox** is a public, 100% synthetic-data reference implementation built to demonstrate payment-switch concurrency, Store-and-Forward (SAF) resilience, dual-mode synthetic mTLS + HMAC-SHA256 callback verification, End-of-Day (EOD) clearing reconciliation, and software supply-chain hygiene.

- **Not for production financial processing**: Do not deploy this repository directly against live card networks, real bank accounts, live merchant PII, or production settlement rails.
- **Zero live credentials or proprietary data**: Every API key, merchant record, X.509 certificate, HMAC secret, and clearing CSV in this repository is synthetic test data. Never open issues or pull requests containing real credentials, PANs, or customer data.

## Supported Versions

Security fixes and dependency updates apply to the latest commit on the `main` branch only.

| Version / Branch | Supported |
|---|---|
| `main` (latest) | Yes |
| Older commits / forks | No |

## Reporting a Vulnerability

If you discover a security flaw in the application code, SQL constraints, container build, or CI configuration:

1. **Private report first**: Use GitHub Private Vulnerability Reporting (Security Advisories) on `https://github.com/amerucandior/payment-switch-sandbox/security/advisories/new` instead of opening a public issue.
2. **What to include**:
   - Affected component, file path, and commit SHA.
   - Minimal reproduction steps or negative test case.
   - Impact assessment (for example bypass of idempotency, cross-merchant IDOR, callback replay, ledger imbalance, path traversal, or container privilege escalation).
3. **Response targets (best-effort personal maintainer SLA)**:
   - Initial acknowledgment: within `3 business days`.
   - Triage and remediation plan: within `7 business days`.
   - Fix and advisory disclosure: coordinated once a regression test verifies the patch.

## Security Architecture and Verification

- **STRIDE Threat Model and Residual Risks**: [docs/security/stride-threat-model.md](docs/security/stride-threat-model.md)
- **Compliance and Traceability Control Mapping**: [docs/security/control-mapping.md](docs/security/control-mapping.md)
- **Architecture Decision Records**: [docs/adr/0003-double-entry-ledger-idempotency-and-mtls-hmac-callbacks.md](docs/adr/0003-double-entry-ledger-idempotency-and-mtls-hmac-callbacks.md)
- **Software Bill of Materials (SBOM)**: Generate a CycloneDX JSON SBOM locally at `target/bom.json` via:

```bash
./mvnw -B package -DskipTests
```

## Credential, Key, and Certificate Rotation Expectations

Anyone adapting patterns from this reference architecture for a real deployment must enforce the following operational controls (several are intentionally out of scope for the local sandbox and tracked as residual risks):

| Secret / Credential | Sandbox Implementation | Production Requirement |
|---|---|---|
| Merchant and Operator `X-API-Key` | Stored as SHA-256 hex digest (`api_keys.key_sha256`, `V1`) with `active` boolean flag; dev seed disabled by default (`SWITCH_SEED_ENABLED=false`) | Store in an external secret manager, enforce expiration (`expires_at`) and automated rotation every 90 days, and audit key issuance/revocation |
| Acquirer Callback HMAC Secret (`SWITCH_CALLBACK_HMAC_SECRET`) | Fail-fast `@Size(min = 32)` startup check (`SwitchProperties`); constant-time `MessageDigest.isEqual` over `timestamp.nonce.rawBody` | Support dual-key overlap windows (active + previous key ID) to rotate 256-bit+ secrets with zero callback downtime |
| Synthetic mTLS Keystore and Truststore | Ephemeral local CA generated on demand by `scripts/gen-synthetic-mtls.sh` into gitignored `./certs` (`--spring.profiles.active=mtls`) | Issue short-lived X.509 client/server certificates from an enterprise PKI/HSM with CRL/OCSP revocation checking and automated renewal |
| PostgreSQL Credentials | Local Compose `.env` overrides; never baked into `Dockerfile` | Short-lived dynamic database credentials (Vault/IAM auth) over TLS (`sslmode=verify-full`) with least-privilege runtime DB role (no DDL grants) |
| Container Base Images and CI Actions | Multi-stage Dockerfile and `compose.yaml` pinned by SHA256 digest; GitHub Actions pinned by 40-char commit SHA; Dependabot enabled | Enforce signed OCI image verification (Cosign/Sigstore), SLSA provenance attestation, and mandatory Trivy Critical/High gate before promotion |
