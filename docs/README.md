# Payment Switch Sandbox Documentation

In-repo technical reference documentation versioned alongside code.

## Contents

- [Architecture docs](architecture/README.md): State lifecycles (`state-lifecycles.md`), system topology (`system-overview.md`), and end-to-end request flows (`request-flows.md`).
- [API contracts](api/README.md): Authoritative OpenAPI 3.1 contract (`api/openapi.yaml`) and RFC 7807 error schemas.
- [Data persistence](data/README.md): Physical PostgreSQL 17 `erDiagram`, constraints, locking rules, and Flyway migration plan (`data/schema.md`).
- [Security and compliance](security/README.md): Code-grounded STRIDE threat model (`security/stride-threat-model.md`) and Kenya DPA / PCI-DSS v4.0 / ISO 20022 control mapping (`security/control-mapping.md`).
- [Architecture Decision Records](adr/README.md): Decision-first ADRs (`0001` to `0003`).
