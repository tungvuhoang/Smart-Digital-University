# ADR-07 supplement — S2 Billing decisions

**Accepted** · 2026-12-04 · Decision owner SDU Project Owner

These decisions apply to Billing S2 under ADR-04, ADR-05 and ADR-07 and preserve NV-03, NV-08–11 and NV-16–19. The Project Owner approved sprint preparation and the original batch boundaries. On 2026-12-05 the Project Owner split Batch 3 into 3A (T-052–T-053) and 3B (T-054–T-055). Each execution batch requires its own instruction and root gate under the [Fast-track Development ADR](adr-fast-track-development.md).

## S2-B01 — Out-of-order enrollment events

A valid Cancel and a valid Create for different registrations may arrive in the reverse of their Enrollment commit order. Billing may store a student-term projection whose ACTIVE credits temporarily exceed 24. Enrollment and invoice credit limits stay at 24.

Record the inbox outcome, accepted full-state projection and durable student-term reconciliation marker in one Billing transaction. ACK after commit. Preserve the latest valid DRAFT in full, including its lines, totals and amount, or preserve its absence. Do not truncate the input, partially apply a draft change, quarantine the event, or keep retrying it solely because the temporary projected sum exceeds 24. The marker survives restart and has operational visibility and alerting. A pending DRAFT is the last valid draft and must not be described as current with the projection.

Once incoming events restore a valid projected set, rebuild the complete student-term DRAFT and resolve pending atomically. Keep existing inbox identity/version checks, cancellation tombstones and Billing lock order. Snapshot verification supersedes pending draft reconciliation. Finalization uses exclusively the verified, invariant-valid final snapshot and the frozen fee policy. After verification, late events may update inbox and projection and create discrepancy evidence. They cannot change invoice lines, totals or amount.

Verification includes 24 → 30 → 24 on delivery of Create before Cancel, Cancel-before-Create, duplicate and stale delivery, crash/restart while pending, finalization while pending, late delivery after VERIFIED, and a persistent invoice limit of 24.

## S2-B02 — Payment Idempotency-Key

The canonical Billing OpenAPI requires a case-sensitive `Idempotency-Key` header on simulated payment, with pattern `^[A-Za-z0-9\_.:-]{1,128}$` per SDD §14.1. Check missing, empty, whitespace, invalid characters and lengths 128 and 129. Preserve the existing error registry, identity, canonical request hash, transaction, successful replay and retention rules.

## S2-B03 — Student invoice-list identity outcomes

**Accepted** · 2026-12-05 · Decision owner SDU Project Owner

`GET /api/v1/invoices/me` resolves the authenticated Student's identity with the existing Student authority. When Student confirms that the verified issuer and subject have no identity mapping, Billing returns `404 RESOURCE_NOT_FOUND`. A mapped student with no matching invoices receives `200` with an empty page. An unavailable or timed-out dependency returns `503 DEPENDENCY_UNAVAILABLE`.

The existing authentication and role checks determine `401` and `403`. Billing uses only the authoritative student ID to read its own invoice storage. Responses must avoid disclosure of other students' identities or invoices.

## Traceability

- [SDD v2.0](../sdd/SDD-v2.0.md) §§10.7, 14, 15, 16.9, 20 and 32
- [Canonical Billing OpenAPI](../../contracts/openapi/billing-v1.yaml)
- [S2 specification](../../specs/001-s2-billing/spec.md), [plan](../../specs/001-s2-billing/plan.md), [tasks](../../specs/001-s2-billing/tasks.md)
