# Technical Implementation Plan — S0–S1

Baseline: SDD v2.0, Constitution 2.1.0 | Feature: specs/s0-s1 | Status: reference design, runtime verification pending | Sequential execution.

## 1. Constitution check and correction gate
ADR-01–10 and NV-01–24 remain binding. The Project Owner approved C-01–C-15 and the resolution of analysis findings C1, C2, C3, A1 and E1 on 2026-11-26. See the [approval and traceability record](../../docs/adr/sdd-v2.0-corrections.md).

| ID | SDD gap / defect | Approved correction |
|---|---|---|
| C-01 | SDD §17.6/18.9 empty snapshot hash incorrect; illustrative section hashes not executable | SHA256 UTF-8 `[]` = `4f53cda18c2baa0c0354bb5f9a3ecbe5ed12ab4d8e11ba873c2f11161202b945`; use computed fixtures. |
| C-02 | response_status NOT NULL prevents provisional idempotency claim | A provisional claim can have NULL resource_id and response_status inside an uncommitted TX. A deferred constraint requires both at commit. Original successful status, body and stable headers commit with the business effect and request hash. |
| C-03 | Missing term row cannot be locked; concurrent manifest/snapshot may miss readiness | Local PostgreSQL transaction advisory lock per term UUID hash for ingestion/readiness, then term row lock if exists; re-evaluate every ingest. Does not replace business locks. |
| C-04 | Quarantine and integrity block storage unspecified | Add local dead_messages, audit_records, integrity_blocks; inbox IGNORED_EQUAL. Conflict evidence committed separately from rolled-back business effects. Block READY/OPEN or affected writes/closing until approved remediation. |
| C-05 | First pair state requires latest_registration_id and pair_version >=1 | Lock existing pair; when absent insert with preallocated registrationId after validations, deferred FK to registration; no committed orphan. |
| C-06 | RFC8785/JS integer precision vs BIGINT | JSON integers <=9007199254740991; fee <=375299968947541 (max safe integer /24); checked long arithmetic, overflow/unsafe input 422. |
| C-07 | Eligibility skew and total deadline ambiguous | DB decisionTime >= checkedAt and <= checkedAt+5s, monotonic elapsed <=5s; total command deadline5s incl identity/token calls. Future/expired evidence 503 ELIGIBILITY_EXPIRED. |
| C-08 | Availability before manifest and cursor error unspecified | Unknown section/term 404; known snapshot missing manifest 409 SECTION_NOT_READY; malformed/wrong-closure cursor 400 INVALID_CURSOR; closureId mismatch 409 SNAPSHOT_CONFLICT. |
| C-09 | No course list/detail GET or resource GET for Location | S1 use IDs/version from responses and seed; no invented GET. Location only preparation existing registration-status URI. UI contract gap must be resolved before S4. |
| C-10 | Billing fee-policy for termId lacking Catalog validation API | Staged UUID-keyed configuration; no registration effect until authorized freeze + matching prepared manifest. No new endpoint. |
| C-11 | DLQ default delivery-limit can discard repeated failures | Main queues limit20, DLQ x-delivery-limit=-1, no TTL, no blind requeue, pause/backoff on failures. |
| C-12 | Duplicate code/ordering/preparation retry missing detail | 409 DUPLICATE_CODE; lists ID ASC; transient preparation retries same job with 1..60s backoff; FAILED retried explicitly via same prepare command with audit. |
| C-13 | Hard-delete prohibition and guard persistence | Runtime DELETE only draft schedule slots and expired idempotency; published metadata/slot guards; no delete history, inbox/outbox. |
| C-14 | Issuer reachability across Docker/browser | Single configured HTTPS issuer, internal DNS or JWKS URI override; verify same JWT iss from both paths, never trust aliases. |
| C-15 | Event sample versions and equal-version semantics need precision | Create version1/Cancel2, lifecycle monotonic; duplicate event hash entire envelope, equal-version state hash data only. Examples computed. |

This package supplies S1 active REST contracts and all 11 event schemas. S0 requires remaining future REST and SOAP WSDL/XSD to be extracted from SDD §16–17/23 and validated at T-009/T-011. They are not represented as already complete machine-readable contracts. Runtime version pins remain an S0 gate. The [ADR-08 supplement](../../docs/adr/adr-08-moodle-verification-gates.md) requires offline verification against official Moodle 4.5 sources at T-011 and defers actual capability verification to S3 before Moodle adapter implementation.

The [SDD data dictionary](../../docs/sdd/data-dictionary.md) records the approved storage constraints. Appendix A mirrors the reference SQL. The exact twelve JSON Schema filenames, event identities, AsyncAPI references and executable validation semantics are T-010/T-012/T-014 criteria.

The [ADR-02 supplement](../../docs/adr/adr-02-invoice-sync-and-alert-evidence.md) ratifies the T-009 invoice synchronization branches and Analytics alert evidence. Extend internal invoice ownership with authoritative `updatedAt` and nullable `paidAt`. The public Accounting status uses only `paymentId` as its resource key, and dependency failures use the existing error contract. Model alert evidence as a closed `oneOf` keyed by `ruleCode` and retain the latest violation evidence on resolution.

The [T-031 approval](../../docs/adr/sdd-v2.0-corrections.md#registration-error-precedence-t-031) clarifies C-07/C-08 for POST registration. A valid matching projection received before its term row and manifest is 409 SECTION_NOT_READY. Unknown or mismatched resources are 404 RESOURCE_NOT_FOUND.

The [Fast-track Development ADR](../../docs/adr/adr-fast-track-development.md) records the Project Owner's 2026-12-03 governance amendment and approved S1 batches. The execution contract in AGENTS.md and the gates and batch boundaries in tasks.md govern their use. Each batch requires its own execution instruction. Batch 3A ends after root verification of T-036–T-037. Batch 3B covers T-038–T-039 and requires verified completion of Batch 3A. The 2026-12-04 approval splits Batch 4 into 4A (T-040–T-041) and 4B (T-042–T-043). Batch 4B requires verified completion of Batch 4A.

## 2. Project and technology
Root Maven reactor: apps/gateway, services/student, services/catalog, services/enrollment, services/billing, services/analytics, integrations/camel-esb, external/legacy-accounting-soap, tests/infrastructure. Later modules may be source-free Maven modules until their sprint; no fake business APIs. Each active module packages api/application/domain/adapters.persistence/adapters.messaging/security/config. Shared contract DTO allowed; shared domain persistence forbidden.

Java21 LTS, Maven Wrapper, Spring Boot BOM, compatible Spring Cloud BOM, Camel Spring Boot/CXF BOM, Spring AMQP, PostgreSQL, Flyway, React/TypeScript/Vite, npm lock, Keycloak, RabbitMQ quorum. T-003 verifies exact version/digest matrix, effective POM, startup compatibility, JDK/Node/Maven/npm/Docker; no latest/version ranges. Moodle 4.5 compatibility target from SDD. No exact dependency set asserted compatible before verification. Official references: https://spring.io/projects/spring-cloud/ ; https://camel.apache.org/download/ ; https://www.rabbitmq.com/docs/quorum-queues ; https://www.postgresql.org/docs/current/explicit-locking.html .

Write the test oracle first and run red where applicable. Each task runs targeted tests, relevant module verification and actual PostgreSQL/RabbitMQ Testcontainers, including smoke tests for docs/config. Surefire runs JUnit 5 `*Test` and Failsafe runs `*IT` at integration-test/verify. T-001 bootstraps the actual harness. Web changes require `npm ci` and `npm run build`. Use full verification for a task if the existing quality gate cannot validate a targeted run.

For an authorized batch, read the shared normative sources once and supplement them as needed. Execute tasks sequentially. Per-task evidence may record `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING` after the targeted gate. That status can unblock only the next dependent task in the same authorized batch, with all other prerequisites satisfied. Full PASS and `[x]` require root `.\mvnw.cmd -B -ntp clean verify` and all applicable gates. Run root verification for standalone tasks, at the batch end and earlier where required by a prerequisite or gate. Verify T-040–T-041 at root to close Batch 4A. In Batch 4B, verify T-042 at root before T-043 starts. T-043's own root verification closes Batch 4B and remains part of the S1 gate. A failing targeted or root gate halts progress until corrected and reverified. Keep separate evidence per task with references to a shared root result when it covers the task. No H2 substitution, skipped tests, weakened assertions or gate bypass.

## 3. Infrastructure
Compose profile foundation: PostgreSQL, RabbitMQ, Keycloak, gateway smoke. Profile s1 adds active Student, Catalog, Enrollment, Billing fee-policy. One internal network, durable volumes; expose web/gateway/Keycloak HTTPS only. No public DB/broker ports. Later domain queues exist before any publisher and accumulate events until consumers implemented. No `down -v` in ordinary operation. S0 records actual machine memory/CPU, connection pool, JVM limits, exact image digests.

DBs: student_db, catalog_db, enrollment_db, billing_db, analytics_db, integration_db, legacy_accounting_db, keycloak_db. Each has migration owner + runtime role, secrets from runtime mount/env; bootstrap uses admin separately. Revoke PUBLIC CONNECT for each, PUBLIC schema CREATE, grant only intended users CONNECT/USAGE and required table DML; runtime no DDL, owner/superuser role, cross-db SQL/FK/JOIN/FDW/dblink. Idempotent provisioning checks pg_roles/pg_database, CREATE DATABASE outside TX, no DROP. For SDU application databases, Flyway owns schema, Hibernate uses validate, and runtime DELETE is limited to DRAFT schedule slots and expired idempotency. SQL migrations owned by each service in `src/main/resources/db/migration/V1__initial_schema.sql`, copied from reference-migrations. Billing V1 fee-only, later migrations additive. The [ADR-04 supplement](../../docs/adr/adr-04-keycloak-schema-migration.md) assigns only `keycloak_db` to bundled Keycloak Liquibase. Run migration separately using `keycloak_migration` before normal startup. The normal server runs with migration strategy `validate` and `keycloak_runtime`, granted CONNECT, USAGE and necessary DML without DDL, ownership or cross-database access.

Keycloak realm sdu, public SPA PKCE S256; roles STUDENT, ACADEMIC_ADMIN, FINANCE_ADMIN, SYSTEM_ADMIN; one confidential client/service; user tokens gateway and target audience as configured; service tokens target audience, exact scope and service identity. Stable issuer/sub seeded idempotently. Validate signature, issuer, aud, exp, nbf in Gateway and each service. No trust user-provided X-Student-Id. Gateway public routing precise, /internal never exposed. Fee-policy route before broader Catalog term route, availability before sections. CORS configured origin; no automatic mutation retry; rate 10 registration,30 admin mutation,120 reads per minute/principal. Gateway mutation timeout7s; JSON body max65536 bytes.

## 4. REST contracts
Full active REST schemas and operation parameters/status/security in `contracts/openapi/{student,catalog,enrollment,billing}-s0-s1-v1.yaml`. Merge into SDD canonical filenames during T-009. No undocumented fields. Every command strict JSON (reject duplicate keys and unknown properties), UUID, UTC timestamp 0–6 fractional digits and Z, format checking plus cross-field validation. Required roles/scopes below. GET no body; ordinary page default0 size20 max100 stable ID ASC. Error envelope `{code,message,traceId,details?}`; correlation UUID optional, invalid supplied ID 400. ETag quoted version, If-Match mandatory existing mutable PATCH/fee PUT; missing428, stale412. Ownership 404, invalid token401, valid unauthorized403. General 400 invalid input,409 conflict,422 semantic config/inactive,413 oversize,429 rate,503 dependency/lock/integrity,500 unexpected. Never leak SQL/stack/secret.

| Method/path | Role / scope | Request → response | Special error |
|---|---|---|---|
| GET /api/v1/me | STUDENT | 200 Profile | 404 unmapped |
| GET /api/v1/terms | STUDENT,ACADEMIC_ADMIN | page,size→200 TermPage | 400 pagination |
| GET /api/v1/sections | same | termId required,page,size→200 SectionPage | 404 unknown term |
| POST /api/v1/admin/terms | ACADEMIC_ADMIN | TermCreate→201 Term+ETag | 409 duplicate,422 dates |
| PATCH /api/v1/admin/terms/{id} | ACADEMIC_ADMIN | TermPatch+If-Match→200 | 409 frozen,412,428 |
| POST /api/v1/admin/courses | ACADEMIC_ADMIN | CourseCreate→201 Course+ETag | 409 duplicate |
| PATCH /api/v1/admin/courses/{id} | ACADEMIC_ADMIN | CoursePatch+If-Match→200 | 409 published code |
| POST /api/v1/admin/sections | ACADEMIC_ADMIN | SectionCreate→201 Section+ETag | 409 frozen,422 invalid slot |
| PATCH /api/v1/admin/sections/{id} | ACADEMIC_ADMIN | SectionPatch+If-Match→200 | 409 immutable,412,428 |
| POST /api/v1/admin/sections/{id}/publish | ACADEMIC_ADMIN | {}→200 Section+ETag | PUBLISHED returns the stored representation and ETag even after manifest lock. DRAFT in a locked term returns 409. |
| POST /api/v1/admin/terms/{id}/prepare | ACADEMIC_ADMIN | {}→202 PrepareAccepted | 409 incomplete/conflict |
| POST /api/v1/admin/terms/{id}/open | ACADEMIC_ADMIN | {}→200 Lifecycle | 409 not ready/window |
| POST /api/v1/admin/terms/{id}/close | ACADEMIC_ADMIN | {}→200 Lifecycle | 409 early/not ready |
| GET /api/v1/admin/terms/{id}/registration-status | ACADEMIC_ADMIN | 200 CatalogStatus | 503 authoritative dependency |
| GET /api/v1/sections/{id}/availability | STUDENT,ACADEMIC_ADMIN | 200 Availability | 409 missing manifest |
| POST /api/v1/registrations | STUDENT | RegistrationCreate+Idempotency-Key→201 RegistrationCreated | 409 conflict,422 inactive,503 |
| DELETE /api/v1/registrations/{id} | STUDENT owner | 204 | 404 owner,409 closed |
| GET /api/v1/registrations/me | STUDENT | termId,status,page,size→200 RegistrationPage | 503 identity |
| PUT /api/v1/admin/terms/{id}/fee-policy | FINANCE_ADMIN | FeePolicyPut+conditional If-Match→201/200 FeePolicy+ETag | 409 frozen |
| GET /internal/v1/students/by-sub/{sub} | student.identity.read | configured issuer required, opaque ASCII subject decoded once→200 Identity | 400 invalid subject, 404 unknown |
| GET /internal/v1/students/{id}/eligibility | student.eligibility.read | 200 Eligibility | 404 unknown |
| GET /internal/v1/students | student.cohort.read | status=ACTIVE→200 Cohort | atomic complete snapshot |
| GET /internal/v1/terms/{id}/fee-policy | billing.fee-policy.read | 200 FeePolicy | 404 absent |
| POST /internal/v1/terms/{id}/fee-policy/freeze | billing.fee-policy.freeze | {manifestVersion:1}→200 FeePolicy | 422 invalid |
| POST /internal/v1/terms/{id}/open | enrollment.term.manage | {}→200 Lifecycle | 409 readiness/window |
| POST /internal/v1/terms/{id}/close | enrollment.term.manage | {}→200 Lifecycle | 409 early/not ready |
| GET /internal/v1/terms/{id}/registration-status | enrollment.term.read | 200 Lifecycle | 404 unknown |
| GET /internal/v1/terms/{termId}/registrations | enrollment.snapshot.read | closureId,size,cursor→200 FinalSnapshot | 409 not closed/mismatch,400 cursor |

T-039 uses the [approved progress headers](../../docs/adr/sdd-v2.0-corrections.md#enrollment-registration-progress-for-catalog-t-039) on the existing Enrollment registration-status GET.
| GET /internal/v1/registrations/{id}/ownership | enrollment.ownership.read | 200 Ownership | 404 unknown |

Internal caller whitelist per SDD §6.4: identity Enrollment/Billing/Analytics/Integration; eligibility Enrollment only; cohort Analytics only; fee read/freeze Catalog only; term manage Catalog only; term read Catalog/Billing/Analytics; snapshot Billing/Analytics; ownership Integration. A valid service token for another scope fails. Student profile resolves JWT directly in owned DB. Student lists filter owner before pagination. Admin Catalog status returns local PREPARING if not yet delivered; query Enrollment authoritative when exists, dependency failure 503 rather than misleading current status.

REST example registration request:
```json
{"sectionId":"00000003-0000-4000-8000-000000000001"}
```
Response 201:
```json
{"registrationId":"00000005-0000-4000-8000-000000000001","studentId":"00000001-0000-4000-8000-000000000001","sectionId":"00000003-0000-4000-8000-000000000001","termId":"00000002-0000-4000-8000-000000000001","status":"ACTIVE","credits":3,"creditsInTerm":3,"enrollmentPairVersion":1,"externalSyncStatus":"PENDING","registeredAt":"2026-12-02T03:00:00Z"}
```
Conflict 409:
```json
{"code":"SECTION_FULL","message":"Section has reached its maximum capacity","traceId":"90000000-0000-4000-8000-000000000001"}
```

## 5. RabbitMQ and event contracts
Vhost sdu, topic exchange sdu.domain.events.v1, direct DLX sdu.dead-letter.v1. Exact machine-readable `infra/rabbitmq/definitions.json`: five main quorum queues and five durable quorum DLQs; main at-least-once DLX, reject-publish, explicit limit20; no TTL/auto-delete/drop-head. DLQ x-delivery-limit=-1, no return route. Provision runtime users with scoped queue/exchange/routing permissions separately; read-only management identity for binding validation. No admin mutation permission for service runtime. Persistent messages, mandatory=true, message_id=eventId, correlation_id=correlationId, type=eventType, content_type=application/json, UTF-8. Prefetch10, event max1MiB.

| Event v1 | Routing suffix (prefix university.) | Consumers |
|---|---|---|
| StudentStatusChanged | student.status-changed.v1 | Analytics |
| SectionPublished | catalog.section-published.v1 | Enrollment,Analytics |
| TermRegistrationPrepared | catalog.term-prepared.v1 | Enrollment |
| TermRegistrationReady | enrollment.term-ready.v1 | Catalog |
| TermRegistrationOpened | enrollment.term-opened.v1 | Catalog,Billing,Analytics |
| TermRegistrationClosed | enrollment.term-closed.v1 | Catalog,Billing,Analytics |
| EnrollmentCreated | enrollment.created.v1 | Billing,Analytics,Integration |
| EnrollmentCancelled | enrollment.cancelled.v1 | Billing,Analytics,Integration |
| InvoiceIssued | billing.invoice-issued.v1 | Analytics |
| PaymentRecorded | billing.payment-recorded.v1 | Analytics,Integration |
| IntegrationStatusChanged | integration.status-changed.v1 | Analytics |

`contracts/asyncapi/university-events-v1.yaml` and 12 JSON Schema files specify full envelope + 11 payloads. Appendix B contains 8 S1 event examples with computed hashes. All fields required except explicitly nullable; additionalProperties false. Semantic checks: producer/type/aggregate ID correspond, status and version match, registration Create=1 Cancel=2, lifecycle monotonic, pairVersion independent of registration version; unique manifest section IDs, slot overlap, hash and count. EventId duplicate compare full envelope canonical hash; version comparison scope (producer,aggregateType,aggregateId), equal version compare normalized data only, not transport metadata. JCS RFC8785; lowercase UUID, UTC; slot sort day/start/end, manifest sort sectionId, final rows sort registrationId. Section hash excludes publishedAt/hash; manifest excludes feePolicy/hash; final rows exactly fields in SDD §11. Empty hash from C-01.

Publisher polls500ms, claims up to50 with FOR UPDATE SKIP LOCKED; PUBLISHING lease60s+claimToken, commit before network. Correlated confirm timeout5s; mark PUBLISHED only ACK and no mandatory return; use framework correlated result not independent callback race. NACK/return/timeout/connection loss→PENDING, exponential1..60s+jitter, same ID/payload. Reclaim expired rows; CAS token prevents stale update; archive published forever MVP. Validate all required bindings at startup, periodically, and before resuming publication after a topology failure under SDD §19.6. A missing binding blocks the affected event type and sets messaging health to DEGRADED. Race after topology check handled archive replay. Confirm does not prove all consumers received.

Consumer validates schema and identity, then takes a transaction advisory lock on consumer/eventId and verifies the inbox before acquiring aggregate locks. Lock keys use PostgreSQL `hashtextextended` with seed 0 and length-delimited string components in the namespaces `sdu:inbox:event` and `sdu:inbox:aggregate`. Keep the existing term advisory lock and term row order before the aggregate-scope advisory lock. Read the highest APPLIED version and any hash already observed at the incoming version under these locks. Identical envelope is a duplicate. An older version records IGNORED_STALE unless it conflicts with a known hash. Identical data at the head records IGNORED_EQUAL. Insert the final outcome before the local effect and any local outbox or task, all in the same transaction. ACK after commit. Conflicts and invalid messages commit local dead_messages before ACK. Roll back any partial effects before quarantine. DB failures back off 1–60s with the delivery unacknowledged. Replay uses the archived original event. See the additive Catalog and Enrollment V2 references for append-only ordering history.

## 6. Technical transactions
### Student
Controlled seed locks student row, inserts/updates status and history plus outbox atomically; repeated same state no new event. Immutable issuer/sub. Eligibility coherent single row with DB checkedAt, ACTIVE iff eligible; timeout2s. Cohort atomic all ACTIVE IDs, sorted, no PII; asOf snapshot time. Identity and eligibility outside Enrollment TX; total deadline5s incl token calls, monotonic elapsed and DB TTL.

### Catalog / fee policy / preparation
Term writes FOR UPDATE. Section mutation locks parent term then section. First publication also locks course; course code change locks course and reads existence of PUBLISHED sections without acquiring term locks. No reverse order. After the term and section locks, a publish retry for PUBLISHED returns the stored representation and ETag without a mutation, version increment, outbox event or mutation audit, regardless of manifest lock. A DRAFT section can publish only in an unlocked DRAFT term. Slots replace atomically, validate no overlap. Freeze at PUBLISHED, same TX immutable hash+event+audit. Preparation locks parent term, 1..1000 all published, manifest locked, PREPARING + unique durable job same TX. Worker claims lease/token, calls Billing freeze outside TX. Billing unique termId insert-on-conflict then row lock serializes PUT/freeze; direct default FROZEN version1, existing DRAFT freeze increments, FROZEN return unchanged. Worker checks token, persists fee evidence/PREPARED/event/SUCCESS atomic; on crash after fee freeze retry same policy. Retry transient with 1..60s backoff, explicit retry FAILED same job, no new manifest. No remote rollback.

### Enrollment readiness
On snapshot/manifest use `SELECT pg_advisory_xact_lock(hashtextextended(CAST(:termId AS text),0));` (UUID normalized). Then existing enrollment_terms FOR UPDATE, then manifest/projection/ledger. Hash collision only serializes unrelated term. Snapshot before manifest stored without term FK; duplicate identical no-op, conflict quarantine/block. Manifest exact expected IDs/versions/hashes; verify frozen fee policy evidence and no block. Re-evaluate on every ingest. READY only complete exact set and ledger; event once atomically. Unexpected section or conflicting snapshot never silently inserted into ready manifest. Catalog lifecycle consumer uses newer full-state version; no late OPEN after CLOSED. Catalog proxies open/close outside local TX; Enrollment authority. READY→OPEN only in window, repeated OPEN stable; no early close/reopen.

### Registration locking

SDD §13.2 governs lock acquisition. The [T-033 owner decision](../../docs/adr/sdd-v2.0-corrections.md#registration-lock-and-write-order-t-033) confirms that §13.4 governs writes for POST and §13.6 governs writes for cancellation. The success audit is written in the same transaction after persisting the original response and before commit.
```mermaid
sequenceDiagram
 participant U as Student
 participant E as Enrollment
 participant S as Student Service
 participant D as enrollment_db
 participant Q as RabbitMQ
 U->>E: POST + Idempotency-Key
 E->>D: Lookup committed result
 alt Existing matching success
 D-->>E: Stored result
 E-->>U: Original 201
 else New command
 E->>S: Identity and eligibility before write TX
 S-->>E: ACTIVE, version, checkedAt
 E->>D: BEGIN READ COMMITTED, claim key
 E->>D: Term FOR SHARE
 E->>D: Initialize and lock student_term_state
 E->>D: Seat FOR UPDATE, existing pair FOR UPDATE
 E->>D: DB clock and all validations
 E->>D: Pair, registration, counters, outbox, stored response
 E->>D: COMMIT
 E-->>U: 201 ACTIVE, PENDING sync
 D-->>Q: Independent confirmed publish
 end
```
```mermaid
flowchart TD
 A[Create or Cancel] --> I[Claim key if applicable]
 I --> T[Term FOR SHARE]
 T --> S[student_term_state FOR UPDATE]
 S --> L[seat_ledger FOR UPDATE]
 L --> P[Existing enrollment_pair_state FOR UPDATE]
 P --> R[Registration FOR UPDATE for cancel]
 R --> V{Business checks and DB time valid?}
 V -->|No| X[Rollback]
 V -->|Yes| W[Atomic changes and outbox and response]
 W --> C[Commit release locks]
 CL[Close] --> EX[Term FOR UPDATE waits shared locks]
 C -.-> EX
 EX --> F[Read ACTIVE set and hash and CLOSED and event]
 F --> CC[Commit final snapshot]
```
SQL binding patterns (named parameters, never interpolate):
```sql
SET LOCAL lock_timeout = '1000ms';
SET LOCAL statement_timeout = '3000ms';
SELECT * FROM enrollment_terms WHERE term_id=:termId FOR SHARE;
INSERT INTO student_term_state(student_id,term_id,credits) VALUES(:studentId,:termId,0)
 ON CONFLICT(student_id,term_id) DO NOTHING;
SELECT * FROM student_term_state WHERE student_id=:studentId AND term_id=:termId FOR UPDATE;
SELECT * FROM seat_ledger WHERE section_id=:sectionId FOR UPDATE;
SELECT * FROM enrollment_pair_state WHERE student_id=:studentId AND section_id=:sectionId FOR UPDATE;
SELECT clock_timestamp();
```
Adjust SQL timeouts down to remaining monotonic deadline. Pretransaction auth/syntax/idempotency committed lookup/identity/eligibility. Claim with INSERT ON CONFLICT DO NOTHING RETURNING request_id; no return means re-read existing committed response in next READ COMMITTED statement; compare hash and return original or 409. Claim timeout 409 REQUEST_IN_PROGRESS; rollback claim on failure. Under locks verify eligibility freshness, OPEN and [openAt,closeAt), snapshot and manifest, integrity block, duplicate section then course, weekly overlap within same term, credit<=24, capacity. If absence of a required row prevents completing the lock sequence, read `clock_timestamp()` immediately, check eligibility freshness, and terminate with the applicable eligibility or resource error. Do not create a replacement row or perform a business mutation in this branch. Lock and infrastructure errors are distinct from absence. Preallocate registration UUID, new pair insert version1 or existing increment, registration ACTIVE version1, counters and outbox and completed idem response atomically. Affected rows exactly1. Commit before 201. No remote under locks. Unique violation maps specific partial index to conflict. SQLSTATE 55P03/40P01/40001 business locks retry at most once within deadline and fresh evidence; no retry business errors. Ambiguous commit client retries same key. Retain idem max(success+24h,close+7d).

Cancel resolves owner and immutable IDs before transaction, same lock order; lock registration last, re-read; CANCELLED returns204 regardless window. ACTIVE validates window, decrease counters once, set CANCELLED v2, increase pairVersion UNENROLLED, event atomic. INACTIVE may cancel. Re-enroll new key and new ID with increasing pairVersion. No direct UPDATE from another service.

### Closing / final snapshot / integrity
Every second scheduler scans READY/OPEN due; exclusive term FOR UPDATE waits active shared locks. DB clock after lock; early409, already CLOSED existing response, block if integrity issue. Read ACTIVE ordered by registration_id, canonical array hash and count, generate closureId once, set CLOSED+version+outbox, commit. Admitted predeadline transactions may commit late but barrier includes; request waiting until cutoff rejected. No mutable final rows. READY never opened closes empty. PREPARING past deadline can only recover READY then close. Cursor URL-safe base64 canonical `{closureId,lastRegistrationId}`, validate matching closure, UUID sorted keyset greater than last, max100 fetch size+1; nextCursor null final page. Count/hash authoritative from closed term. Counter reconciliation under exclusive term lock: compare ACTIVE counts and sums, preserve evidence in integrity_blocks, affected writes and close fail503; no auto repair. Approved maintenance only.

### Durable audit

Administrative and sensitive mutations persist mandatory audit in the same local transaction as the mutation. A failed audit insert rolls back the local effect. On business rejection, roll back the business transaction and record the rejection in a separate transaction when the database is available. When it is unavailable, return the appropriate error and emit a structured operational error. Audit includes actorIssuer, actorSubject, action, resourceId when known, correlationId, timestamp, outcome and reason when required. Retain it throughout MVP and redact secrets in logs.

Catalog audits the original authenticated human issuer and subject on cross-service administration, with local audit committed alongside any corresponding local mutation. Enrollment audits the authenticated service principal or trusted scheduler identity with its local effect. Propagate the same correlationId. Remote calls remain outside local write transactions. Derive identity from verified authentication or trusted local scheduler configuration.

## 7. Verification and delivery

T-026 measures outbox pending count, oldest unpublished age, confirm failures and mandatory returns. T-027 measures inbox duplicates and quarantine. T-037 measures integrity discrepancies. T-038 measures deadlocks and lock timeouts. T-041 verifies broker degradation and the alert when oldest unpublished age exceeds 60 seconds. T-042 measures HTTP latency, request count and error count. T-043 verifies durable audit and observed metric evidence from these tasks.
JUnit5 unit validation, actual PostgreSQL/RabbitMQ Testcontainers integration, actual Keycloak JWT for security. Fault-only Student HTTP stub permitted; healthy end-to-end actual Student. Deterministic barriers/latches after claim/lock/decision hooks test-only; no production bypass. AT-02 100 distinct students exact1 success; AT-03 two requests credit race; clock boundary tests actual DB clock and controlled blocking; assert DB/counter/outbox/no partial effects after rollback. k6 healthy50 concurrent distinct principals p95<2s incl auth/eligibility/TX, no hidden errors; report p50/95/99 hardware seed rate limits pool and all outcomes; separate last-seat test. Real Moodle/SOAP effects deferred to S3, draft/VOID/payment S2, analytics S4. S0 T-001–014: exact version/digest, all SDD contracts, offline Moodle REST contract verification, real Compose and tests. Actual Moodle runtime verification is DEFERRED TO S3. S1 T-015–043: core only. No sprint advance until GO. AT-08/13 downstream deferred not passed. Evidence per task.

## Appendix A — Full Flyway V1 reference migrations

### student_db — `V1__initial_schema.sql`

```sql
-- Flyway migration for student_db only. Run once using migration account.
CREATE TABLE students (
 student_id uuid PRIMARY KEY, keycloak_issuer varchar(500) NOT NULL, keycloak_sub varchar(255) NOT NULL,
 code varchar(50) NOT NULL UNIQUE, full_name varchar(200) NOT NULL, email varchar(254) NOT NULL,
 status varchar(20) NOT NULL CHECK(status IN ('ACTIVE','INACTIVE')), version bigint NOT NULL CHECK(version>=1),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(), updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 UNIQUE(keycloak_issuer,keycloak_sub)
);
CREATE TABLE student_status_history (
 history_id uuid PRIMARY KEY, student_id uuid NOT NULL REFERENCES students(student_id),
 previous_status varchar(20) CHECK(previous_status IN ('ACTIVE','INACTIVE')),
 new_status varchar(20) NOT NULL CHECK(new_status IN ('ACTIVE','INACTIVE')),
 status_version bigint NOT NULL CHECK(status_version>=1), changed_at timestamptz NOT NULL,
 changed_by varchar(500) NOT NULL, UNIQUE(student_id,status_version),
 CHECK(previous_status IS DISTINCT FROM new_status)
);
CREATE INDEX ix_students_status ON students(status,student_id);
CREATE FUNCTION protect_student_identity() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF ROW(NEW.student_id,NEW.keycloak_issuer,NEW.keycloak_sub) IS DISTINCT FROM ROW(OLD.student_id,OLD.keycloak_issuer,OLD.keycloak_sub) THEN
  RAISE EXCEPTION 'immutable student identity' USING ERRCODE='23514';
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_student_identity BEFORE UPDATE ON students FOR EACH ROW EXECUTE FUNCTION protect_student_identity();
CREATE TABLE outbox_events (
 event_id uuid PRIMARY KEY, event_type varchar(100) NOT NULL, aggregate_type varchar(100) NOT NULL,
 aggregate_id uuid NOT NULL, aggregate_version bigint NOT NULL CHECK (aggregate_version>=1),
 routing_key varchar(200) NOT NULL, correlation_id uuid NOT NULL, payload jsonb NOT NULL,
 payload_hash char(64) NOT NULL CHECK (payload_hash ~ '^[0-9a-f]{64}$'), occurred_at timestamptz NOT NULL,
 status varchar(20) NOT NULL CHECK (status IN ('PENDING','PUBLISHING','PUBLISHED')),
 attempts bigint NOT NULL DEFAULT 0 CHECK (attempts>=0), next_attempt_at timestamptz NOT NULL,
 lease_until timestamptz, claim_token uuid, last_error_code varchar(100), published_at timestamptz,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 CHECK ((status='PUBLISHING')=(lease_until IS NOT NULL AND claim_token IS NOT NULL)),
 CHECK ((lease_until IS NULL)=(claim_token IS NULL)),
 CHECK ((status='PUBLISHED')=(published_at IS NOT NULL)),
 UNIQUE(aggregate_type,aggregate_id,aggregate_version,event_type)
);
CREATE INDEX ix_outbox_due ON outbox_events(status,next_attempt_at);
CREATE INDEX ix_outbox_lease ON outbox_events(status,lease_until);
CREATE INDEX ix_outbox_aggregate ON outbox_events(aggregate_type,aggregate_id,aggregate_version);
CREATE FUNCTION protect_outbox_payload() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF ROW(NEW.event_id,NEW.event_type,NEW.aggregate_type,NEW.aggregate_id,NEW.aggregate_version,NEW.routing_key,NEW.correlation_id,NEW.payload,NEW.payload_hash,NEW.occurred_at,NEW.created_at)
 IS DISTINCT FROM ROW(OLD.event_id,OLD.event_type,OLD.aggregate_type,OLD.aggregate_id,OLD.aggregate_version,OLD.routing_key,OLD.correlation_id,OLD.payload,OLD.payload_hash,OLD.occurred_at,OLD.created_at) THEN
  RAISE EXCEPTION 'immutable outbox payload' USING ERRCODE='23514';
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_outbox_immutable BEFORE UPDATE ON outbox_events FOR EACH ROW EXECUTE FUNCTION protect_outbox_payload();
CREATE TABLE audit_records (
 audit_id uuid PRIMARY KEY, actor_issuer varchar(500) NOT NULL, actor_subject varchar(255) NOT NULL,
 action varchar(100) NOT NULL, resource_id uuid, correlation_id uuid NOT NULL, outcome varchar(30) NOT NULL,
 reason varchar(1000), metadata jsonb NOT NULL DEFAULT '{}'::jsonb, created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX ix_audit_resource ON audit_records(resource_id,created_at);
```

### catalog_db — `V1__initial_schema.sql`

```sql
-- Flyway migration for catalog_db only. Run once using migration account.
CREATE TABLE terms (
 term_id uuid PRIMARY KEY, code varchar(50) NOT NULL UNIQUE, name varchar(200) NOT NULL,
 registration_open_at timestamptz NOT NULL, registration_close_at timestamptz NOT NULL, payment_due_at timestamptz NOT NULL,
 preparation_status varchar(20) NOT NULL CHECK(preparation_status IN ('DRAFT','PREPARING','PREPARED')),
 registration_status varchar(20) CHECK(registration_status IN ('PREPARING','READY','OPEN','CLOSED')),
 registration_version bigint NOT NULL DEFAULT 0 CHECK(registration_version>=0), manifest_version bigint NOT NULL DEFAULT 0 CHECK(manifest_version>=0),
 manifest_hash char(64) CHECK(manifest_hash ~ '^[0-9a-f]{64}$'), manifest_payload jsonb, fee_policy_id uuid, closure_id uuid,
 version bigint NOT NULL CHECK(version>=1), created_at timestamptz NOT NULL DEFAULT clock_timestamp(), updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 CHECK(registration_open_at<registration_close_at AND registration_close_at<payment_due_at),
 CHECK((preparation_status='DRAFT' AND manifest_version=0 AND manifest_hash IS NULL AND manifest_payload IS NULL)
    OR (preparation_status<>'DRAFT' AND manifest_version>=1 AND manifest_hash IS NOT NULL AND manifest_payload IS NOT NULL)),
 CHECK(preparation_status<>'PREPARED' OR fee_policy_id IS NOT NULL),
 CHECK((registration_status IS NULL)=(registration_version=0)),
 CHECK((registration_status IS NOT DISTINCT FROM 'CLOSED')=(closure_id IS NOT NULL))
);
CREATE TABLE courses (
 course_id uuid PRIMARY KEY, code varchar(50) NOT NULL UNIQUE, name varchar(200) NOT NULL,
 default_credits integer NOT NULL CHECK(default_credits BETWEEN 1 AND 6), version bigint NOT NULL CHECK(version>=1),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(), updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE TABLE sections (
 section_id uuid PRIMARY KEY, term_id uuid NOT NULL REFERENCES terms(term_id), course_id uuid NOT NULL REFERENCES courses(course_id),
 code varchar(50) NOT NULL, course_code_snapshot varchar(50) NOT NULL, course_name_snapshot varchar(200) NOT NULL,
 credits integer NOT NULL CHECK(credits BETWEEN 1 AND 6), capacity integer NOT NULL CHECK(capacity BETWEEN 1 AND 1000),
 publication_status varchar(20) NOT NULL CHECK(publication_status IN ('DRAFT','PUBLISHED')),
 snapshot_hash char(64) CHECK(snapshot_hash ~ '^[0-9a-f]{64}$'), published_at timestamptz,
 version bigint NOT NULL CHECK(version>=1), created_at timestamptz NOT NULL DEFAULT clock_timestamp(), updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 UNIQUE(term_id,code), CHECK((publication_status='PUBLISHED')=(snapshot_hash IS NOT NULL AND published_at IS NOT NULL)),
 CHECK((snapshot_hash IS NULL)=(published_at IS NULL))
);
CREATE INDEX ix_sections_term ON sections(term_id,section_id);
CREATE INDEX ix_sections_course ON sections(course_id);
CREATE TABLE section_schedule_slots (
 slot_id uuid PRIMARY KEY, section_id uuid NOT NULL REFERENCES sections(section_id),
 day_of_week integer NOT NULL CHECK(day_of_week BETWEEN 1 AND 7), start_time time NOT NULL, end_time time NOT NULL,
 CHECK(start_time<end_time AND end_time<time '24:00:00'), UNIQUE(section_id,day_of_week,start_time,end_time)
);
CREATE TABLE preparation_jobs (
 job_id uuid PRIMARY KEY, term_id uuid NOT NULL UNIQUE REFERENCES terms(term_id),
 status varchar(30) NOT NULL CHECK(status IN ('PENDING','PROCESSING','RETRYING','SUCCESS','FAILED')),
 manifest_hash char(64) NOT NULL CHECK(manifest_hash ~ '^[0-9a-f]{64}$'), attempts integer NOT NULL DEFAULT 0 CHECK(attempts>=0),
 next_attempt_at timestamptz NOT NULL, lease_until timestamptz, claim_token uuid, last_error_code varchar(100),
 updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 CHECK((status='PROCESSING')=(lease_until IS NOT NULL AND claim_token IS NOT NULL)), CHECK((lease_until IS NULL)=(claim_token IS NULL))
);
CREATE INDEX ix_prep_due ON preparation_jobs(status,next_attempt_at);
CREATE INDEX ix_prep_lease ON preparation_jobs(status,lease_until);
-- Parent term -> section locks are required for every section/slot mutation; publish also locks course.
CREATE FUNCTION protect_catalog_term() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF NEW.term_id<>OLD.term_id OR NEW.code<>OLD.code THEN RAISE EXCEPTION 'immutable term identity' USING ERRCODE='23514'; END IF;
 IF OLD.preparation_status<>'DRAFT' AND ROW(NEW.name,NEW.registration_open_at,NEW.registration_close_at,NEW.payment_due_at,NEW.manifest_version,NEW.manifest_hash,NEW.manifest_payload)
 IS DISTINCT FROM ROW(OLD.name,OLD.registration_open_at,OLD.registration_close_at,OLD.payment_due_at,OLD.manifest_version,OLD.manifest_hash,OLD.manifest_payload) THEN
 RAISE EXCEPTION 'immutable prepared term' USING ERRCODE='23514'; END IF;
 IF OLD.preparation_status<>NEW.preparation_status AND NOT ((OLD.preparation_status='DRAFT' AND NEW.preparation_status='PREPARING') OR (OLD.preparation_status='PREPARING' AND NEW.preparation_status='PREPARED')) THEN
 RAISE EXCEPTION 'invalid preparation transition' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_term_guard BEFORE UPDATE ON terms FOR EACH ROW EXECUTE FUNCTION protect_catalog_term();
CREATE FUNCTION protect_section() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF OLD.publication_status='PUBLISHED' AND NEW IS DISTINCT FROM OLD THEN RAISE EXCEPTION 'immutable section' USING ERRCODE='23514'; END IF;
 IF NEW.term_id<>OLD.term_id OR NEW.section_id<>OLD.section_id THEN RAISE EXCEPTION 'immutable section identity' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_section_guard BEFORE UPDATE ON sections FOR EACH ROW EXECUTE FUNCTION protect_section();
CREATE TABLE inbox_events (
 consumer_name varchar(100) NOT NULL, event_id uuid NOT NULL, event_type varchar(100) NOT NULL,
 payload_hash char(64) NOT NULL CHECK(payload_hash ~ '^[0-9a-f]{64}$'), processed_at timestamptz NOT NULL,
 outcome varchar(20) NOT NULL CHECK(outcome IN ('APPLIED','IGNORED_STALE','IGNORED_EQUAL')),
 PRIMARY KEY(consumer_name,event_id)
);
CREATE TABLE dead_messages (
 dead_message_id uuid PRIMARY KEY, event_id uuid, source_queue varchar(200) NOT NULL,
 routing_key varchar(200), payload_hash char(64) NOT NULL CHECK(payload_hash ~ '^[0-9a-f]{64}$'),
 protected_payload bytea, error_code varchar(100) NOT NULL,
 status varchar(20) NOT NULL DEFAULT 'OPEN' CHECK(status IN ('OPEN','RESOLVED')),
 received_at timestamptz NOT NULL DEFAULT clock_timestamp(), resolved_at timestamptz, resolved_by varchar(500),
 CHECK((status='RESOLVED')=(resolved_at IS NOT NULL AND resolved_by IS NOT NULL))
);
CREATE UNIQUE INDEX uq_dead_dedupe ON dead_messages(source_queue,payload_hash,error_code);
CREATE TABLE outbox_events (
 event_id uuid PRIMARY KEY, event_type varchar(100) NOT NULL, aggregate_type varchar(100) NOT NULL,
 aggregate_id uuid NOT NULL, aggregate_version bigint NOT NULL CHECK (aggregate_version>=1),
 routing_key varchar(200) NOT NULL, correlation_id uuid NOT NULL, payload jsonb NOT NULL,
 payload_hash char(64) NOT NULL CHECK (payload_hash ~ '^[0-9a-f]{64}$'), occurred_at timestamptz NOT NULL,
 status varchar(20) NOT NULL CHECK (status IN ('PENDING','PUBLISHING','PUBLISHED')),
 attempts bigint NOT NULL DEFAULT 0 CHECK (attempts>=0), next_attempt_at timestamptz NOT NULL,
 lease_until timestamptz, claim_token uuid, last_error_code varchar(100), published_at timestamptz,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 CHECK ((status='PUBLISHING')=(lease_until IS NOT NULL AND claim_token IS NOT NULL)),
 CHECK ((lease_until IS NULL)=(claim_token IS NULL)),
 CHECK ((status='PUBLISHED')=(published_at IS NOT NULL)),
 UNIQUE(aggregate_type,aggregate_id,aggregate_version,event_type)
);
CREATE INDEX ix_outbox_due ON outbox_events(status,next_attempt_at);
CREATE INDEX ix_outbox_lease ON outbox_events(status,lease_until);
CREATE INDEX ix_outbox_aggregate ON outbox_events(aggregate_type,aggregate_id,aggregate_version);
CREATE FUNCTION protect_outbox_payload() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF ROW(NEW.event_id,NEW.event_type,NEW.aggregate_type,NEW.aggregate_id,NEW.aggregate_version,NEW.routing_key,NEW.correlation_id,NEW.payload,NEW.payload_hash,NEW.occurred_at,NEW.created_at)
 IS DISTINCT FROM ROW(OLD.event_id,OLD.event_type,OLD.aggregate_type,OLD.aggregate_id,OLD.aggregate_version,OLD.routing_key,OLD.correlation_id,OLD.payload,OLD.payload_hash,OLD.occurred_at,OLD.created_at) THEN
  RAISE EXCEPTION 'immutable outbox payload' USING ERRCODE='23514';
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_outbox_immutable BEFORE UPDATE ON outbox_events FOR EACH ROW EXECUTE FUNCTION protect_outbox_payload();
CREATE TABLE idempotency_requests (
 request_id uuid PRIMARY KEY, principal_issuer varchar(500) NOT NULL, principal_subject varchar(255) NOT NULL,
 http_method varchar(10) NOT NULL, resource_path varchar(500) NOT NULL,
 idempotency_key varchar(128) NOT NULL CHECK(idempotency_key ~ '^[A-Za-z0-9_.:-]{1,128}$'),
 request_hash char(64) NOT NULL CHECK(request_hash ~ '^[0-9a-f]{64}$'),
 resource_id uuid,
 response_status integer, response_body jsonb, response_headers jsonb NOT NULL DEFAULT '{}'::jsonb,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(), expires_at timestamptz,
 UNIQUE(principal_issuer,principal_subject,http_method,resource_path,idempotency_key),
 CHECK(response_status IS NULL OR response_status BETWEEN 200 AND 299),
 CHECK(response_status IS NULL OR response_status=204 OR (response_body IS NOT NULL AND response_body<>'null'::jsonb)),
 CHECK(response_status IS DISTINCT FROM 204 OR response_body IS NULL),
 CHECK(jsonb_typeof(response_headers)='object'),
 CHECK(expires_at IS NULL OR expires_at>=created_at)
);
CREATE INDEX ix_idempotency_expiry ON idempotency_requests(expires_at);
-- A provisional claim is allowed only inside an uncommitted transaction.
CREATE FUNCTION require_completed_idempotency() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF EXISTS(SELECT 1 FROM idempotency_requests WHERE request_id=NEW.request_id
           AND (resource_id IS NULL OR response_status IS NULL)) THEN
  RAISE EXCEPTION 'incomplete idempotency claim cannot commit' USING ERRCODE='23514';
 END IF;
 RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER tr_idempotency_complete AFTER INSERT OR UPDATE ON idempotency_requests
 DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION require_completed_idempotency();
CREATE TABLE audit_records (
 audit_id uuid PRIMARY KEY, actor_issuer varchar(500) NOT NULL, actor_subject varchar(255) NOT NULL,
 action varchar(100) NOT NULL, resource_id uuid, correlation_id uuid NOT NULL, outcome varchar(30) NOT NULL,
 reason varchar(1000), metadata jsonb NOT NULL DEFAULT '{}'::jsonb, created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX ix_audit_resource ON audit_records(resource_id,created_at);

CREATE FUNCTION guard_section_parent() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE prep varchar(20);
BEGIN
 SELECT preparation_status INTO prep FROM terms WHERE term_id=NEW.term_id FOR UPDATE;
 IF prep IS DISTINCT FROM 'DRAFT' THEN RAISE EXCEPTION 'term manifest locked' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_section_parent BEFORE INSERT OR UPDATE ON sections FOR EACH ROW EXECUTE FUNCTION guard_section_parent();
CREATE FUNCTION guard_slot_write() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE sid uuid; pub varchar(20); prep varchar(20); tid uuid;
BEGIN
 IF TG_OP='DELETE' THEN sid:=OLD.section_id; ELSE sid:=NEW.section_id; END IF;
 IF TG_OP='UPDATE' AND OLD.section_id<>NEW.section_id THEN RAISE EXCEPTION 'slot section immutable' USING ERRCODE='23514'; END IF;
 SELECT term_id INTO tid FROM sections WHERE section_id=sid;
 SELECT preparation_status INTO prep FROM terms WHERE term_id=tid FOR UPDATE;
 SELECT publication_status INTO pub FROM sections WHERE section_id=sid FOR UPDATE;
 IF prep IS DISTINCT FROM 'DRAFT' OR pub IS DISTINCT FROM 'DRAFT' THEN RAISE EXCEPTION 'immutable schedule' USING ERRCODE='23514'; END IF;
 IF TG_OP='DELETE' THEN RETURN OLD; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_slot_guard BEFORE INSERT OR UPDATE OR DELETE ON section_schedule_slots FOR EACH ROW EXECUTE FUNCTION guard_slot_write();
CREATE FUNCTION guard_course_code() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF NEW.code<>OLD.code AND EXISTS(SELECT 1 FROM sections WHERE course_id=OLD.course_id AND publication_status='PUBLISHED') THEN
 RAISE EXCEPTION 'published course code immutable' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_course_code BEFORE UPDATE ON courses FOR EACH ROW EXECUTE FUNCTION guard_course_code();
```

### enrollment_db — `V1__initial_schema.sql`

```sql
-- Flyway migration for enrollment_db only. Run once using migration account.
CREATE TABLE enrollment_terms (
 term_id uuid PRIMARY KEY, lifecycle_status varchar(20) NOT NULL CHECK(lifecycle_status IN ('PREPARING','READY','OPEN','CLOSED')),
 lifecycle_version bigint NOT NULL CHECK(lifecycle_version>=1), manifest_version bigint NOT NULL CHECK(manifest_version>=1),
 manifest_hash char(64) NOT NULL CHECK(manifest_hash ~ '^[0-9a-f]{64}$'), registration_open_at timestamptz NOT NULL,
 registration_close_at timestamptz NOT NULL, payment_due_at timestamptz NOT NULL, fee_policy_id uuid NOT NULL,
 unit_price_vnd bigint NOT NULL CHECK(unit_price_vnd BETWEEN 1 AND 375299968947541), expected_section_count integer NOT NULL CHECK(expected_section_count BETWEEN 1 AND 1000),
 closure_id uuid UNIQUE, final_registration_count integer CHECK(final_registration_count>=0), final_snapshot_hash char(64) CHECK(final_snapshot_hash ~ '^[0-9a-f]{64}$'),
 ready_at timestamptz, opened_at timestamptz, closed_at timestamptz, created_at timestamptz NOT NULL DEFAULT clock_timestamp(), updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 CHECK(registration_open_at<registration_close_at AND registration_close_at<payment_due_at),
 CHECK((lifecycle_status='CLOSED')=(closure_id IS NOT NULL AND closed_at IS NOT NULL AND final_registration_count IS NOT NULL AND final_snapshot_hash IS NOT NULL)),
 CHECK(lifecycle_status='CLOSED' OR (closure_id IS NULL AND closed_at IS NULL AND final_registration_count IS NULL AND final_snapshot_hash IS NULL)),
 CHECK((lifecycle_status='PREPARING')=(ready_at IS NULL)), CHECK(lifecycle_status<>'OPEN' OR opened_at IS NOT NULL),
 CHECK(lifecycle_status NOT IN ('PREPARING','READY') OR opened_at IS NULL)
);
CREATE INDEX ix_enrollment_close ON enrollment_terms(lifecycle_status,registration_close_at);
CREATE TABLE term_manifest_sections (
 term_id uuid NOT NULL REFERENCES enrollment_terms(term_id), section_id uuid NOT NULL, expected_version bigint NOT NULL CHECK(expected_version>=1),
 expected_snapshot_hash char(64) NOT NULL CHECK(expected_snapshot_hash ~ '^[0-9a-f]{64}$'), PRIMARY KEY(term_id,section_id)
);
CREATE TABLE catalog_projection (
 section_id uuid PRIMARY KEY, term_id uuid NOT NULL, course_id uuid NOT NULL, section_code varchar(50) NOT NULL,
 course_code varchar(50) NOT NULL, course_name varchar(200) NOT NULL, credits integer NOT NULL CHECK(credits BETWEEN 1 AND 6),
 capacity integer NOT NULL CHECK(capacity BETWEEN 1 AND 1000), snapshot_version bigint NOT NULL CHECK(snapshot_version>=1),
 snapshot_hash char(64) NOT NULL CHECK(snapshot_hash ~ '^[0-9a-f]{64}$'), published_at timestamptz NOT NULL,
 UNIQUE(section_id,term_id,course_id,credits), UNIQUE(section_id,capacity)
);
CREATE INDEX ix_catalog_projection_term ON catalog_projection(term_id);
CREATE TABLE catalog_schedule_projection (
 section_id uuid NOT NULL REFERENCES catalog_projection(section_id), slot_index integer NOT NULL CHECK(slot_index>=0),
 day_of_week integer NOT NULL CHECK(day_of_week BETWEEN 1 AND 7), start_time time NOT NULL, end_time time NOT NULL,
 PRIMARY KEY(section_id,slot_index), UNIQUE(section_id,day_of_week,start_time,end_time), CHECK(start_time<end_time AND end_time<time '24:00:00')
);
CREATE TABLE seat_ledger (
 section_id uuid PRIMARY KEY, capacity integer NOT NULL CHECK(capacity BETWEEN 1 AND 1000),
 used_seats integer NOT NULL DEFAULT 0 CHECK(used_seats>=0 AND used_seats<=capacity), updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 FOREIGN KEY(section_id,capacity) REFERENCES catalog_projection(section_id,capacity)
);
CREATE TABLE student_term_state (
 student_id uuid NOT NULL, term_id uuid NOT NULL REFERENCES enrollment_terms(term_id), credits integer NOT NULL DEFAULT 0 CHECK(credits BETWEEN 0 AND 24),
 updated_at timestamptz NOT NULL DEFAULT clock_timestamp(), PRIMARY KEY(student_id,term_id)
);
CREATE TABLE enrollment_pair_state (
 student_id uuid NOT NULL, section_id uuid NOT NULL REFERENCES catalog_projection(section_id), pair_version bigint NOT NULL CHECK(pair_version>=1),
 desired_status varchar(20) NOT NULL CHECK(desired_status IN ('ENROLLED','UNENROLLED')), latest_registration_id uuid NOT NULL,
 updated_at timestamptz NOT NULL DEFAULT clock_timestamp(), PRIMARY KEY(student_id,section_id)
);
CREATE TABLE registrations (
 registration_id uuid PRIMARY KEY, student_id uuid NOT NULL, term_id uuid NOT NULL REFERENCES enrollment_terms(term_id),
 section_id uuid NOT NULL, course_id uuid NOT NULL, course_code varchar(50) NOT NULL, credits integer NOT NULL CHECK(credits BETWEEN 1 AND 6),
 status varchar(20) NOT NULL CHECK(status IN ('ACTIVE','CANCELLED')), version bigint NOT NULL CHECK(version>=1),
 enrollment_pair_version bigint NOT NULL CHECK(enrollment_pair_version>=1), student_status_version bigint NOT NULL CHECK(student_status_version>=1),
 eligibility_checked_at timestamptz NOT NULL, registered_at timestamptz NOT NULL, cancelled_at timestamptz,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(), updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 FOREIGN KEY(section_id,term_id,course_id,credits) REFERENCES catalog_projection(section_id,term_id,course_id,credits),
 FOREIGN KEY(student_id,term_id) REFERENCES student_term_state(student_id,term_id),
 FOREIGN KEY(student_id,section_id) REFERENCES enrollment_pair_state(student_id,section_id),
 UNIQUE(registration_id,student_id,section_id),
 CHECK((status='ACTIVE' AND version=1 AND cancelled_at IS NULL) OR (status='CANCELLED' AND version=2 AND cancelled_at IS NOT NULL AND cancelled_at>=registered_at))
);
ALTER TABLE enrollment_pair_state ADD CONSTRAINT fk_pair_latest FOREIGN KEY(latest_registration_id,student_id,section_id)
 REFERENCES registrations(registration_id,student_id,section_id) DEFERRABLE INITIALLY DEFERRED;
CREATE UNIQUE INDEX uq_reg_active_section ON registrations(student_id,section_id) WHERE status='ACTIVE';
CREATE UNIQUE INDEX uq_reg_active_course_term ON registrations(student_id,term_id,course_id) WHERE status='ACTIVE';
CREATE INDEX ix_reg_student_term ON registrations(student_id,term_id,status);
CREATE INDEX ix_reg_section ON registrations(section_id,status);
CREATE INDEX ix_reg_term_cursor ON registrations(term_id,registration_id);
CREATE TABLE integrity_blocks (
 block_id uuid PRIMARY KEY, term_id uuid NOT NULL, scope varchar(20) NOT NULL CHECK(scope IN ('TERM','SECTION','STUDENT_TERM')),
 resource_id uuid NOT NULL, reason varchar(100) NOT NULL, evidence jsonb NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(), resolved_at timestamptz,
 CHECK(scope<>'TERM' OR resource_id=term_id)
);
CREATE UNIQUE INDEX uq_integrity_open ON integrity_blocks(term_id,scope,resource_id) WHERE resolved_at IS NULL;
CREATE FUNCTION protect_enrollment_term() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF OLD.lifecycle_status='CLOSED' AND NEW IS DISTINCT FROM OLD THEN RAISE EXCEPTION 'closed term immutable' USING ERRCODE='23514'; END IF;
 IF ROW(NEW.term_id,NEW.manifest_version,NEW.manifest_hash,NEW.registration_open_at,NEW.registration_close_at,NEW.payment_due_at,NEW.fee_policy_id,NEW.unit_price_vnd,NEW.expected_section_count)
 IS DISTINCT FROM ROW(OLD.term_id,OLD.manifest_version,OLD.manifest_hash,OLD.registration_open_at,OLD.registration_close_at,OLD.payment_due_at,OLD.fee_policy_id,OLD.unit_price_vnd,OLD.expected_section_count) THEN
 RAISE EXCEPTION 'immutable term snapshot' USING ERRCODE='23514'; END IF;
 IF NEW.lifecycle_status<>OLD.lifecycle_status AND NOT ((OLD.lifecycle_status='PREPARING' AND NEW.lifecycle_status='READY') OR (OLD.lifecycle_status='READY' AND NEW.lifecycle_status IN ('OPEN','CLOSED')) OR (OLD.lifecycle_status='OPEN' AND NEW.lifecycle_status='CLOSED')) THEN
 RAISE EXCEPTION 'invalid lifecycle transition' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_enrollment_term BEFORE UPDATE ON enrollment_terms FOR EACH ROW EXECUTE FUNCTION protect_enrollment_term();
CREATE FUNCTION protect_registration() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF OLD.status='CANCELLED' AND NEW IS DISTINCT FROM OLD THEN RAISE EXCEPTION 'cancelled registration immutable' USING ERRCODE='23514'; END IF;
 IF ROW(NEW.registration_id,NEW.student_id,NEW.term_id,NEW.section_id,NEW.course_id,NEW.course_code,NEW.credits,NEW.student_status_version,NEW.eligibility_checked_at,NEW.registered_at,NEW.created_at)
 IS DISTINCT FROM ROW(OLD.registration_id,OLD.student_id,OLD.term_id,OLD.section_id,OLD.course_id,OLD.course_code,OLD.credits,OLD.student_status_version,OLD.eligibility_checked_at,OLD.registered_at,OLD.created_at) THEN
 RAISE EXCEPTION 'immutable registration fields' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_registration_guard BEFORE UPDATE ON registrations FOR EACH ROW EXECUTE FUNCTION protect_registration();
CREATE TABLE inbox_events (
 consumer_name varchar(100) NOT NULL, event_id uuid NOT NULL, event_type varchar(100) NOT NULL,
 payload_hash char(64) NOT NULL CHECK(payload_hash ~ '^[0-9a-f]{64}$'), processed_at timestamptz NOT NULL,
 outcome varchar(20) NOT NULL CHECK(outcome IN ('APPLIED','IGNORED_STALE','IGNORED_EQUAL')),
 PRIMARY KEY(consumer_name,event_id)
);
CREATE TABLE dead_messages (
 dead_message_id uuid PRIMARY KEY, event_id uuid, source_queue varchar(200) NOT NULL,
 routing_key varchar(200), payload_hash char(64) NOT NULL CHECK(payload_hash ~ '^[0-9a-f]{64}$'),
 protected_payload bytea, error_code varchar(100) NOT NULL,
 status varchar(20) NOT NULL DEFAULT 'OPEN' CHECK(status IN ('OPEN','RESOLVED')),
 received_at timestamptz NOT NULL DEFAULT clock_timestamp(), resolved_at timestamptz, resolved_by varchar(500),
 CHECK((status='RESOLVED')=(resolved_at IS NOT NULL AND resolved_by IS NOT NULL))
);
CREATE UNIQUE INDEX uq_dead_dedupe ON dead_messages(source_queue,payload_hash,error_code);
CREATE TABLE outbox_events (
 event_id uuid PRIMARY KEY, event_type varchar(100) NOT NULL, aggregate_type varchar(100) NOT NULL,
 aggregate_id uuid NOT NULL, aggregate_version bigint NOT NULL CHECK (aggregate_version>=1),
 routing_key varchar(200) NOT NULL, correlation_id uuid NOT NULL, payload jsonb NOT NULL,
 payload_hash char(64) NOT NULL CHECK (payload_hash ~ '^[0-9a-f]{64}$'), occurred_at timestamptz NOT NULL,
 status varchar(20) NOT NULL CHECK (status IN ('PENDING','PUBLISHING','PUBLISHED')),
 attempts bigint NOT NULL DEFAULT 0 CHECK (attempts>=0), next_attempt_at timestamptz NOT NULL,
 lease_until timestamptz, claim_token uuid, last_error_code varchar(100), published_at timestamptz,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 CHECK ((status='PUBLISHING')=(lease_until IS NOT NULL AND claim_token IS NOT NULL)),
 CHECK ((lease_until IS NULL)=(claim_token IS NULL)),
 CHECK ((status='PUBLISHED')=(published_at IS NOT NULL)),
 UNIQUE(aggregate_type,aggregate_id,aggregate_version,event_type)
);
CREATE INDEX ix_outbox_due ON outbox_events(status,next_attempt_at);
CREATE INDEX ix_outbox_lease ON outbox_events(status,lease_until);
CREATE INDEX ix_outbox_aggregate ON outbox_events(aggregate_type,aggregate_id,aggregate_version);
CREATE FUNCTION protect_outbox_payload() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF ROW(NEW.event_id,NEW.event_type,NEW.aggregate_type,NEW.aggregate_id,NEW.aggregate_version,NEW.routing_key,NEW.correlation_id,NEW.payload,NEW.payload_hash,NEW.occurred_at,NEW.created_at)
 IS DISTINCT FROM ROW(OLD.event_id,OLD.event_type,OLD.aggregate_type,OLD.aggregate_id,OLD.aggregate_version,OLD.routing_key,OLD.correlation_id,OLD.payload,OLD.payload_hash,OLD.occurred_at,OLD.created_at) THEN
  RAISE EXCEPTION 'immutable outbox payload' USING ERRCODE='23514';
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_outbox_immutable BEFORE UPDATE ON outbox_events FOR EACH ROW EXECUTE FUNCTION protect_outbox_payload();
CREATE TABLE idempotency_requests (
 request_id uuid PRIMARY KEY, principal_issuer varchar(500) NOT NULL, principal_subject varchar(255) NOT NULL,
 http_method varchar(10) NOT NULL, resource_path varchar(500) NOT NULL,
 idempotency_key varchar(128) NOT NULL CHECK(idempotency_key ~ '^[A-Za-z0-9_.:-]{1,128}$'),
 request_hash char(64) NOT NULL CHECK(request_hash ~ '^[0-9a-f]{64}$'),
 resource_id uuid,
 response_status integer, response_body jsonb, response_headers jsonb NOT NULL DEFAULT '{}'::jsonb,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(), expires_at timestamptz,
 UNIQUE(principal_issuer,principal_subject,http_method,resource_path,idempotency_key),
 CHECK(response_status IS NULL OR response_status BETWEEN 200 AND 299),
 CHECK(response_status IS NULL OR response_status=204 OR (response_body IS NOT NULL AND response_body<>'null'::jsonb)),
 CHECK(response_status IS DISTINCT FROM 204 OR response_body IS NULL),
 CHECK(jsonb_typeof(response_headers)='object'),
 CHECK(expires_at IS NULL OR expires_at>=created_at)
);
CREATE INDEX ix_idempotency_expiry ON idempotency_requests(expires_at);
-- A provisional claim is allowed only inside an uncommitted transaction.
CREATE FUNCTION require_completed_idempotency() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF EXISTS(SELECT 1 FROM idempotency_requests WHERE request_id=NEW.request_id
           AND (resource_id IS NULL OR response_status IS NULL)) THEN
  RAISE EXCEPTION 'incomplete idempotency claim cannot commit' USING ERRCODE='23514';
 END IF;
 RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER tr_idempotency_complete AFTER INSERT OR UPDATE ON idempotency_requests
 DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION require_completed_idempotency();
CREATE TABLE audit_records (
 audit_id uuid PRIMARY KEY, actor_issuer varchar(500) NOT NULL, actor_subject varchar(255) NOT NULL,
 action varchar(100) NOT NULL, resource_id uuid, correlation_id uuid NOT NULL, outcome varchar(30) NOT NULL,
 reason varchar(1000), metadata jsonb NOT NULL DEFAULT '{}'::jsonb, created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX ix_audit_resource ON audit_records(resource_id,created_at);
```

### billing_db — `V1__initial_schema.sql`

```sql
-- Flyway migration for billing_db only. Run once using migration account.
CREATE TABLE term_fee_policies (
 fee_policy_id uuid PRIMARY KEY, term_id uuid NOT NULL UNIQUE, unit_price_vnd bigint NOT NULL CHECK(unit_price_vnd>0 AND unit_price_vnd<=375299968947541),
 currency char(3) NOT NULL CHECK(currency='VND'), status varchar(20) NOT NULL CHECK(status IN ('DRAFT','FROZEN')),
 version bigint NOT NULL CHECK(version>=1), frozen_at timestamptz, created_at timestamptz NOT NULL DEFAULT clock_timestamp(), updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 CHECK((status='FROZEN')=(frozen_at IS NOT NULL))
);
CREATE FUNCTION protect_frozen_policy() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF OLD.status='FROZEN' AND NEW IS DISTINCT FROM OLD THEN RAISE EXCEPTION 'frozen fee policy immutable' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_fee_guard BEFORE UPDATE ON term_fee_policies FOR EACH ROW EXECUTE FUNCTION protect_frozen_policy();
CREATE TABLE audit_records (
 audit_id uuid PRIMARY KEY, actor_issuer varchar(500) NOT NULL, actor_subject varchar(255) NOT NULL,
 action varchar(100) NOT NULL, resource_id uuid, correlation_id uuid NOT NULL, outcome varchar(30) NOT NULL,
 reason varchar(1000), metadata jsonb NOT NULL DEFAULT '{}'::jsonb, created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX ix_audit_resource ON audit_records(resource_id,created_at);
```

### Additive inbox ordering migrations

Catalog and Enrollment retain the V1 definitions above and apply the service-owned V2 references for append-only inbox metadata and lookup. [Catalog V2](../../reference-migrations/catalog/V2__inbox_ordering_metadata.sql) · [Enrollment V2](../../reference-migrations/enrollment/V2__inbox_ordering_metadata.sql)

## Appendix B — Full computed S1 event examples

### enrollment-cancelled-v1

```json
{
  "eventId": "0000006b-0000-4000-8000-000000000001",
  "eventType": "EnrollmentCancelled.v1",
  "occurredAt": "2026-12-03T03:00:00Z",
  "correlationId": "000000cf-0000-4000-8000-000000000001",
  "causationId": null,
  "aggregateType": "Registration",
  "aggregateId": "00000005-0000-4000-8000-000000000001",
  "aggregateVersion": 2,
  "producer": "enrollment-service",
  "data": {
    "registrationId": "00000005-0000-4000-8000-000000000001",
    "studentId": "00000001-0000-4000-8000-000000000001",
    "termId": "00000002-0000-4000-8000-000000000001",
    "sectionId": "00000003-0000-4000-8000-000000000001",
    "courseId": "00000004-0000-4000-8000-000000000001",
    "courseCode": "DBI101",
    "credits": 3,
    "status": "CANCELLED",
    "enrollmentPairVersion": 2,
    "registeredAt": "2026-12-02T03:00:00Z",
    "cancelledAt": "2026-12-03T03:00:00Z"
  }
}
```

### enrollment-created-v1

```json
{
  "eventId": "0000006a-0000-4000-8000-000000000001",
  "eventType": "EnrollmentCreated.v1",
  "occurredAt": "2026-12-02T03:00:00Z",
  "correlationId": "000000ce-0000-4000-8000-000000000001",
  "causationId": null,
  "aggregateType": "Registration",
  "aggregateId": "00000005-0000-4000-8000-000000000001",
  "aggregateVersion": 1,
  "producer": "enrollment-service",
  "data": {
    "registrationId": "00000005-0000-4000-8000-000000000001",
    "studentId": "00000001-0000-4000-8000-000000000001",
    "termId": "00000002-0000-4000-8000-000000000001",
    "sectionId": "00000003-0000-4000-8000-000000000001",
    "courseId": "00000004-0000-4000-8000-000000000001",
    "courseCode": "DBI101",
    "credits": 3,
    "status": "ACTIVE",
    "enrollmentPairVersion": 1,
    "registeredAt": "2026-12-02T03:00:00Z",
    "cancelledAt": null
  }
}
```

### section-published-v1

```json
{
  "eventId": "00000066-0000-4000-8000-000000000001",
  "eventType": "SectionPublished.v1",
  "occurredAt": "2026-11-30T02:00:00Z",
  "correlationId": "000000ca-0000-4000-8000-000000000001",
  "causationId": null,
  "aggregateType": "Section",
  "aggregateId": "00000003-0000-4000-8000-000000000001",
  "aggregateVersion": 2,
  "producer": "catalog-service",
  "data": {
    "sectionId": "00000003-0000-4000-8000-000000000001",
    "termId": "00000002-0000-4000-8000-000000000001",
    "courseId": "00000004-0000-4000-8000-000000000001",
    "sectionCode": "DBI101-01",
    "courseCode": "DBI101",
    "courseName": "Database Systems",
    "credits": 3,
    "capacity": 40,
    "snapshotVersion": 2,
    "scheduleSlots": [
      {
        "dayOfWeek": 2,
        "startTime": "07:00:00",
        "endTime": "09:00:00"
      }
    ],
    "snapshotHash": "38fa74651ceea41a350d19409188339f99355fd3ac375a0b509e704b0a395e66",
    "publishedAt": "2026-11-30T02:00:00Z"
  }
}
```

### student-status-changed-v1

```json
{
  "eventId": "00000065-0000-4000-8000-000000000001",
  "eventType": "StudentStatusChanged.v1",
  "occurredAt": "2026-11-30T01:00:00Z",
  "correlationId": "000000c9-0000-4000-8000-000000000001",
  "causationId": null,
  "aggregateType": "Student",
  "aggregateId": "00000001-0000-4000-8000-000000000001",
  "aggregateVersion": 1,
  "producer": "student-service",
  "data": {
    "studentId": "00000001-0000-4000-8000-000000000001",
    "status": "ACTIVE",
    "statusVersion": 1
  }
}
```

### term-registration-closed-v1

```json
{
  "eventId": "0000006c-0000-4000-8000-000000000001",
  "eventType": "TermRegistrationClosed.v1",
  "occurredAt": "2026-12-15T10:00:00Z",
  "correlationId": "000000d0-0000-4000-8000-000000000001",
  "causationId": null,
  "aggregateType": "EnrollmentTerm",
  "aggregateId": "00000002-0000-4000-8000-000000000001",
  "aggregateVersion": 4,
  "producer": "enrollment-service",
  "data": {
    "termId": "00000002-0000-4000-8000-000000000001",
    "registrationOpenAt": "2026-12-01T01:00:00Z",
    "registrationCloseAt": "2026-12-15T10:00:00Z",
    "paymentDueAt": "2026-12-31T16:59:59Z",
    "feePolicyId": "00000006-0000-4000-8000-000000000001",
    "unitPriceVnd": 450000,
    "readyAt": "2026-11-30T08:00:02Z",
    "openedAt": "2026-12-01T01:00:00Z",
    "closedAt": "2026-12-15T10:00:00Z",
    "closureId": "00000015-0000-4000-8000-000000000001",
    "registrationCount": 0,
    "snapshotHash": "4f53cda18c2baa0c0354bb5f9a3ecbe5ed12ab4d8e11ba873c2f11161202b945",
    "status": "CLOSED",
    "termVersion": 4
  }
}
```

### term-registration-opened-v1

```json
{
  "eventId": "00000069-0000-4000-8000-000000000001",
  "eventType": "TermRegistrationOpened.v1",
  "occurredAt": "2026-12-01T01:00:00Z",
  "correlationId": "000000cd-0000-4000-8000-000000000001",
  "causationId": null,
  "aggregateType": "EnrollmentTerm",
  "aggregateId": "00000002-0000-4000-8000-000000000001",
  "aggregateVersion": 3,
  "producer": "enrollment-service",
  "data": {
    "termId": "00000002-0000-4000-8000-000000000001",
    "registrationOpenAt": "2026-12-01T01:00:00Z",
    "registrationCloseAt": "2026-12-15T10:00:00Z",
    "paymentDueAt": "2026-12-31T16:59:59Z",
    "feePolicyId": "00000006-0000-4000-8000-000000000001",
    "unitPriceVnd": 450000,
    "readyAt": "2026-11-30T08:00:02Z",
    "openedAt": "2026-12-01T01:00:00Z",
    "closedAt": null,
    "closureId": null,
    "registrationCount": null,
    "snapshotHash": null,
    "status": "OPEN",
    "termVersion": 3
  }
}
```

### term-registration-prepared-v1

```json
{
  "eventId": "00000067-0000-4000-8000-000000000001",
  "eventType": "TermRegistrationPrepared.v1",
  "occurredAt": "2026-11-30T08:00:00Z",
  "correlationId": "000000cb-0000-4000-8000-000000000001",
  "causationId": null,
  "aggregateType": "CatalogTerm",
  "aggregateId": "00000002-0000-4000-8000-000000000001",
  "aggregateVersion": 3,
  "producer": "catalog-service",
  "data": {
    "termId": "00000002-0000-4000-8000-000000000001",
    "manifestVersion": 1,
    "registrationOpenAt": "2026-12-01T01:00:00Z",
    "registrationCloseAt": "2026-12-15T10:00:00Z",
    "paymentDueAt": "2026-12-31T16:59:59Z",
    "expectedSections": [
      {
        "sectionId": "00000003-0000-4000-8000-000000000001",
        "snapshotVersion": 2,
        "snapshotHash": "38fa74651ceea41a350d19409188339f99355fd3ac375a0b509e704b0a395e66"
      }
    ],
    "manifestHash": "7279f10284a2beafcfdb25143251d8228cccf850a5fb8c262f1d14e5f0faf732",
    "feePolicy": {
      "feePolicyId": "00000006-0000-4000-8000-000000000001",
      "unitPriceVnd": 450000,
      "currency": "VND",
      "status": "FROZEN",
      "version": 2
    }
  }
}
```

### term-registration-ready-v1

```json
{
  "eventId": "00000068-0000-4000-8000-000000000001",
  "eventType": "TermRegistrationReady.v1",
  "occurredAt": "2026-11-30T08:00:02Z",
  "correlationId": "000000cc-0000-4000-8000-000000000001",
  "causationId": null,
  "aggregateType": "EnrollmentTerm",
  "aggregateId": "00000002-0000-4000-8000-000000000001",
  "aggregateVersion": 2,
  "producer": "enrollment-service",
  "data": {
    "termId": "00000002-0000-4000-8000-000000000001",
    "registrationOpenAt": "2026-12-01T01:00:00Z",
    "registrationCloseAt": "2026-12-15T10:00:00Z",
    "paymentDueAt": "2026-12-31T16:59:59Z",
    "feePolicyId": "00000006-0000-4000-8000-000000000001",
    "unitPriceVnd": 450000,
    "readyAt": "2026-11-30T08:00:02Z",
    "openedAt": null,
    "closedAt": null,
    "closureId": null,
    "registrationCount": null,
    "snapshotHash": null,
    "status": "READY",
    "termVersion": 2
  }
}
```

## Appendix C — Machine-readable contract inventory

These complete active-scope contract files are supplied alongside the plan to prevent divergent copies. Validate and merge/rename into canonical SDD paths during T-009/T-010.

- `contracts/openapi/billing-s0-s1-v1.yaml`
- `contracts/openapi/catalog-s0-s1-v1.yaml`
- `contracts/openapi/enrollment-s0-s1-v1.yaml`
- `contracts/openapi/student-s0-s1-v1.yaml`
- `contracts/asyncapi/university-events-v1.yaml`
- `contracts/json-schema/enrollment-cancelled-v1.json`
- `contracts/json-schema/enrollment-created-v1.json`
- `contracts/json-schema/event-envelope-v1.json`
- `contracts/json-schema/integration-status-changed-v1.json`
- `contracts/json-schema/invoice-issued-v1.json`
- `contracts/json-schema/payment-recorded-v1.json`
- `contracts/json-schema/section-published-v1.json`
- `contracts/json-schema/student-status-changed-v1.json`
- `contracts/json-schema/term-registration-closed-v1.json`
- `contracts/json-schema/term-registration-opened-v1.json`
- `contracts/json-schema/term-registration-prepared-v1.json`
- `contracts/json-schema/term-registration-ready-v1.json`
- `infra/rabbitmq/definitions.json`
