# SDD v2.0 · Project Owner decisions for T-002

Approved by the SDU Project Owner on 2026-11-26 following the S0/S1 consistency analysis. The existing ten ADRs and twenty-four business invariants remain binding. The five domain services and Apache Camel integration layer retain their boundaries.

| Decision | Implementation clarification | Authority and verification |
|---|---|---|
| C-01 | Compute canonical section, manifest and final snapshot hashes. SHA-256 of UTF-8 `[]` is `4f53cda18c2baa0c0354bb5f9a3ecbe5ed12ab4d8e11ba873c2f11161202b945`. | ADR-06, NV-07/14/24, SDD §§11/17/18, T-010/036 |
| C-02, A1 | Claim and finalize idempotency in one local transaction. Allow provisional NULL resource ID and status. Require resource ID and successful response metadata at commit. Replay the original response. | ADR-04, NV-17, SDD §§10.13/14, T-025/032/033 |
| C-03 | Serialize Enrollment manifest and snapshot ingest with a transaction advisory lock by term before the term-row lock, and re-evaluate readiness at each ingest. | ADR-04/06, NV-13/14/19, SDD §12.4, T-028/029 |
| C-04 | Record durable local quarantine, audit and integrity blocks. Roll back partial effects before separate quarantine when necessary. Identical equal versions record IGNORED_EQUAL. | ADR-05/06, NV-11/13/19, SDD §§10.12/10.14/20.4, T-027/029/037 |
| C-05 | Insert first pair only after validation with a preallocated registration ID and a deferred local FK. | ADR-04/06, NV-15/20, SDD §§10/13.4, T-025/033 |
| C-06 | Bound externally serialized integers to safe JSON precision and unit fee to 375299968947541 VND per credit. Reject unsafe amounts with 422. S4-D08 represents only the two Analytics dashboard amount aggregates as exact decimal strings. | ADR-06/07, SDD §§10/11, T-010/022/029 |
| C-07 | Apply a five-second total deadline, two-second eligibility timeout, and both wall-clock and monotonic freshness checks. | NV-05/06, SDD §13.4, T-031/033/038 |
| C-08 | Specify 404 for unknown availability resources, 409 SECTION_NOT_READY while awaiting manifest, 400 INVALID_CURSOR and 409 SNAPSHOT_CONFLICT for snapshot access. | ADR-02/06, SDD §§16.8/17.7, T-009/036 |
| C-09 | Use S1 command and seed IDs. Use the existing registration-status URI for the prepare Location header. S4-D05 resolves the Academic Admin course list. Further resource detail GETs require separate approval. | ADR-02, SDD §§16.2/16.7, T-009/039 |
| C-10 | Stage fee configuration by term UUID. Apply only after authorized freeze and matching prepared manifest. | ADR-02/07, NV-13, SDD §15.1, T-022/024/029 |
| C-11 | Keep delivery-limit 20 on main queues. Set DLQ x-delivery-limit to -1, with controlled replay and backoff. | ADR-05, NV-19, SDD §§19.4/20.4, T-005/027 |
| C-12 | Return 409 DUPLICATE_CODE. Sort S1 lists by ID ascending. Retry transient preparation failures on the same job with 1–60 second backoff. Explicit FAILED job retry is audited. | ADR-02/06, SDD §§9.1/16, T-019/024/039 |
| C-13 | Limit S1 runtime DELETE to draft slots and expired idempotency records. Guard published metadata and retain history. | ADR-04/06, NV-07/24, SDD §10.14, T-004/018/021/032 |
| C-14 | Use one HTTPS issuer with internal DNS or JWKS override and verify the identical issuer claim. | ADR-02/10, SDD §6.3, T-006/007 |
| C-15 | Compare entire canonical envelope for event ID duplicates and canonical data for equal aggregate versions. Constrain registration Create to version 1 and Cancel to version 2. | ADR-05, NV-11/20, SDD §18, T-010/027/033/034 |
| C2 | Use exactly the twelve JSON Schema files in SDD §32. Check each event identity, AsyncAPI reference and validation semantics. | T-010/012/014 |
| C3 | Make audit mandatory for designated administrative and sensitive commands, with local mutation atomicity, truthful rejection audit, verified actors and shared correlation. | SDD §27.9, T-016/019–024/030/033–035/037/043 |
| E1 | Capture application-derived outbox, inbox, integrity, locking, degradation and HTTP metrics. Verify the outbox age alert over 60 seconds and S1 evidence. | SDD §28, T-026/027/037/038/041–043 |

S0 acceptance continues to require the remaining REST and SOAP contracts, version locks, infrastructure and offline Moodle REST contract verification. The [ADR-08 supplement](adr-08-moodle-verification-gates.md) records the 2026-11-27 decision to verify actual Moodle capabilities in S3 before adapter implementation.

## Registration error precedence (T-031)

On 2026-12-03 the Project Owner approved the following clarification of C-07 and C-08 for POST registration.

- A valid local section projection for the expected term with both its manifest and term row pending returns 409 SECTION_NOT_READY. An unknown resource or a section outside the expected term returns 404 RESOURCE_NOT_FOUND. Enrollment derives the expected term internally.
- Keep eligibility ahead of resource rejection. If a required row is absent and prevents taking all locks, sample PostgreSQL `clock_timestamp()` immediately after detecting the absence. Reject future or expired evidence with 503 ELIGIBILITY_EXPIRED before the resource error. This branch performs no business mutation or replacement row insertion.
- For a potentially successful registration, check eligibility freshness after all required locks. Lock timeout, deadlock and infrastructure failure do not count as absence. Existing error mappings, TTL, and lock order apply.

## Registration lock and write order (T-033)

On 2026-12-03 the Project Owner approved limiting SDD §13.2 to lock acquisition. The write sequence in §13.4 governs POST registration and §13.6 continues to govern cancellation.

After taking the required locks and completing validation, POST preallocates the registration ID, inserts the first pair or advances its version, inserts the ACTIVE registration at version 1, increments seats and credits, sets the desired pair state to ENROLLED, appends EnrollmentCreated.v1, persists the successful response and writes the mandatory audit. These effects commit together under READ COMMITTED. HTTP 201 follows a successful commit. Any failure before commit rolls back all effects. The local pair reference remains deferred until commit, so first-pair insertion can precede registration insertion. Cancellation retains registration-before-counters order under §13.6.

Lock order, eligibility TTL, error precedence, transaction boundaries, deferred constraints, invariants and API and event contracts remain binding.

## Student subject path parameter (T-017)

On 2026-11-27 the Project Owner approved an exception to SDD §16.1 under ADR-02 for `GET /internal/v1/students/by-sub/{sub}`. The subject is opaque, case-sensitive ASCII of length 1–255. Treat it as one percent-encoded path segment, decode once, and preserve its exact value. Resolve it only under the configured issuer after verifying the caller's service token, audience, scope and service identity. Business UUIDs, Gateway authorization and NV-01–NV-24 retain their approved rules. Both Student OpenAPI files carry the same exception.

## Catalog preparation job status column (T-018)

On 2026-11-27 the Project Owner confirmed `preparation_jobs.status VARCHAR(30)` under SDD §10.5 and ADR-04. The plan and Catalog Flyway reference use this width. The existing CHECK restricts the column to PENDING, PROCESSING, RETRYING, SUCCESS and FAILED. The status transitions and business invariants retain their approved definitions. Any database that has already applied an earlier migration requires an additive migration under Flyway's immutability rule.

## Catalog section publish retries (T-021)

On 2026-12-02 the Project Owner confirmed HTTP 200 for a repeat publish of a PUBLISHED section, including after manifest lock. The stored representation and ETag are returned without a mutation, version increment, outbox event or mutation audit. A DRAFT section in a locked term returns HTTP 409 IMMUTABLE_RESOURCE. Authentication, authorization, request validation and the term → section → course lock order for first publication apply under ADR-05/06 and NV-07/18.

## Enrollment term lookup and cursor indexes (T-025)

On 2026-12-02 the Project Owner approved the SDD §10.6 definitions for Enrollment V1. Use an unfiltered index on `registrations(term_id, registration_id)` and a single-column index on `catalog_projection(term_id)`. These definitions support term lookup and registration keyset pagination. The final snapshot query still filters for ACTIVE and orders by registration ID under SDD §§12.6, 17.7 and Plan §6. Manifest matching still uses the projection primary key on section ID and term membership checks. Both ACTIVE-only uniqueness constraints, the primary and foreign keys, and the business invariants retain their approved definitions.

Plan Appendix A and the reference SQL change only these two index definitions. The earlier reference was applied in disposable S0 test databases. The first service-owned Enrollment V1 uses the corrected reference. Any persistent database that has already applied V1 requires an additive migration.

## Inbox claim ordering and full-state fingerprints (T-027)

On 2026-12-02 the Project Owner approved the ordering in SDD §20.3. Serialize each consumer/eventId with a stable local transaction advisory lock, then verify any inbox row before taking the existing aggregate locks. The aggregate-scope advisory lock covers absent rows. Determine the final outcome beneath those locks. Insert that outcome before applying the local effect in the same transaction. Runtime retains SELECT and INSERT access, and ACK follows commit of either the accepted outcome or quarantine evidence.

Catalog and Enrollment V2 retain the SHA-256 of all canonical data fields at each observed version in the append-only inbox. The highest APPLIED version determines ordering. Retaining previously observed fingerprints permits detection of conflicting equal-version data after a newer event is applied. Preserve legacy V1 receipts and their envelope hashes. V2 leaves applied migration files intact. JSON object key order has no effect on either digest. Preserve arrays, nulls, and all data fields.

## Enrollment registration progress for Catalog (T-039)

On 2026-12-03 the Project Owner approved extending the existing Enrollment registration-status GET response with authoritative preparation progress. While a term is PREPARING, its lifecycle status and version alone cannot distinguish partial deliveries.

The GET uses documented response headers for progress and retains the exact Lifecycle JSON representation used by open and close. Expected sections come from the frozen Enrollment manifest. Received sections count manifest entries with an exact matching projection by term, section ID, version and hash. The timestamp comes from the authoritative lifecycle row. A PREPARING term past its close boundary reports TERM_NOT_READY in the optional error header. The existing enrollment.term.read scope applies.

The Catalog admin response uses the authoritative status, version, closure and progress when the Enrollment term exists. A DRAFT term or a confirmed absence before Enrollment has a lifecycle record uses null status, version zero and zero received sections with any locally frozen manifest count. A dependency failure or an unexpected absence after a confirmed projection returns 503 DEPENDENCY_UNAVAILABLE. Public Catalog listings use the latest confirmed lifecycle projection.
