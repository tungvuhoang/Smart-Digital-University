# Feature Specification — S2 Billing

**Status** · Ready for Project Owner implementation approval
**Baseline** · `ec0e054`, 2026-12-04, S0/S1 GO, T-001–T-043 PASS.
**Authority** · [SDD v2.0](../../docs/sdd/SDD-v2.0.md), [Constitution](../../.specify/memory/constitution.md), [S2 decisions](../../docs/adr/sdd-v2.0-s2-billing-decisions.md), [approved corrections](../../docs/adr/sdd-v2.0-corrections.md), [S1 acceptance](../../docs/runbooks/s1-acceptance.md).

## User Scenarios & Testing

### US1 — Student sees tuition drafts and cancellation effects (P1)

1. Given a frozen fee policy and a valid registration, when Billing receives the Enrollment event, then the student can read their own DRAFT and its exact lines, credits and VND amount. Finance can list invoices for the term.
2. Given an ACTIVE registration with a draft line, when the student cancels before closing, then Enrollment returns 204, decrements seats and credits once, emits one Cancel, and Billing reconciles the draft once. Cancel of the last active line leaves an empty zero-value DRAFT. Cancel-before-Create retains a tombstone and prevents stale resurrection.
3. Given a 24-credit DRAFT, when Create for a replacement 6-credit registration arrives before Cancel, then projection becomes 30, the last valid DRAFT remains intact, pending survives restart and is observable. Once Cancel arrives, projection returns to 24 and the full DRAFT matches the current registration IDs and amounts. Redelivery and stale events produce no duplicate effect.
4. For the student invoice list, confirmed absence of a Student identity mapping returns `404 RESOURCE_NOT_FOUND`. A mapped student without matching invoices receives an empty `200` page. Dependency unavailability or timeout returns `503 DEPENDENCY_UNAVAILABLE`. Existing authentication, role and ownership checks apply.

### US2 — Finance finalizes a closed term and can recover interruptions (P1)

1. Before authoritative CLOSED, finalization returns 409 TERM_NOT_CLOSED. A valid request returns 202 and the unique run for the closure, including concurrent or repeat requests. Finance can query persisted progress and failure.
2. A complete verified closure snapshot supplies exact registration rows. Equal totals with different registrations require replacement of lines. Positive payable invoices issue once. Existing drafts with no active rows become VOID with zero payable amount and empty lines. Empty snapshot with no drafts completes with zero invoices.
3. A partial download, invalid cursor, conflicting row or invalid snapshot cannot authorize issuance. Restart resumes durable progress. A crash after some invoices issue or are paid leaves their contents and issuance events intact. Late Enrollment events cannot change invoices after input verification.

### US3 — Finance records one simulated payment (P1)

1. A FINANCE_ADMIN submits an empty object and valid key for an ISSUED invoice. Billing returns 201 with PAID, the immutable payment ID and PENDING external sync. The amount comes from the invoice. Due date does not prevent payment.
2. DRAFT and VOID return 409 INVOICE_NOT_ISSUED. A different identity on a PAID invoice returns 409 PAYMENT_ALREADY_RECORDED. A successful same-key retry returns the original response after a lost response. Concurrent attempts create one payment and one event.
3. A missing key returns 400 MISSING_IDEMPOTENCY_KEY. A present empty, whitespace, forbidden-character or 129-character key returns 400 INVALID_REQUEST. Allowed 128-character keys and case-sensitive identities are verified. Client-provided payment amount or student ID is invalid.

### US4 — Operations can recover Billing messaging (P1)

1. Billing commits a valid mutation when RabbitMQ is down, retains its event and publishes after recovery. A publish-before-mark crash can repeat the identical event. Billing redelivery does not duplicate local effects.
2. A poison event or equal-version conflict leaves durable evidence and preserves business state. With database or quarantine unavailable, delivery remains recoverable and ACK waits for durable success. Missing bindings and reconciliation discrepancies are observable.

### Edge cases

Registration before term-opened, CLOSED before OPEN, late Create/Cancel on verified input, CANCELLED tombstones, pending projection during finalization, overdue ISSUED, VOID past due, duplicate/conflicting snapshot rows, closure-bound cursor, snapshot hash/count/credit failures, audit failure, competing payments and authorities unavailable. Test cases and sprint splits are in the [plan](plan.md) and [tasks](tasks.md).

## Requirements

### Functional requirements

| ID | Required outcome | Story |
|---|---|---|
| FR-001 | Consume the four Billing Enrollment events using full-state comparison by registration ID or term ID, stable event identity, durable quarantine and manual ACK after commit. Retain cancellation tombstones. Recover registration delivered before OPEN and never regress CLOSED to OPEN. | US1, US4 |
| FR-002 | Maintain one DRAFT per student-term when required, with exact immutable frozen fee inputs and checked credits/VND math. Implement S2-B01 without exposing an invalid or partial update. Record durable and observable pending, reconcile the entire DRAFT once valid, and honor the VERIFIED barrier. | US1, US2 |
| FR-003 | Authorize finalization using Enrollment's authoritative closure and frozen fee policy. Persist one run per term and closure, return 202 for the same valid run, and expose durable status. | US2 |
| FR-004 | Load the immutable snapshot using its closure and cursor. Persist pages idempotently and verify exact count, canonical hash and invariants before freezing input and creating the student work set. | US2 |
| FR-005 | Reconcile exact final lines and issue or void under the SDD state machine. Include NO_INVOICE and empty closures, keep issued financial fields immutable, audit mutations and resume unfinished work without repeated issuance. | US2 |
| FR-006 | Record and replay simulated payment under SDD §§14–16 and S2-B02. Enforce payment uniqueness and atomic PAID, payment, outbox, response and audit. | US3 |
| FR-007 | Expose the canonical Student and Finance invoice lists and internal invoice ownership with correct role, service scope, ownership, filtering, pagination and failure behavior. | US1, US2, US3 |
| FR-008 | Publish InvoiceIssued.v1 and PaymentRecorded.v1 from the transactional Billing outbox with confirmed, fenced, recoverable at-least-once delivery. Keep archive and verified replay. | US2, US3, US4 |
| FR-009 | Preserve S1 fee-policy and Enrollment behavior, enforce Billing-only database access, and provide durable audit, application-derived metrics and operational recovery for Billing. | US1–US4 |

### Key entities

Student-term DRAFT and its invoice lines, frozen fee policy, enrollment projection and tombstones, pending draft reconciliation marker, term state and immutable closure, durable finalization run, verified snapshot rows and per-student outcomes, immutable payment, inbox/outbox, idempotency record and audit. See [SDD §§10.7, 10.11–14](../../docs/sdd/SDD-v2.0.md#107-billing_db).

## Success Criteria

- **SC-001** · AT-08 full flow and Billing AT-69/139/140 pass. S2-B01 cases demonstrate 24 → 30 → 24 in projection, unchanged valid DRAFT while pending, subsequent exact reconciliation and a 24-credit maximum on every committed invoice.
- **SC-002** · AT-10 and applicable Billing finalization cases pass, including empty closure, conflicting and interrupted pages, late events, stable terminal invoices and crash resumption.
- **SC-003** · AT-11 and applicable Billing payment cases pass, including key boundaries, concurrent payment and original successful replay. One payment and one PaymentRecorded per paid invoice.
- **SC-004** · AT-12/13 Billing assertions and Billing messaging cases pass with recovery of stable events, no partial effects, and operational evidence.
- **SC-005** · S2 contract, schema, security and migration checks pass with no skipped required tests or open P0/P1. Role and authority failures have explicit assertions.

## Assumptions and scope

S1 supplies frozen fee policy and fee snapshot evidence, immutable section/closure, and stable snapshot count/hash/cursor. S2 covers the Billing REST and event surfaces in the [canonical contracts](../../contracts/openapi/billing-v1.yaml). The public Accounting sync-status endpoint, Camel delivery and external ledger assertions belong to S3. Analytics alert resolution for AT-59 and alert absence for AT-144 belong to S4. Whole-system restore and release checks remain assigned by the SDD roadmap.
