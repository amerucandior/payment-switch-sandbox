# ADR-0001: Modular Monolith on Java 25, Spring Boot 4, JdbcClient, and Flyway

We build Payment Switch Sandbox as a single Spring Modulith modular monolith on Java 25, Spring Boot 4.2.1, PostgreSQL 17, Flyway SQL migrations, and Spring `JdbcClient`, rather than using Hibernate/JPA or splitting into multiple microservices.

Financial ledger posting (`SELECT ... FOR UPDATE`), `FOR UPDATE SKIP LOCKED` Store-and-Forward polling, and append-only accounting invariants demand 100% transparent SQL without ORM lazy-loading, proxy mutability, or dirty-checking hazards. Explicit `JdbcClient` queries pair cleanly with immutable Java 25 `record` domain models and Flyway-owned constraints, while Spring Modulith `ApplicationModules.verify()` enforces strict package boundaries (`shared`, `ledger`, `payment`, `saf`, `callback`, `reconciliation`) at test time. Capacity math shows a single JVM + PostgreSQL primary sustains `250+ RPS` burst with `< 20%` database write saturation, making microservices unnecessary complexity for v1.

## Consequences

- Every lock, constraint, and SQL query is directly auditable in source code and versioned Flyway migrations.
- Repository adapters require explicit row mapping rather than derived ORM queries.
- Clean module boundaries allow extracting any bounded context later without rewriting domain invariants.
