# Implementation Plan — Sprint S3 Apache Camel ESB

**Baseline** · `abbfa48` · S0/S1/S2 GO · 343/343 root tests at S2 handoff · 2026-12-06

[Specification](spec.md) · [Tasks and AT matrix](tasks.md) · [S3 approvals](../../docs/adr/sdd-v2.0-s3-camel-esb-decisions.md) · [S2 acceptance](../../docs/runbooks/s2-acceptance.md)

## Summary

Activate the Camel and Legacy SOAP modules. Establish local persistence and authoritative Enrollment ownership first, then verified messaging and the worker. Validate the Moodle instance before writing its adapter. Build the independent simulator before SOAP adapter acceptance. Add admin and status APIs, recovery and actual deployment gates. Scope, gates and dependencies are in the task list.

## Technical context and constitution check

| Concern | Plan |
|---|---|
| Runtime | Java 21, Camel Spring Boot 4.22.2, CXF 4.2.3 and the existing Boot, PostgreSQL, RabbitMQ, Flyway and Keycloak pins. Keep canonical versions and validate the resolved module dependencies. [Version matrix](../../docs/runbooks/version-matrix.md) |
| Ownership | ESB owns `integration_db`. Legacy SOAP owns `legacy_accounting_db` and has a separate endpoint and runtime identity. Five domains, Gateway and Integration keep their approved roles. No cross-DB access, network under write locks, distributed TX, universality for Camel, or core rollback on sync failure. |
| Security | Public status/management goes through Gateway and is authorized again by Integration. Resolve STUDENT using verified issuer/subject and Student identity service. Use scoped Integration client credentials to Student, Enrollment and Billing. Use service-owned DB migration/runtime identities and Rabbit read/write permissions. Config sets target endpoints and secrets. |
| Evidence | Real PostgreSQL and RabbitMQ Testcontainers for each execution task. Actual Keycloak for role/security checks. Real Moodle and the independent SOAP simulator for their acceptance gates. Contract/fault fixtures only for specifically controlled responses or deterministic timing. |
| Governance | Amendments S3-D01–D03 and S3-C01/C02 are recorded in Constitution 2.3.0, SDD and OpenAPI as applicable. Batch boundaries are proposed, require separate Project Owner instructions and have root checkpoints. |

The Project Owner approved splitting Batch 5 on 2026-12-07. Batch 5A covers T-071 and ends with root clean verification. Batch 5B covers T-072, requires verified completion of Batch 5A and needs a separate execution instruction. Batch 5B has its own root clean verification checkpoint.

## Project structure and canonical interfaces

- `integrations/camel-esb/` owns the ten meaningful Camel routes in SDD §21.1, application workflows, local Flyway, security and observability. `external/legacy-accounting-soap/` owns generated contract binding, SOAP server and its Flyway migrations. Reuse `tests/infrastructure/` fixtures and validation patterns, and `reference-migrations/` only where the existing verification harness needs reference copies.
- `apps/gateway/`, `infra/compose/`, `infra/sql/`, `infra/rabbitmq/` and `infra/keycloak/` supply deployment and authorization. Existing Rabbit definitions bind Enrollment Created/Cancelled and Payment Recorded to `sdu.integration.events.v1` and status changes to the Analytics queue. Reuse the safe DLQ and existing observer account checks.
- Canonical interfaces are [Integration OpenAPI](../../contracts/openapi/integration-v1.yaml), [Enrollment Ownership](../../contracts/openapi/enrollment-v1.yaml), [Billing Ownership](../../contracts/openapi/billing-v1.yaml), [Student identity](../../contracts/openapi/student-v1.yaml), [AsyncAPI](../../contracts/asyncapi/university-events-v1.yaml), [schemas](../../contracts/json-schema/), [WSDL](../../contracts/wsdl/accounting-v1.wsdl) and [XSD](../../contracts/xsd/accounting-v1.xsd). Dispatch SOAP from packaged CXF-generated artifacts. Keep the existing event and SOAP artifacts. Deploy the updated Enrollment ownership producer before enabling the new consumer. The historical S0/S1 OpenAPI reflects its sprint baseline.
- SDD §§10.9–10.14 are the field, relation and constraint definitions. SDD §§11.6, 18.16 and 20.3 define normalized hashes. The design uses these sources and the existing Moodle runbook directly.

## Design and transaction boundaries

| Step | Transaction and verification |
|---|---|
| Ingress and DLQ | Validate delivery identity, metadata, routing, bounded payload and schema. In a local transaction take the event advisory lock before ordering scope and target row. Preserve full-envelope and complete data hashes including stale history. Order Moodle by enrollmentPairVersion for studentId:sectionId. Order Accounting desired state by immutable paymentId at version 1 and check event conflicts under the canonical Invoice aggregate identity and version. Append the final inbox outcome, apply the latest state and create one task with initial status/outbox. Invalid input gets protected durable evidence. ACK after commit. Back off on unavailable persistence. DLQ worker records source/event metadata, then ACKs with no automatic replay. |
| Claim and attempt | Lock target before task, verify current version and serialize the logical and mapped remote key while leased. Persist the claim and commit before remote I/O. Reclaim expired PROCESSING via its approved return to PENDING before dispatch under a new claim. After circuit admission, commit one fenced debit before first network. Before mutation recheck lease/version/verified mappings and freeze IDs. Keep counters across restarts. Save timing via DB scheduling, not in-memory delays. |
| Remote execution | Moodle pre-read-back → optional form POST → post-read-back, with per-course authorization or valid equivalent evidence. Accounting GetPaymentStatus → optional SubmitPayment; require canonical identity and fields, validate XML/security and fault independently of HTTP. Preserve paymentId and paidAt exactly across retries. No implicit HTTP/Camel mutation retries. |
| Finish and reconcile | Lock target then task; reject expired/replaced claims and stale result overwrites. Commit current result, statusVersion/outbox and audit atomically. Old in-flight requests can finish remotely. Reconcile current version with the existing lease protocol. Moodle scans every 30s including SUCCESS. For verified FAILED matches apply S3-D01. An identity-verified definitive Accounting conflict applies S3-C01 with atomic integrity incident evidence and unchanged counters. Exhaustion preserves the budget and permits only read-only checks or authorized replay. Historical SUCCESS stays intact. Drift starts a corrective cycle only for the current successful version with evidence under §9.7. |
| Replay, mappings, operator reconcile | Replay idempotency claim → target → task under local transaction with reason, version/preconditions, counters, outbox, audit and response. Match mapping ETag, verify external resources outside the write transaction, and prevent correction after first remote mutation has been prepared. Operator reconcile writes due time and audit without executing network in the command. Archive recovery reuses original event ID/body and records audit after topology repair and verification. |
| Status publication and reads | Per-resource monotonic statusVersion equals aggregateVersion. Preserve live target state when historical tasks finish. Use correlated confirms and mandatory return with bounded claim and stable archive. Resolve registration or invoice authority outside writes. Pending GETs are side-effect free. Use authoritative Registration Ownership business timestamps and the invoice ADR branches. |

Use SDD §8.2 runtime values. Worker poll 1s, lease 60s, concurrency 4 per target, external connect/response 3s/10s. Retry delays 10/30/90/300/900s with ±10% jitter and valid Moodle Retry-After floor. Breaker opens after five consecutive transient connectivity failures, stays open 60s and permits one HALF_OPEN probe. Six logical debits per cycle rely on the committed debit, even in the crash window before a recorded remote result. Qualify health and latency from actual worker behavior. See [SDD §§22–24 and 27–29](../../docs/sdd/SDD-v2.0.md#22-moodle-integration-contract).

## Deployment prerequisites and risks

| Checkpoint | Required evidence or mitigation |
|---|---|
| Local Moodle, before T-068 | T-067 on an actual Moodle 4.5 instance. Prefer the private, no-cost Docker candidate in the [Moodle runbook](../../docs/runbooks/moodle-bootstrap.md#local-docker-test-candidate-for-s3). Record pins, connection from caller, verified external service functions, token restrictions, role assignment, two known read-back outcomes per supported course context and an inaccessible-context check. If local infrastructure is unavailable, an approved real test instance is acceptable under SDD §30.2. |
| Simulator, before T-070 | T-069 proves independent application startup and targeted SOAP interoperability against the canonical local WSDL/XSD, a separate Flyway-owned PostgreSQL ledger, no public access, injected service credentials, persistent unique associations and duplicate/ambiguous call evidence. The same service must support actual outage and restart for AT-158. |
| Compose and cross-version rollout | T-062 confirms current image/BOM, identities and DB/topology bootstrap. T-063 verifies authoritative ownership before new status consumer. T-073 validates Compose, app startup, persistence, secret mounts and upstream routing. Running the increased stack on the demo host needs measured heap/pools and resource evidence per §29. |
| Broker gaps and ambiguous effects | Confirms give no fanout proof. Exercise binding loss after validation and repair with archive replay. Broker and remote availability remain independent of core readiness. Ambiguous external outcomes require verified read-back and may exceed one request without duplicating the intended business effect. |
| End gate | T-074 needs all preceding tasks root-verified, runtime acceptance and a final root clean verification. AT-14/15 need real Moodle. AT-158 needs the actual simulator stopped while payment commits. Full coordinated restore is AT-111 in S5. |

## Normative decisions

The [approved ADR](../../docs/adr/sdd-v2.0-s3-camel-esb-decisions.md) records S3-D01–D03 and S3-C01/C02. Apply these oracles at T-071/T-072 and retain their actual evidence at T-074.

| Decision | Implementation oracle |
|---|---|
| S3-C01 | A complete, authoritative Accounting result with verified identity and a definitive conflict can close the current FAILED task as FAILED_NONRETRYABLE. Check target-then-task locking, current version and valid lease/token at commit. Assert atomic current status/version, event and incident audit with preserved error history and retry counters. An inconclusive response or stale claim cannot trigger the transition. A further cycle requires verified correction and authorized, idempotent, audited replay. The PAID invoice and remote ledger are unchanged. |
| S3-C02 | Historical SUCCESS remains visible in task list/detail. Reject obsolete replay with 409 STALE_INTEGRATION_TASK and permit no stale mutation. Obsolescence alone never changes latest status or emits an event. Historical registration sync-status is SUPERSEDED. Verify drift recovery only for the current version. |

## Verification and complexity tracking

No new services, data dependencies, public endpoints or event types. No unresolved normative blocker was found in the reconciliation decisions reviewed for S3. The [task list](tasks.md) is the single AT and gate matrix. The [Moodle bootstrap](../../docs/runbooks/moodle-bootstrap.md) and normative sections supply research, configuration and data definitions without duplicate artifacts. Runtime results will be recorded only during separately authorized execution.
