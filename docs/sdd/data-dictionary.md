# Data dictionary · S0/S1 approved storage constraints

SDD §10 remains the source for the complete schema inventory. This supplement records the T-002 corrections against the service-owned PostgreSQL reference migrations in `reference-migrations/`. Runtime migrations are adopted in the scheduled service tasks.

| Table and field | Type and constraint | Ownership and use |
|---|---|---|
| `idempotency_requests.resource_id` | UUID. Required at commit. Provisional NULL allowed in the owning transaction. | Common schema. Catalog and Enrollment reference migrations. Identifies the resource in the original successful response. |
| `idempotency_requests.response_status` | Integer 200–299. Required at commit by the same deferred check as resource ID. | HTTP result of the successful effect. |
| `idempotency_requests.request_hash` | Required lowercase SHA-256 hex, 64 characters. | Canonical validated request under SDD §11.2. |
| `idempotency_requests.response_body` | JSONB. Required as actual JSON for completed success other than 204. SQL NULL for 204. | Store the original response body. |
| `idempotency_requests.response_headers` | Required JSONB object, with empty object supported. | Store original stable headers. |
| `enrollment_pair_state.latest_registration_id` | Required UUID with deferred local FK together with student and section IDs. | Enrollment. First pair uses the preallocated registration ID in the same transaction. |
| `enrollment_pair_state.pair_version` | BIGINT, minimum 1. | Enrollment. Increment across successful changes, including re-enrollment. |
| `enrollment_terms.unit_price_vnd`, `term_fee_policies.unit_price_vnd` | Required BIGINT in 1..375299968947541. | Enrollment prepared projection and Billing authoritative fee policy. |
| `inbox_events.outcome` | Required VARCHAR(20): APPLIED, IGNORED_STALE, IGNORED_EQUAL. | Catalog and Enrollment. Equal identical full state is a no-op. |
| `inbox_events.producer`, `aggregate_type`, `aggregate_id`, `aggregate_version`, `data_hash` | Additive V2. Producer/type VARCHAR(100), aggregate UUID, positive safe BIGINT, lowercase SHA-256 CHAR(64) of the entire canonical data. A legacy V1 row can retain all five fields NULL. A CHECK constraint enforces all five fields on new rows. | Catalog and Enrollment. Same consumer and aggregate scope retain observed versions throughout the MVP inbox lifecycle. The highest APPLIED version is the head. A known version with conflicting data is quarantined even after the head advances. Original envelope hash and outcome stay append-only. |
| `dead_messages` | UUID key, source queue, lowercase SHA-256 payload hash, error code and received timestamp required. Event ID, routing key and protected raw payload can be absent. | Catalog and Enrollment. Quarantine uses source queue, hash and error code for deduplication. |
| `integrity_blocks` | UUID key, term ID, scope, resource ID, reason, evidence and created timestamp required. Unresolved block unique per term, scope and resource. | Enrollment. Retain evidence and clear only through approved remediation. |
| `audit_records` | UUID key, required actor issuer and subject, action, correlation UUID, created timestamp and outcome. Record resource UUID when known and reason when required. | Student, Catalog, Enrollment and Billing. Successful audit is atomic with its local effect under SDD §27.9. |
| `preparation_jobs.status` | Required VARCHAR(30). CHECK admits PENDING, PROCESSING, RETRYING, SUCCESS and FAILED. | Catalog. SDD §10.5 and T-018 approval. |

Provisional claims may be completed by update within the same transaction. The deferred trigger reads the final row and rejects incomplete metadata. Replay uses persisted data even after the current business resource changes. Retention is governed by SDD §§10.13 and 14.
