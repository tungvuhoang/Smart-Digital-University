# SDU Constitution

Version: 2.4.0 | Ratified: 2026-11-26 (SDD v2.0 design approval) | Last amended: 2026-12-12

## Principles — Non-negotiable

### I. Architecture (ADR-01–ADR-10 frozen)
| ADR | Binding decision |
|---|---|
| ADR-01 | Exactly Student, Catalog, Enrollment, Billing, Analytics domain services; Camel integration only. |
| ADR-02 | REST for authoritative synchronous queries/commands, RabbitMQ for events; ESB not universal proxy. |
| ADR-03 | Camel Spring Boot handles routing, mapping, protocol mediation, durable tasks, retry/replay/reconciliation; never core mutation. |
| ADR-04 | Database per service; independent credentials and migrations; no cross-DB JOIN/FK/access or shared persistence entity. |
| ADR-05 | Transactional outbox/inbox, correlated publisher confirms + mandatory returns, persistent events, durable quorum queues, manual ACK, at-least-once not exactly-once. |
| ADR-06 | Freeze at PUBLISHED; immutable manifest and Enrollment-owned snapshots, term lifecycle, seats, credits and pair version. |
| ADR-07 | Draft before closing; issue only after closing barrier + verified final snapshot; pay ISSUED only; no refund. |
| ADR-08 | Actual Moodle test instance; independent WSDL/XSD SOAP simulator with own ledger; no claim of actual ERP. |
| ADR-09 | Explainable rule-based Analytics: LOW_CREDITS, OVERDUE_PAYMENT, INTEGRATION_FAILURE; no AI/ML. |
| ADR-10 | Single-node Docker Compose, persistent volumes, reproducible bootstrap/recovery; no HA/zero downtime claims. |

The ADR-04 supplement (`docs/adr/adr-04-keycloak-schema-migration.md`) requires Flyway for SDU application databases and grants a sole exception to `keycloak_db`. Use the pinned Keycloak Liquibase migrations in a separate step with `keycloak_migration`. The normal server uses migration strategy `validate` with `keycloak_runtime`, limited to CONNECT, USAGE and necessary DML. Runtime has no ownership, DDL or cross-database access.

### II. Business invariants (NV-01–NV-24 frozen)
| ID | Mandatory rule |
|---|---|
| NV-01 | 0 <= usedSeats <= capacity; equals ACTIVE registration count. |
| NV-02 | At most one ACTIVE per student/section and student/course/term; courseId authoritative. |
| NV-03 | 0 <= activeCredits <= 24; equals ACTIVE credits sum. Fixed limit requires baseline and migration revision. |
| NV-04 | No weekly slot overlap within same term; same ISO weekday and a.start < b.end AND b.start < a.end; adjacent allowed. |
| NV-05 | ACTIVE eligibility evidence at decision no older than 5s; not commit-time distributed eligibility; no automatic cancellation; INACTIVE can cancel. |
| NV-06 | OPEN and openAt <= DB decisionTime < closeAt; after locks, clock_timestamp(); admitted commit may finish after closeAt; barrier includes it. |
| NV-07 | PUBLISHED section immutable including course metadata snapshot, capacity/credits/schedule; prepared term window and manifest immutable. |
| NV-08 | Issue only with CLOSED, closureId, verified complete final snapshot, frozen fee policy, exact reconciliation. |
| NV-09 | One payment per ISSUED invoice; payment, PAID transition and outbox same TX. |
| NV-10 | No cancel after closing, no refund, issued invoice immutable, no reopen. |
| NV-11 | Duplicate effects forbidden; stale versions never overwrite; conflicting equal versions quarantine. |
| NV-12 | External Moodle/Accounting failure cannot rollback core committed state. |
| NV-13 | READY requires manifest, all exact snapshot hashes, ledgers, frozen fee evidence, valid window. |
| NV-14 | Close exclusive term lock waits for registration shared term locks to finish. |
| NV-15 | Seat and credit counters equal authoritative active rows after each successful write TX. |
| NV-16 | ISSUED/PAID invoice student, term, closure, fee policy, lines, credits, amount, dueAt immutable. |
| NV-17 | Same successful idempotency identity + hash returns original result with no duplicate effect. |
| NV-18 | Domain mutation and outbox commit or rollback together. |
| NV-19 | Inbox and all local consumer effects commit or rollback together; ACK only after commit. |
| NV-20 | Moodle ordering by studentId/sectionId enrollmentPairVersion; never compare versions of distinct registrations. |
| NV-21 | One paymentId represents exactly one immutable payload; conflicts rejected. |
| NV-22 | External sync failure does not change ACTIVE/CANCELLED, ISSUED/PAID/VOID, or payment amount. |
| NV-23 | Obsolete integration task cannot be replayed as new business command. |
| NV-24 | CLOSED term has no create/cancel; final snapshot and closureId immutable. |

### III. State machines (closed-world transitions)
- Catalog preparation: DRAFT → PREPARING → PREPARED. No rollback to DRAFT. Retry same durable job/manifest. Failure remains observable.
- Enrollment term: PREPARING → READY → OPEN → CLOSED; READY → CLOSED only at/after closeAt without opening; PREPARING after deadline may recover to READY then close, never open. No early close, no reopen. OPEN only in window.
- Section: DRAFT → PUBLISHED; derived PUBLISHED → OPEN → CLOSED or PUBLISHED → CLOSED. Metadata frozen at PUBLISHED; no independent registration window.
- Registration: new → ACTIVE → CANCELLED terminal; re-enroll new ID and monotonic pair version.
- Fee policy: DRAFT → FROZEN terminal; default 450000 VND/credit if no configured policy at freeze.
- Invoice: new → DRAFT → ISSUED → PAID or DRAFT → VOID; VOID and PAID terminal. Zero payable invoice cannot issue.
- IntegrationTask: PENDING/RETRYING → PROCESSING → RETRYING/SUCCESS/FAILED/FAILED_NONRETRYABLE/SUPERSEDED; PROCESSING → PENDING only expired lease; PENDING/RETRYING/FAILED/FAILED_NONRETRYABLE → SUPERSEDED when stale; FAILED/FAILED_NONRETRYABLE → PENDING only audited eligible replay; SUCCESS → PENDING only verified drift and latest version. FAILED → SUCCESS only for Moodle or Accounting after authoritative matching read-back at the current desired version under an active lease and claimToken. Persist task, target status/version, status event and audit atomically. Preserve prior failure evidence, attempts, totalAttempts and retryCycle. This transition authorizes no mutation or new retry cycle. FAILED → FAILED_NONRETRYABLE is permitted only for definitive, identity-verified Accounting conflicts on the current version under the same completion fence and atomic writes, with a recorded integrity incident and unchanged history and counters. Replay requires verified corrected preconditions and the authorized idempotent audit protocol. Historical SUCCESS is retained when a new desired version arrives. Stale tasks cannot mutate remotely or update latest status, and only the latest successful version is eligible for the verified drift transition.
- Finalization: PENDING → LOADING_SNAPSHOT → SNAPSHOT_VERIFIED → PROCESSING → SUCCESS; LOADING_SNAPSHOT/PROCESSING → FAILED_RETRYABLE or FAILED_NONRETRYABLE; FAILED_RETRYABLE → PENDING; FAILED_NONRETRYABLE requires approved audited remediation before resuming same run; SUCCESS terminal.
- Outbox: PENDING → PUBLISHING → PUBLISHED; failures/expired lease return PENDING. Event immutable. Alert: OPEN ↔ RESOLVED via rule evaluation with evidence, no duplicate business key.

### IV. Concurrency and consistency
READ COMMITTED; idempotency → term FOR SHARE → student_term_state FOR UPDATE → seat_ledger FOR UPDATE → enrollment_pair_state → registration; initialize missing rows atomically, close FOR UPDATE, no network under locks. Counter integrity, partial unique, NOT NULL, FK local, CHECK, version and exact snapshot hash all mandatory. No weakening for performance. Atomic claim/response, stable event IDs, archive, quarantine, retry fencing. Remote synchronization independent and eventually converges only under documented recovery assumptions.

### V. Contract first, security, observability
REST OpenAPI 3.1, events AsyncAPI 3 + JSON Schema 2020-12, SOAP WSDL 1.1/XSD 1.0; no undocumented endpoint/event/rule. Java 21, Spring Boot BOM, Flyway, PostgreSQL, quorum queues; exact versions/digests S0. JWT verification per service, PKCE, client credentials + scopes, owner checks, least privilege, no client identity headers, secret masking, XXE/SSRF defenses. Durable audit, readiness separates external dependency health; core available when broker/ESB down and required dependencies healthy.

### VI. Verification and delivery
JUnit 5 + Testcontainers PostgreSQL/RabbitMQ; real Keycloak security checks; real Moodle/independent SOAP for their acceptance gates; deterministic latch/barrier race tests, fault injection and data assertions. No H2 substitution; no disabled/skipped/fabricated test results. 50 concurrent healthy p95 < 2s; 100 last-seat exact one; >=95% healthy integration SUCCESS <60s; report hardware and failures. Sequential tasks per AGENTS; no S1 until S0 gate; S2/S3 effects deferred explicitly, not claimed tested. Release requires applicable AT-01–160, contracts, migrations, security, performance, recovery, docs, no open P0/P1.

Every task must retain test-first execution, targeted tests, relevant module verification and real infrastructure checks. Use full verification when the existing quality gate cannot validate a targeted run. Test assertions and quality gates remain mandatory.

The Project Owner approved Fast-track Development on 2026-12-03 as a governance amendment, recorded in `docs/adr/adr-fast-track-development.md`. Each owner-designated batch requires a separate execution instruction. Execute tasks in dependency order, one at a time. Read relevant normative sources once for the batch and supplement that reading as needed. A task with a successful targeted gate may record `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING` and satisfy a dependency for the next task in the same authorized batch, subject to any explicit verified-completion prerequisite. Full PASS and completion checkboxes require all acceptance criteria and applicable gates, including root verification.

Run root clean verification at the end of each authorized batch and for tasks executed individually. Preserve earlier verification required by an explicit prerequisite, a task-specific gate or a sprint gate. Record evidence for each task and reference the applicable shared root run where appropriate. A failed targeted or root gate halts progress until corrected and reverified. Specification conflict stop rules, scope boundaries and sprint authorization remain mandatory.

## Governance
The Project Owner ratified C-01–C-15 and the companion S0/S1 contract, audit and observability decisions on 2026-11-26. The approval record at `docs/adr/sdd-v2.0-corrections.md` maps these decisions to the frozen architecture and business invariants. SDD §32 defines the exact twelve event schema filenames, identities and reference matching required at the S0 gate.

Successful idempotent commands persist resource ID, canonical request hash, original status, body and stable headers atomically with the local effect. A deferred constraint prevents committing incomplete claims. Successful mandatory audits commit with the local effect. Audit insertion failure rolls back that local effect. Durable rejection audit follows rollback when the database is available. Actor identity comes from verified authentication or trusted scheduler configuration with correlation across service boundaries. S1 gate evidence includes the application-derived metrics and alert specified in T-026–T-043.

SDD v2.0, this constitution and approved contracts are normative together. Conflicts block the affected task. Amendment requires explicit Project Owner approval, a recorded ADR/FD decision, updates to impacted sources and re-review before implementation. Architecture and business changes require corresponding SRS/SDD, contract, migration and test updates where impacted. The 2026-12-03 amendment affects execution governance. The Project Owner approved S3-D01–D03 and S3-C01/C02 on 2026-12-06 in docs/adr/sdd-v2.0-s3-camel-esb-decisions.md. The Project Owner approved S4-D01–D09 on 2026-12-12 in docs/adr/sdd-v2.0-s4-analytics-frontend-decisions.md. The approval records Analytics durability, dashboard semantics and scoped reads and does not authorize an implementation batch. ADR-01–10, NV-01–24, AT-01–160, acceptance criteria, security, transaction boundaries, database ownership and business contracts remain binding. No silent amendment. Version amendments using semantic versioning. `specs/constitution.md` is a byte-identical mirror of `.specify/memory/constitution.md`; CI checks equality. A feature spec/plan/tasks cannot override this constitution. Every PR/task evidence maps requirements, invariants, tests and changes. Design approval does not imply runtime verification.
