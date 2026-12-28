# Architecture Documentation

Canonical Mermaid diagrams and architecture artifacts for **Payment Switch Sandbox**.

## Contents

- [State lifecycles](state-lifecycles.md): Stage 4 `stateDiagram-v2` state machines and forbidden-transition tables for `PaymentTransfer`, `SafOutboxMessage`, and `ClearingBatch`.
- [System overview](system-overview.md): Stage 5 system topology and trust boundaries (`flowchart LR`).
- [Request flows](request-flows.md): Stage 6 end-to-end runtime flows (`sequenceDiagram`) for intake, SAF dispatch, signed callbacks, and EOD reconciliation.

Back to [docs index](../README.md).
