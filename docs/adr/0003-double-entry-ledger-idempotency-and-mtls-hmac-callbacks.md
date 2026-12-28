# ADR-0003: Double-Entry Integer-Cent Ledger, Payload-Bound Idempotency, and Dual-Mode mTLS + HMAC Callbacks

We enforce financial and callback integrity through four coupled primitives: (1) an immutable append-only double-entry ledger storing integer minor units (`BIGINT` cents + ISO 4217 allowlist `KES`/`USD`/`EUR`), (2) merchant-scoped idempotency records bound to a canonical SHA-256 request payload hash, (3) dual-mode synthetic mTLS identity verification layered with constant-time HMAC-SHA256 + `+/- 300s` replay window + unique inbox nonces, and (4) automatic compensating reversal on explicit `DECLINED` versus `SUSPENSE_HOLD` on `DEAD_LETTERED` timeouts.

Mutable balance columns and floating-point arithmetic cause penny drift and destroy audit trails; key-only idempotency silently ignores tampered retries; and webhooks without cryptographic origin binding and replay windows allow forged or double settlement. Supporting both a real local synthetic CA/PKCS12 mTLS Spring profile (`mtls` + cert-generation script) and a fail-closed verified proxy-header mode (`proxy-header` with non-empty allowed fingerprint/subject config) proves real X.509 mutual TLS while keeping Testcontainers and `k6` runs fast and deterministic.

## Consequences

- Zero floating-point monetary types exist anywhere in code or SQL (`sum(debits) == sum(credits)` per journal entry).
- Concurrent merchant submissions lock Merchant Operating accounts in deterministic ID order (`SELECT ... FOR UPDATE`), preventing overdrafts under high contention.
- Ambiguous downstream timeouts (`DEAD_LETTERED`) never auto-refund blindly, eliminating double-refund exposure if the acquirer actually settled after timing out; EOD clearing reconciliation or explicit operator resolution closes `SUSPENSE_HOLD` safely.
