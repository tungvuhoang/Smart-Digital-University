# Tasks — S2 Billing

**Inputs** · [Spec](spec.md), [plan](plan.md), [S2 ADR](../../docs/adr/sdd-v2.0-s2-billing-decisions.md), [SDD](../../docs/sdd/SDD-v2.0.md), [canonical contracts](../../contracts/), [S1 acceptance](../../docs/runbooks/s1-acceptance.md).
**Status** · Batches 1, 2, 3A and 3B verified. Execution requires a separate Project Owner instruction for each batch.

## Execution and gates

Use sequential AGENTS.md and [Fast-track](../../docs/adr/adr-fast-track-development.md) rules. A predecessor in an authorized batch may satisfy the next task after targeted PASS, unless explicitly required to be fully verified. Earlier batches require full PASS. Undertake test-first red/green where applicable. For every task run applicable targeted tests and relevant module suite plus the real PostgreSQL/RabbitMQ Testcontainers gate, including foundation smoke for docs/config. Use full verification if existing guards do not permit a valid targeted run. Use actual Keycloak for security tests. Run `docker compose -f infra/compose/compose.yaml config --quiet` plus applicable real Compose smoke for Compose changes. Web build gates apply if the task touches web, which has no planned S2 changes.

At each batch end run `.\mvnw.cmd -B -ntp clean verify`. The S2 acceptance task also requires prior tasks fully verified, so verify T-059–T-060 before starting T-061 and run the final root gate with T-061. Stop on fail, timeout or skip and repair before continuing. Record separate evidence in `docs/runbooks/task-evidence.md` with task ID, diff, exact commands/exit codes/counts, AT IDs, environment and errors. Use `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING` when applicable. Mark boxes only after all applicable gates including root. Report and stop at each approved boundary.

## Target paths

Paths below use `services/billing/src/main/java/vn/sdu/billing/` for Java package paths such as `application/` and `adapters/`. Billing `*IT` names are planned files in `services/billing/src/test/java/vn/sdu/billing/` with the matching package. Full-stack `*IT` and gate tests live in `tests/infrastructure/src/test/java/vn/sdu/infrastructure/`. Add service migrations under `services/billing/src/main/resources/db/migration/` and reference equivalents under `reference-migrations/billing/` where required by the test harness. Existing migration files are immutable. Planned test class names identify the required oracle and may be integrated into equivalent existing suites with recorded traceability.

## Batch 1 — Inbox, projection and DRAFT (US1, US4)

- [x] T-044 [US1] Add the additive Billing migration for inbox ordering/fingerprints, term state, projection/tombstones, invoices/lines and durable reconciliation pending. Use the migration paths above and `BillingDraftSchemaIT`. AC fresh and V1-upgrade Flyway validation, frozen V1 fee/audit behavior, Billing runtime grants and cross-DB denial, student-term and line uniqueness, line arithmetic and invoice 0–24 cap independently of projection. Depends on verified S1 T-043.
- [x] T-045 [US1] Add the four contract-bound listeners and term/registration projection handling in `adapters/messaging/` and `adapters/persistence/`, with `BillingInboxIT`. AC durable projection and lifecycle recovery before OPEN, CLOSED head monotonic, Cancel-before-Create, full-envelope duplicates and stale/equal-version fingerprints, poison/quarantine, fail-before-commit rollback, redelivery and ACK-after-commit. Test valid early events, concurrent same aggregate and unavailable authority/DB. Depends on T-044.
- [x] T-046 [US1] Implement checked draft reconciliation and S2-B01 in `application/` and `adapters/persistence/`, in the real inbox transaction. `BillingDraftIT` asserts exact lines and amount, frozen policy, empty last-cancel draft, no payable invoice on cancel-before-create, and 24 → 30 → 24 using two distinct registration identities. Assert intact lines/totals/amount while pending, a durable and observable marker through restart, exact full replacement on recovery, no duplicate/stale effects and no invoice >24. No quarantine, retry or ACK-before-commit for temporary 30. Depends on T-045.
- [x] T-047 [US1] Implement canonical Student and Finance reads through `api/`, `security/BillingSecurity.java`, `adapters/http/` and `adapters/persistence/`. `BillingReadIT` checks authenticated identity, filters, pagination, authoritative absence/unavailability and DRAFT representations. Drive AT-08 full flow in `BillingCancellationIT` through real Enrollment cancellation and RabbitMQ to Billing, including retry, 204, one seat/credit decrement, one Cancel and one exact draft effect. Depends on T-046.

## Batch 2 — Durable run and verified input (US2)

- [x] T-048 [US2] Add additive run, snapshot and student-outcome persistence and migration integrity tests in `BillingFinalizationSchemaIT`. Test uniqueness by term and closure, closure-keyed rows, cursor/count constraints, immutable verified input enforcement and least privileges. Depends on Batch 1 PASS.
- [x] T-049 [US2] Implement canonical finalization POST/status with `api/`, `application/`, `security/BillingSecurity.java` and `adapters/http/`. `BillingFinalizationRequestIT` asserts authoritative CLOSED and matching frozen fee-policy ID/due date, conflict and unavailable-dependency mapping, atomic audit, 202 with durable run, concurrent same closure, exact status shape and no synchronous issuance. Depends on T-048.
- [x] T-050 [US2] Implement claim, fenced resumable page load and exact verification in `application/`, `adapters/http/` and `adapters/persistence/`. `BillingSnapshotIT` covers wrong closure/cursor, repeated identical and conflicting rows, invalid count/hash/order/credits, empty digest, persisted checkpoint restart, stale claims and no issuance or VERIFIED on partial input. Exercise the real S1 snapshot endpoint and controlled response faults. Depends on T-049.
- [x] T-051 [US2] Implement atomic freeze, durable student union and late-event barrier in `application/`, `adapters/messaging/` and `adapters/persistence/`. `BillingInputFreezeIT` covers valid freeze with pending, union of snapshot students and existing drafts, no duplicate work after retry, historical evidence, late Create/Cancel and a deterministic event/freeze race. Assert term lock, no projection-driven draft change once VERIFIED and discrepancy evidence. Depends on T-050.

## Batch 3A — Outbox, reconciliation and issuance (US2, US4)

- [x] T-052 [US4] Add Billing outbox migration, publisher and topology/readiness checks in `adapters/messaging/` and `src/main/resources/application.yaml` within Billing. `BillingOutboxIT` verifies archive, confirm/mandatory return, binding drift, timeout, lease reclaim and stale confirm fencing using real RabbitMQ. Preserve existing queue definitions and semantics. Depends on Batch 2 PASS.
- [x] T-053 [US2] Implement exact per-student reconciliation, VOID/NO_INVOICE/ISSUED, immutable issued fields and atomic InvoiceIssued with outcome/audit in `application/`, `adapters/persistence/` and additive migrations as required. `BillingIssuanceIT` asserts matching row contents, equal totals with different IDs, correct money, last-cancel VOID, finalization with pending, race with inbox under term lock, no event for VOID and rollback of all effects on audit/outbox failure. Depends on T-052.
## Batch 3B — Finalization and messaging recovery (US2, US4)

Requires Batch 3A PASS and a separate Project Owner execution instruction.

- [x] T-054 [US2] Implement durable progress, failure and completion in `application/` and `adapters/persistence/`. Verify restart after a committed subset, lease fencing, retry/backoff on the same run, audited remediation process for nonretryable failures and complete/empty SUCCESS with `BillingFinalizationRecoveryIT` and `docs/runbooks/core-messaging-recovery.md`. Depends on T-053.
- [x] T-055 [US4] Exercise Billing publication and redelivery through `BillingMessagingRecoveryIT` in the infrastructure suite. Assert an issuance commits during broker outage, event ID/body retained and replayed after recovery, positive-confirm crash before mark allows stable duplicates, and Enrollment redelivery leaves Billing local effects idempotent. Include durable volume restart, missing-binding archive recovery and scoped app-derived metrics. Depends on T-054.

## Batch 4 — Payment and invoice ownership (US3)

- [x] T-056 [US3] Add additive payments and idempotency storage with immutable payment, unique invoice FK, response retention and deferred completeness tests in `BillingPaymentSchemaIT`. Verify issuer/subject/method/concrete path/key identity and rollback/reclaim of incomplete claims. Depends on Batch 3 PASS.
- [x] T-057 [US3] Implement payment command and HTTP contract in `api/`, `application/`, `security/BillingSecurity.java` and `adapters/persistence/`. Extend `OpenApiContractTest.java` for missing required header metadata, empty/whitespace/forbidden input, valid 128 and invalid 129, and case sensitivity as an identity property. `BillingPaymentIT` asserts error codes, role, exact original response on lost-response retry, bounded same-key wait, distinct-key race, payment after due date, immutable invoice fields and transactional rollback on audit/outbox failures. Assert PaymentRecorded body, idempotency and broker-recovery behavior, and restart of finalization after a previously issued invoice is PAID. Depends on T-056.
- [x] T-058 [US3] Implement service-only InvoiceOwnership in `api/`, `security/BillingSecurity.java` and `adapters/persistence/`. `BillingOwnershipIT` checks authoritative invoice value, timestamps, payment ID nullability and rejection of forged, wrong-audience, wrong-scope, user and wrong-client tokens. Own DB only. Depends on T-057.

## Batch 5 — Acceptance and handoff

- [x] T-059 Wire the canonical public Billing routes and runtime configuration under `apps/gateway/src/main/java/vn/sdu/gateway/security/` and `infra/compose/compose.yaml` where required. `BillingGatewayIT` verifies real Keycloak, all approved public routes, internal route deny, correlation, input limits, ownership, no mutation retry and real running Billing endpoints. Preserve S1 route checks. Compose config and real smoke required. Depends on Batch 4 PASS.
- [x] T-060 Complete the S2 acceptance matrix using `BillingAcceptanceIT`, `docs/runbooks/core-messaging-recovery.md` and `docs/runbooks/task-evidence.md`. Execute the complete Billing flow, S2-B01 pending age alert/clear, application-derived audit and outbox metrics, broker-loss availability, DB isolation and all required AT oracles. Assert live closure and Billing snapshot reconciliation, not fixture-only invoice success. Keep explicit downstream deferrals. Depends on T-059.
- [x] T-061 Close the sprint with `S2GateTest.java`, root report guard wiring in `tests/infrastructure/pom.xml` and an S2 acceptance handoff in `docs/runbooks/s2-acceptance.md`. Require T-044–T-060 fully verified before starting. Run final clean root verify and confirm mandatory reports, zero skips/failures and no P0/P1. Record per-AT evidence and GO/NO-GO. Stop at handoff. Depends on verified T-060 and all previous verified tasks.

## Acceptance matrix

| Requirement and success criteria | Tasks | SDU AT and additional mandatory oracle |
|---|---|---|
| FR-001, FR-002 · SC-001 | T-044–T-047, T-051, T-060 | AT-08 full, AT-69, AT-139, AT-140. S2-B01 cases in T-046, T-051 and T-053 cover all decision-specific scenarios, including full reconciliation and invoice cap. AT-56/133 inherited frozen-policy behavior. |
| FR-003, FR-004 · SC-002 | T-048–T-051, T-060 | AT-10 prerequisite, AT-48, AT-53, AT-129–131. Actual CLOSED/read barrier, cursor/closure binding, verification before freeze and recovery. |
| FR-002, FR-005 · SC-002 | T-051, T-053–T-054, T-057, T-060 | AT-10 completion, AT-49–52, AT-57, AT-60, AT-127–128, AT-155. AT-144 Billing part verifies terminal zero-payable VOID beyond due date. S4 owns alert absence. |
| FR-006 · SC-003 | T-056–T-057, T-060 | AT-11, AT-54–55, AT-58–59 payment part. S2-B02 validation and exact replay. AT-59 overdue-alert resolution in S4 and AT-158 actual Accounting outage in S3. |
| FR-008, FR-001 · SC-004 | T-045, T-052, T-055, T-057, T-060 | AT-12 Billing core/outbox, AT-13 Billing consumer and repeat publication. Billing coverage for AT-61–68, AT-70–76, AT-148–149, AT-156–157 and AT-159 with retained stable IDs and post-commit ACK. Camel portion of AT-13 deferred to S3. |
| FR-007, FR-009 · SC-005 | T-044, T-047, T-049, T-053, T-056–T-061 | Billing-relevant AT-22–23, AT-98–99, AT-102, AT-109–110 and AT-145. Verify contract and migration validation, trusted audits and bare DB failure without false success, operational pending/issuance health and S1 regressions. |

## Batch dependencies

`S1/T-043 PASS → Batch 1 (T-044–047) → Batch 2 (T-048–051) → Batch 3A (T-052–053) → Batch 3B (T-054–055) → Batch 4 (T-056–058) → Batch 5 (T-059–061)`. Each arrow between batches requires a successful root gate and a new owner instruction. Batch 3 PASS requires both Batch 3A and Batch 3B PASS.

Implementation starts only after owner approval. Approval of this package records scope and prerequisites. Runtime gate results are recorded during implementation.
