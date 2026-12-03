# Feature Specification: S0–S1 — Foundation, Student, Catalog, Enrollment

**Feature directory**: specs/s0-s1 | **Baseline**: SDD v2.0 | **Status**: owner ratified plan §1 on 2026-11-26 | **Created**: 2026-11-26

## 1. Scope and authority
S0 provides reproducible build, isolated databases, IAM, gateway, topology, contracts, test harness and CI. S1 implements Student identity/eligibility, Catalog management and durable preparation, minimal Billing fee policy freeze, Enrollment snapshots/registration/cancellation/closing and authoritative final snapshot. No draft invoice, payment, Analytics rules, Moodle mutation, SOAP simulator business logic or complete UI in S1. Queues for later consumers exist and retain messages. S0 contract gate includes all SDD public/internal/event/SOAP contracts; active S1 OpenAPI and full event schemas are supplied in package; later REST and SOAP files must be extracted from SDD and validated during S0, not invented. SDD §32 overrides any ambiguous original sprint labels. Read plan §1 correction gate before tasks.

Actors: STUDENT, ACADEMIC_ADMIN, FINANCE_ADMIN (fee policy only), SYSTEM_ADMIN (no S1 mutation), service identities (explicit scopes). Core source of truth: Student identity/eligibility; Catalog metadata/manifest; Billing fee policy; Enrollment lifecycle, counters and registrations.

## 2. User stories and acceptance (Given / When / Then)

### US-01 [P1] Reproducible foundation (S0)
As a developer, I can start the version-pinned demo on Windows 11/Docker Desktop without data corruption or manual schema edits.
- Given fresh volumes, when bootstrap runs twice, then databases/users, Keycloak realm/client identities, exchanges/queues/bindings and seed identities are consistent; no duplicate resources, reset or lost data.
- Given valid credentials, when each service opens its own DB, then only that DB/schema is accessible; runtime user cannot DDL; Flyway validates migrations; cross-DB connection denied (AT-102).
- Given broker with durable topology, when it restarts, persistent messages recover; unavailable broker does not make healthy core write service unready (AT-76,110,114,157).
- Given Docker or compatibility fails, S0 is BLOCKED; no claim of passing; exact image digests and resolved BOMs recorded.

### US-02 [P1] Student self identity and eligibility
As a student, I can read my profile, and registration evaluates my eligibility without client-controlled identity.
- Given valid STUDENT JWT, GET /api/v1/me returns mapped student only; wrong role 403, invalid/expired/wrong-aud 401, unknown mapping 404 (AT-22,23,98–100).
- Given service identity with student.eligibility.read, GET eligibility returns status and version from same row plus checkedAt; eligible iff ACTIVE. Student credentials cannot access internal API.
- Given an authorized service with student.identity.read, resolve the exact opaque, case-sensitive ASCII subject (1–255 characters) under the configured issuer. Decode the path segment once and preserve its value.
- Given seeded student creation/status change, status history and StudentStatusChanged.v1 commit atomically; repeated seed is a no-op. Identity (issuer,sub) immutable. No public status-write endpoint.
- Given INACTIVE, new registration rejects 422; accepted snapshot decision remains valid if status changes after decision (AT-124); own cancellation allowed (AT-125).

### US-03 [P1] Manage and publish catalog
As ACADEMIC_ADMIN I create and patch draft terms/courses/sections, then publish an immutable section.
- Given valid draft term, dates satisfy open < close < due; draft section capacity 1..1000, credits 1..6, at least one valid weekly slot, day 1..7, same-day start < end, no overlap; duplicate codes rejected.
- Given PATCH, missing If-Match → 428, stale → 412; unknown fields → 400; semantic invalid config → 422. First publish locks term, section and course, then freezes the snapshot, emits SectionPublished.v1 and records audit in one transaction. After authentication, authorization and request validation, repeated publish returns HTTP 200 with the stored PUBLISHED representation and ETag regardless of manifest lock, without a mutation, version increment, outbox event or mutation audit. Publishing DRAFT in a locked term or editing a published section returns 409 IMMUTABLE_RESOURCE (AT-39,146,147).
- Given student reads catalog, show prepared terms and published sections only; not authoritative seat counts; stable pagination (page=0,size=20,max=100), filter termId. Catalog never reads Enrollment DB.
- Given simultaneous course code edit vs publish, course row serialization means published course code cannot change afterwards. Given section add/patch vs prepare, parent-term lock serializes; after manifest locked, no edit/add (AT-120).

### US-04 [P1] Freeze fee and prepare registration term
As FINANCE_ADMIN, I configure a fee policy; as ACADEMIC_ADMIN, I prepare the term only when snapshots are complete.
- Given DRAFT policy, PUT fee-policy creates (201) or updates (200, If-Match); Billing owns it. Freeze returns existing FROZEN policy or creates default 450000 VND/credit if absent. Freeze and concurrent PUT serialize; no update after freeze (AT-56,116,133).
- Given term with 1..1000 sections all PUBLISHED, POST prepare locks immutable manifest and creates unique durable job; returns 202. Retry same job; no network under term lock. Worker calls idempotent Billing freeze outside TX, then persists evidence+TermRegistrationPrepared.v1+PREPARED+job SUCCESS in one TX. Crash after remote freeze resumes same policy (AT-116).
- Given manifest arrives before snapshots or vice versa, Enrollment creates exact immutable projections/seat ledgers, matches expected section IDs/versions/hashes; unexpected/conflicting payload quarantined and blocks READY. No silent partial opening (AT-38,117–120,132).
- Given all required items and fee evidence, PREPARING→READY produces one TermRegistrationReady.v1. Catalog updates lifecycle projection using versioned full state. If readiness completes after deadline, READY can close but cannot open (AT-123).

### US-05 [P1] Open and close registration
As ACADEMIC_ADMIN, I open a READY term during window and trigger closing at/after closeAt; scheduler recovers after restart.
- Given READY, now in [openAt,closeAt), open transitions once; repeat returns same state. If missing readiness, 409 TERM_NOT_READY; before window 409 REGISTRATION_NOT_OPEN; at/after close 409 REGISTRATION_CLOSED. No reopen. Catalog projection cannot override authoritative Enrollment.
- Given OPEN/READY, at/after closeAt, close acquires exclusive term lock; waits for admitted registration transactions; reads final ACTIVE rows, count and canonical hash, creates closureId and Closed event in same TX. Before closeAt → 409 CLOSING_NOT_ALLOWED_YET. READY never opened closes with empty snapshot (AT-121,122).
- Given request admitted just before closeAt but commits later, final snapshot includes it; request waiting until after cutoff rejects. Two close calls create exactly one closureId and event; cancellation admitted before close reflected (AT-33–37,40).
- Given CLOSED, internal snapshot API accepts only exact closureId; UUID-ordered cursor max 100; count stable; mismatched cursor rejected. No writes after CLOSED (AT-129). Invoice issuance not performed in S1.

### US-06 [P1] Register a section safely
As STUDENT, I register a section with one key and get local success independently of RabbitMQ/ESB.
- Given ACTIVE eligibility, OPEN term and valid section, no duplicate, no schedule conflict, sum <=24 and seat available, POST with sectionId only + Idempotency-Key commits one ACTIVE registration, counters, pair desired state, event and stored response atomically; 201 PENDING external sync (AT-01).
- Given 100 distinct eligible students contend for last seat, exactly one success, one counter increment (AT-02). Given same student concurrently registers sections exceeding credit limit, committed total <=24 (AT-03,27). Given same section/course or overlapping slot, correct 409 (AT-04,41–43). Adjacent slots allowed. Availability is not a reservation.
- Given same successful key/body, return original 201 even after close/Student outage; conflicting body 409; concurrent same key at most one effect; timeout waiting for claim 409 REQUEST_IN_PROGRESS; lost response retry same key (AT-05,06,28–30).
- Given Student timeout/unavailable, 503 and no DB mutation; eligibility >5s at decision returns 503 ELIGIBILITY_EXPIRED (AT-07,45). Remote eligibility snapshot semantics accepted; no lock held during HTTP.
- Given DB lock timeout/deadlock, full rollback, retry at most once within 5s total deadline if eligibility fresh; otherwise 503. If outbox insert fails, all roll back. Rabbit unavailable leaves committed outbox (AT-46,47,114,115).

### US-07 [P1] Cancel and re-enroll
As STUDENT I cancel my own ACTIVE registration before closing without double counter effects.
- Given owner and OPEN window, DELETE → 204, status CANCELLED, version 2, seats/credits decremented once, pairVersion increments, Cancelled event atomic (AT-08 core part). Already CANCELLED →204 even after close. ACTIVE after close →409 REGISTRATION_CLOSED (AT-09,126).
- Given two DELETEs or competing Create/Cancel, shared lock order and re-read ensure no negative counters and no duplicate ACTIVE (AT-31,32). Given wrong owner, 404 no PII. INACTIVE may cancel.
- Given canceled registration and valid new command before close, new registrationId/version 1, new idempotency key, pairVersion monotonically increases, original CANCELLED immutable (AT-44). Later ESB must use pair version; remote proof deferred S3 (AT-83).

### US-08 [P1] Durable messaging and observability
As an operator, I can recover pending events and identify invalid state without editing core rows directly.
- Given outbox commit, publish stable ID with persistent message + confirm/mandatory handling; NACK/return/timeout leaves pending; crash after claim/publish recovered by lease; duplicate safe (AT-12,13 core,61–68,156).
- Given snapshot/lifecycle events out of order, valid full-state newest wins; duplicate eventId same payload no-op; conflict/equal-version different content quarantine; ACK only after local DB commit (AT-70–76,119,140,148,149,159).
- Given counters disagree with ACTIVE rows, record integrity block under consistent locks, reject affected writes 503 RESOURCE_INTEGRITY_BLOCKED, no silent fix (AT-150). Closing blocked if affected term not verified. Alerts here operational, Analytics rule implementation S4.
- Given broker/consumer DB failure, no lost events or hot retry; DLQ safe and archive retained; liveness not tied to remote, readiness core-specific (AT-73,74,157).

## 3. Requirements catalogue and traceability
| ID | Requirement | NV / AT |
|---|---|---|
| S0-FR-01 | Maven/Java21, Compose, pinned versions and reproducible CI bootstrap | ADR-10; AT-110 |
| S0-FR-02 | Isolated DB credentials, Flyway, no DDL runtime, PostgreSQL actual tests | ADR-04; AT-102 |
| S0-FR-03 | Full SDD contracts validate, durable Rabbit topology and safe DLX | NV-11,18,19; AT-61–76,148 |
| S0-FR-04 | Keycloak user/service clients, scoped authorization, Gateway routing | AT-22,23,98–100,109 |
| S1-FR-01 | Student profile, eligibility, cohort, seed history/event | NV-05; AT-07,124,125 |
| S1-FR-02 | Catalog draft CRUD (no deletion), publish and immutable snapshot | NV-04,07; AT-39,120,146,147 |
| S1-FR-03 | Fee policy configure/freeze and durable prepare job | NV-13; AT-56,116,132,133 |
| S1-FR-04 | Exact manifest/snapshot/seat readiness | NV-07,13; AT-38,117–119 |
| S1-FR-05 | Open/close lifecycle and barrier | NV-06,14,24; AT-33–37,40,121–123 |
| S1-FR-06 | Create registration, validations, correct counters | NV-01–06,15; AT-01–04,27,41–43,45–47 |
| S1-FR-07 | Idempotent create with canonical hash and retention | NV-17; AT-05,06,28–30 |
| S1-FR-08 | Cancel and re-enroll under same lock order | NV-01–04,10,15,20; AT-08,09,31,32,44,125,126 |
| S1-FR-09 | Authoritative status, availability, list, ownership, final snapshot | NV-14,24; AT-22,129 |
| S1-FR-10 | Atomic publisher/inbox, archive/quarantine, reconciliation block | NV-11,12,15,18,19; AT-12,13,61–76,114,115,148–150,156,157,159 |

## 4. Business policies / edge-case oracle
- Time: UTC timestamp with 0–6 fractional digits and Z; weekly local Asia/Ho_Chi_Minh time HH:mm:ss. Same weekday overlap: startA<endB && startB<endA. No overnight/alternate weeks/cross-term conflicts. Credits fixed 24, section 1..6, capacity 1..1000. JSON integers follow the safe integer range. Unit fee is 1..375299968947541 integer VND per credit.
- Error order for create: auth & syntax → committed idempotency → eligibility → resource/term/window → snapshot → duplicate section → duplicate course → schedule → credit → capacity. 409 for business conflicts; 422 inactive/invalid config; 503 dependencies/integrity. Unknown resource or wrong owner 404; 401 invalid token, 403 valid token wrong role/scope; 400 unknown JSON field/invalid ID/duplicate keys/invalid cursor. 413 >65536 bytes; 429 rate limit.
- Snapshot final hash uses canonical JSON rows sorted by lowercase UUID. SHA-256 of UTF-8 `[]` is `4f53cda18c2baa0c0354bb5f9a3ecbe5ed12ab4d8e11ba873c2f11161202b945`.
- Idempotency retention max(success+24h, closeAt+7d); no permanent cache of failures; request hash includes canonical method/path/body. No ID regeneration on retry; DELETE natural idempotency.
- Unknown section or term and a section outside the expected term return 404 RESOURCE_NOT_FOUND. A valid section projection for the expected term with both the term row and manifest pending returns 409 SECTION_NOT_READY for registration. Availability retains its existing 409 while awaiting the manifest. Closed term status is authoritative. When an OPEN term reaches its deadline, registration rejects new writes and the scheduler closes the term.
- Student identity, eligibility and token calls share the five-second command deadline. Cancel requires identity. Eligibility requires a two-second call timeout, a non-future UTC checkedAt no more than five seconds before DB decisionTime and monotonic age at most five seconds. All remote calls precede write locks.
- If a missing mandatory row prevents taking all locks, use PostgreSQL `clock_timestamp()` immediately after detecting the absence and check TTL before returning the resource error. This branch terminates without business mutations or fabricated rows. Lock timeout, deadlock and infrastructure errors are handled separately. For a potentially successful registration, check freshness with the DB clock after all required locks.
- Enrollment events contain full registration snapshot; Create version 1, Cancel version 2; pairVersion across re-registration. No synchronous ESB effects; queues for deferred consumers durable. Catalog lifecycle projection can lag; use authoritative admin query.
- No prerequisite, grade, refund, partial payment, new service, remote mutation, automatic correction of integrity incident or closed-term rewrite.
- A successful idempotent command stores resourceId, request hash, original status, body and stable headers with the effect in the same local transaction. The deferred check rejects incomplete claims. A replay returns the original response even after the registration changes state.
- Administrative and sensitive commands follow the durable audit protocol in SDD §27.9. Verify actor identity, correlation, retained outcome, successful atomic audit, rollback on audit failure, separately persisted business rejection where possible and secret redaction.

## 5. Acceptance scenarios / sprint disposition
AT-01–09 are mandatory, with AT-08 partial core scope S1 and Billing effect S2. AT-12/13 publisher and Catalog/Enrollment inbox assertions S1; Billing assertions S2 and Integration S3. The list below supplements US criteria; SDD §31 remains full authoritative expected result. No deferred test may be marked pass.
| AT | Required evidence at S0/S1 |
|---|---|
| 01 | HTTP201, active row, used_seats+1, credits+section, pairVersion1, outbox+1, idem response |
| 02 | 100 distinct eligible students, barrier at seat, exactly one 201, 99 SECTION_FULL (no unexpected timeout in deterministic correctness fixture), final counters |
| 03 | 2 concurrent same student with preexisting 21 credits and two nonoverlapping 3-credit sections: one succeeds, one CREDIT_LIMIT_EXCEEDED, total24 |
| 04 | Parameterize same section, same course different section, overlap; error codes respectively ALREADY_ENROLLED, SUBJECT_DUPLICATE, SCHEDULE_CONFLICT |
| 05,06 | Same key/body returns byte-equivalent JSON and status; different section same key→409, unchanged DB |
| 07 | Student HTTP timeout→503 and no registration/counter/outbox/idem committed |
| 08 | Cancel→204, decrement once, tombstone, event; draft assertion deferred S2 |
| 09 | ACTIVE cancel at/after close→409, no changes |
| 12,13 | Broker stop and crash after publish before marking; core outbox persisted; repeated event same ID; consumer no duplicate local effect; downstream deferred |
| 22,23,98,99,100,102,109 | Real tokens, cross-student, wrong role, expired/wrong aud, internal scope, injection, cross DB, logs; no downstream-only assertions |
| 27–32 | Missing counter row creation, concurrent same key, lost response, retry with Student down, double cancel, create/cancel; database invariant checks |
| 33–37,40 | Boundary decision clocks, timed latch before lock/commit, closing barrier, idempotent transition; snapshot count/hash |
| 38,39 | Missing manifest/snapshot blocks open; frozen section update rejected |
| 41–47 | Adjacent/overlap/multislot, pair version after re-enroll, expired eligibility, lock/deadlock, failed outbox insert rollback |
| 56 | Frozen fee policy mutation rejected |
| 61–68 | Zero route, partial missing binding, ACK+return, timeout, crash claim, consumer crash before/after commit, local effect rollback |
| 70–76 | Version regression, event ID conflict, unsupported schema, DB unavailable, DLQ destination fail, concurrent aggregate, broker restart |
| 110,112,114,115 | Restart persistent volumes; 50 healthy p95 target measured (system-wide rerun S5); broker down core; commit fails no 201 |
| 116–126 | Freeze crash, either manifest order, hash conflict, locked manifest edit/add, early close, never opened, late readiness, eligibility race semantics, inactive cancel, canceled retry |
| 129,132,133 | Wrong closure cursor, fee evidence missing, concurrent configure/freeze |
| 140,145–150 | Closed-before-opened, oversized command, stale/missing ETag, missing binding after validation archive recovery, replay same ID, integrity block |
| 156,157,159 | Expired outbox leases, broker readiness degraded not DOWN, equal-version conflict |

AT-25 and AT-112 share the same healthy core performance gate; report both IDs without double counting. Full AT-111 backup/restore and S5 end-to-end must run later; S0 validates backup runbook and local restart. AT-69 specifically Billing tombstone S2, AT-71/75 generic consumers S1. AT-10/11 and invoice/payment/VOID tests (including AT-57,127,128,130,131,139,144,155) deferred S2. AT-14–21,26,77–97,101,108,113,134–138,141,153,154,158,160 deferred S3–S5 as applicable; AT-24,103–107,142,143 Analytics S4; AT-22/23/98–100 downstream checks rerun after features. S1 success is not system release.

## 6. Non-functional acceptance
- 50 concurrent healthy registrations p95 <2s including auth/eligibility/TX, external sync excluded; deterministic seed, rate limiter controlled, actual hardware & all errors reported. Test last seat separately; no performance exemption of integrity.
- Readiness core DB/init; messaging/external degraded metrics; deadline 5s, lock timeout 1s, statement 3s, gateway 7s; no hidden unbounded retry. Service token and identity calls fit total deadline.
- CI root verification on real Testcontainers, migration validation, contract schema validation with format checking, no skipped tests; report actual exit status. S0 gate includes exact versions/digests, full SDD contract validation and offline Moodle REST contract verification against official Moodle 4.5 sources. Actual instance capability verification is DEFERRED TO S3 and required before implementing the Moodle adapter.
- S1 measures real outbox backlog and age, confirm failure and mandatory return, inbox duplicate and quarantine, integrity discrepancies, lock timeouts and deadlocks, broker degradation, and HTTP latency, request count and error count. An operational alert fires when the oldest unpublished outbox event exceeds 60 seconds. T-043 requires measured evidence.

## 7. Key entities
Student, StudentStatusHistory, Term, Course, Section, ScheduleSlot, PreparationJob, FeePolicy, EnrollmentTerm, TermManifestSection, CatalogProjection, SeatLedger, StudentTermState, EnrollmentPairState, Registration, IdempotencyRequest, OutboxEvent, InboxEvent, DeadMessage, IntegrityBlock, AuditRecord. See plan and exact DDL reference files for ownership/constraints. No new public business API beyond SDD-approved active surface.
