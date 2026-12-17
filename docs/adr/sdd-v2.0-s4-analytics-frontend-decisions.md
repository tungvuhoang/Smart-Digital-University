# ADR — S4 Analytics and Frontend decisions

**Approved by the SDU Project Owner** · 2026-12-12 · Planning amendment · Baseline `9d3ac0e`

The approval covers normative sources, canonical contracts and planning. Each implementation batch requires a separate Project Owner instruction.

## S4-D01 — Durable Analytics evidence

Use the existing canonical UTF-8 and SHA-256 rules (§11.1, C-15). Property order and serialization differences without business meaning do not affect fingerprints. Keep the immutable envelope fingerprint keyed by consumer and event ID and the immutable full-data fingerprint history keyed by consumer, aggregate type, aggregate ID and version. Compare known-version data fingerprints before classifying stale. Duplicate, competing and conflicting deliveries preserve the original receipt, fingerprint and projection head. Inbox, accepted projection and corresponding local effects commit atomically. Acknowledge only after their durable commit or after durable quarantine for a rejected delivery.

Persist CLOSED evidence (term, closure, closedAt, expected count and canonical hash) and snapshot work atomically with the Closed receipt. Commit staging rows and cursor together. Fence every progress and completion write by the current work claim and closure, including after lease replacement. A stale worker cannot change progress or publish a result. Publish the final snapshot only after identity, count and canonical hash verify. Staging never supplies final academic statistics. Capture the first valid complete ACTIVE cohort that commits for the closure, after snapshot verification. Remote calls stay outside local write transactions.

Persist taskId and sourceAggregateId from Integration status alongside the head. Resolve alerts with their full last violation evidence available after restart. Analytics owns its database, migrations and runtime privileges. Applied migrations, cross-service database access and producer wire contracts remain outside this amendment. [SDD §§10.8, 20.3 and 25](../sdd/SDD-v2.0.md)

## S4-D02 — Integration alert severity

For latest FAILED or FAILED_NONRETRYABLE, CRITICAL applies precisely to target ACCOUNTING with ACCOUNTING_IDENTITY_CONFLICT, ACCOUNTING_ACCEPTANCE_CONFLICT, IDEMPOTENCY_CONFLICT or INVOICE_ALREADY_POSTED. All other failures are WARNING, including null and unmapped codes. Preserve the original error code in evidence. The producer event stays unchanged. The reviewed Accounting adapter, worker and reconciliation classifications agree with this mapping. Mapping validation and replay rejection errors do not become latest-status failures merely because the command returned an error. [SDD §25.5](../sdd/SDD-v2.0.md#255-integration_failure-rule) · [S3-C01](sdd-v2.0-s3-camel-esb-decisions.md#s3-c01--definitive-accounting-conflict-after-failed)

## S4-D03 — Dashboard populations

All returned authorized sections use one consistent local read snapshot and one UTC asOf. For OPEN use ACTIVE registration heads, and for CLOSED use the verified final rows of that closure. Sum credits from the same set. Count only OPEN LOW_CREDITS alerts. Financial issued counts and amounts include ISSUED and PAID, paid counts and amounts include PAID only, and overdue counts ISSUED with dueAt <= asOf. Count Integration latest heads once per target and logical resource: PENDING/PROCESSING/RETRYING, SUCCESS, FAILED/FAILED_NONRETRYABLE are the respective buckets. Exclude SUPERSEDED and null termId. Omit metrics whose population is not established. The current event registry provides OPEN or CLOSED as the first Analytics lifecycle head. Before either is observed, use S4-D04's unobserved-term response. A distinct metric population for a known pre-OPEN state has no approved definition or source in this contract. [SDD §§16.14 and 18.1](../sdd/SDD-v2.0.md#1614-analytics-apis)

## S4-D04 — Freshness and auditable baseline

Apply INCOMPLETE before STALE before FRESH. An unobserved term, unestablished baseline or missing required closing input is INCOMPLETE. For a valid term UUID without a lifecycle head, return 200 INCOMPLETE, snapshotComplete=false and omit unavailable sections. When registration close time has been reached, require CLOSED, its verified snapshot and complete cohort. snapshotComplete refers only to the final VERIFIED snapshot of the correct closure and can be true while cohort is pending. An established baseline with operational degradation is STALE. FRESH requires an established baseline, required term inputs and a successful current operational sample. asOf records observation time.

Use the existing audited recovery procedure with a bounded, reproducible inventory of the nine binding routes and all five producer-owned archives in the bootstrap or affected interval. Each producer operator exports its own authoritative inventory and original event IDs/hashes. A controlled consistent cut must account for pre-cut pending outbox work and fence additions to that inventory, for example by quiescing writers and schedulers while the cut is taken. Save the boundary and inventory digest, validated topology, receipt and projection reconciliation evidence, unresolved exclusions or gaps, actor, timestamp and audit reference durably with the Analytics baseline. Queue delivery or replay accounts for each expected ID with a matching committed receipt and reconciled head/effect. Quarantine is not proof of a valid baseline effect. Complete replay only after that comparison and repair evidence succeeds. Existing owned archives and operational access are sufficient inputs for this oracle when their coverage is demonstrable. Any missing history or unprovable cut blocks certification. Analytics has no producer database credentials or new producer watermark.

A successful sample contains its UTC observation time, exact required bindings, reachable dependencies needed for current processing, processing/integrity status and ready plus unacknowledged queue depth. The sample is valid for at most 60 seconds. Persist the last verified empty observation. For nonempty backlog, elapsed time since that observation is a conservative age bound. If absent, untrustworthy or at least 60 seconds, report STALE once baseline is established. A known gap stays degraded until repaired, replayed and reconciled with audit. Restart reloads evidence and rechecks operation, and cannot establish a baseline, clear a gap or reset an unknown backlog age. A quiet term stays FRESH when current evidence supports it. UI distinguishes zero, INCOMPLETE and STALE. [Messaging recovery procedure](../runbooks/core-messaging-recovery.md#replay-after-a-binding-gap)

### S4-D04-A — Quorum depth observation

On RabbitMQ 4.4.2-management with packaged Ra 3.2.0, a broker management extension exposes one authenticated private GET for vhost `sdu` and queue `sdu.analytics.events.v1`. Its dedicated credential grants only this observation. A fixed callback reads `rabbit_fifo:query_messages_ready/1` and `rabbit_fifo:query_messages_checked_out/1` from the same state in `ra:consistent_query/3`. Verify the machine resource, leader server name, nonnegative counts and accounted total. A retained unaccounted message, missing resource or quorum timeout yields an unknown sample.

Correlate each uncached response to its fresh request ID. Bound both the query and the client exchange. Take the lower UTC bound before sending the request as the conservative empty boundary. Reject invalid identity, fields, duration and timestamps. Preserve the previous boundary on failure. Queue observations alone cannot certify or repair an archive interval. [Ra query implementation](https://github.com/rabbitmq/ra/blob/v3.2.0/src/ra.erl) · [Rabbit FIFO queries](https://github.com/rabbitmq/rabbitmq-server/blob/v4.4.2/deps/rabbit/src/rabbit_fifo.erl)

On 2026-12-16 the Project Owner approved the Batch C remediation from RabbitMQ 4.1.4 and Ra 2.16.13 on new lab volumes. The candidate pins the [4.4.2-management OCI image](../../infra/images.lock.env). Existing broker volumes remain attached to their original fixtures. The amendment retains the same observation contract and acceptance oracle. [Broker security advisory](https://github.com/rabbitmq/rabbitmq-server/security/advisories/GHSA-9h6g-46wc-m2f5).

### S4-D04-B — Recovery scope and immutable Analytics evidence

Operational restart, broker outage, binding repair and producer replay retain Analytics evidence and use the five producer archives. Destructive Analytics data loss requires a verified Analytics restore point under SDD §30.6 covering identity, capture time, membership, closure and associated rows and effects. Previously committed captures retain their original values. Missing evidence keeps affected terms INCOMPLETE with academic metrics omitted and independently evaluated snapshotComplete. Record a durable blocker and prevent recapture. Authorize fresh bootstrap only with positive deployment evidence. After restore, recheck archive coverage, bindings, receipts, fingerprints, replay completion and a current operational observation before certification.

## S4-D05 — Course list

Add GET `/api/v1/admin/courses`, ACADEMIC_ADMIN only at Gateway and Catalog. Return the existing Course representation in a page sorted by courseId ascending. Use §16.5 paging and the version of the selected item with §16.2 If-Match for PATCH. Retain 412/428 and current term/section reads. This closes C-09 for the S4 journey without authorizing further Catalog resource GETs.

## S4-D06 — Term options

Add GET `/api/v1/admin/term-options` in Catalog, checked at Gateway and Catalog. Return termId, code and name in a §16.5 page sorted by termId ascending. FINANCE_ADMIN sees all stored terms including drafts. SYSTEM_ADMIN sees preparationStatus=PREPARED. Use the union when both roles apply. Filter before count and pagination. The selected ID confers no authorization or lifecycle permission at the destination.

## S4-D07 — Read-only audit and runbook

Add GET `/api/v1/integrations/audit`, SYSTEM_ADMIN only at Gateway and Integration. Filter by optional taskId and correlationId before count and pagination. Order by createdAt DESC, auditId DESC. The closed DTO contains auditId, nullable taskId/eventId, action, outcome, correlationId and createdAt. Actor, reason and metadata remain in the protected audit store. S4 delivers an API and operator runbook, with no separate audit screen. §§6.1, 10.9, 26.5 and 27.9 distinguish audit permission, storage and screens and impose no additional disclosure fields.

## S4-D08 — Exact dashboard aggregate amounts

Only Dashboard.financial.issuedAmountVnd and paidAmountVnd use decimal integer JSON strings matching `^(0|[1-9][0-9]*)$`. Use exact integer aggregation and browser formatting without floating point or JavaScript Number. The valid same-term fixture with 24 and 1 credits at 375299968947541 VND per credit produces `"9382499223688525"`. Invoice, payment, fee policy and single-invoice evidence retain their approved numeric representations and C-06 bounds.

## S4-D09 — Finance fee policy read

Add GET `/api/v1/admin/terms/{id}/fee-policy`, FINANCE_ADMIN only at Gateway and Billing. Read Billing-local policy. Return 200 FeePolicy and strong version ETag for DRAFT/FROZEN, 404 RESOURCE_NOT_FOUND when the policy is absent, and canonical dependency failure on unavailable storage. GET changes neither policy version nor freeze state. Keep Catalog's internal route and credential scope. The existing Gateway CORS policy already allows GET and If-Match and exposes ETag to the configured HTTPS web origin. S4 verifies this through the browser. [Gateway CORS](../../apps/gateway/src/main/java/vn/sdu/gateway/security/GatewaySecurity.java#L99)

