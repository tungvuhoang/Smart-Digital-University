# Feature Specification — Sprint S3 Apache Camel ESB

**Approved for planning** · 2026-12-06 · SDU baseline `abbfa48` · S0/S1/S2 GO

[SDD v2.0](../../docs/sdd/SDD-v2.0.md) · [Constitution 2.3.0](../constitution.md) · [S3 decisions](../../docs/adr/sdd-v2.0-s3-camel-esb-decisions.md) · [S2 acceptance](../../docs/runbooks/s2-acceptance.md)

## User Scenarios & Testing

| Story | Actor and outcome | Independently verifiable scenarios |
|---|---|---|
| US1 · P1 | A student sees their authoritative registration synchronized to Moodle. | Register and observe active enrolment on Moodle. Cancel and observe confirmed absence. Delay or reorder events across cancellation and re-enrolment and verify the latest pair version wins. Read status during the ingestion gap and during a Moodle outage. |
| US2 · P1 | Finance records payment and can see its independent Accounting delivery status. | Pay an ISSUED invoice. Verify one immutable simulator posting. Recover an ambiguous response and redeliver the same event without posting again. Record payment while Accounting is down and verify PAID and eventual delivery. |
| US3 · P1 | A system administrator can recover or inspect failed synchronization. | Inspect sanitized task, mapping and dead-message views. Correct a permitted mapping and replay the same failed task. Reject stale replay. Detect drift and confirm a task already matches after retry exhaustion. Recover a dropped binding from the archive. |
| US4 · P2 | Operators can verify access controls, durability and dependency degradation. | Restart the ESB and broker with persistent state. Observe status version, audit, telemetry and redaction from real behavior. Verify core requests still work when Integration or a remote dependency fails, with required core dependencies healthy. |

### Edge cases

- A Cancel can establish the version head before Create. An old in-flight mutation can finish after lease loss. Verify that local state cannot regress and repair remote drift after requests settle.
- Compare exact history when a known version or event ID is redelivered. Preserve original effects and quarantine conflicting or unsupported input.
- An HTTP 200 Moodle exception, insufficient course visibility, malformed SOAP response or mismatched payment identity cannot establish success.
- A crash before or after attempt debit, pre-read-back, remote commit or local completion must preserve the authorized retry limit and stable task identity.
- After retry exhaustion, exact verified read-back can establish SUCCESS. A definitive identity-verified Accounting conflict can establish FAILED_NONRETRYABLE with an integrity incident. An inconclusive response leaves both transitions unavailable. A newer desired version leaves historical task SUCCESS intact while the historical registration view reports SUPERSEDED. See the [approved reconciliation decisions](plan.md#normative-decisions).

## Requirements

### Functional Requirements

| ID | Requirement | Source |
|---|---|---|
| FR-S3-01 | Camel mediates the approved REST/SOAP operations and consumes only the three bound domain events. Acknowledge after an atomic inbox, version check, desired-state/task and status-evidence commit, or after durable quarantine. | FR-INT-01–05,12, SDD §§19–21 |
| FR-S3-02 | Maintain one ordered desired resource per Moodle student/section and one immutable Accounting desired resource per payment. Preserve tombstones, fingerprints and stable business identity across duplicates, stale events and restart. | NV-11,19–21, SDD §§18.16, 20.3, 21 |
| FR-S3-03 | Connect to a verified real Moodle instance. Confirm exact active or absent enrolment with authoritative read-back. Only verified, unique mappings can be used and identity freezes before the first mutation. | FR-INT-02,11, SDD §22, ADR-08 supplement |
| FR-S3-04 | Transform recorded payments to the canonical SOAP contract. The independent simulator persists one immutable, authenticated ledger posting per payment and invoice. Compare the full posting on read-back and prevent duplicate effects after ambiguous outcomes. | FR-INT-03, NV-21, SDD §§10.10,11.6,23 |
| FR-S3-05 | Dispatch work from durable, fenced claims. Bound remote retries, enforce per-target circuit protection and count one durable logical attempt per execution. Recover expired leases without resetting debits or overwriting the current result. | FR-INT-04,06, SDD §24, S3-D03 |
| FR-S3-06 | Support secured mapping, task inspection, replay, durable reconcile scheduling and dead-message inspection. Preserve task and audit history, require eligible replay and recover archived deliveries through the approved procedure. | FR-INT-07–09,11–12, NV-23, SDD §§16.13,20,24,27.9 |
| FR-S3-07 | Detect and correct verified latest-state drift. An authoritative matching read-back may resolve the current FAILED task without a mutation or new retry cycle. Commit the resulting task state, target status/version, event and audit together. Record a definitive Accounting conflict as FAILED_NONRETRYABLE with an integrity incident, preserving the retry counters and core PAID invoice. Preserve historical task SUCCESS and limit drift correction to the current version. | FR-INT-09,10, SDD §§9.7,18.14,24, S3-D01, S3-C01/C02 |
| FR-S3-08 | Return Registration and Invoice sync status to authorized roles with authoritative ownership, identity and times. Show PENDING for missing/lagging Moodle ingestion and preserve historical SUPERSEDED. Account for unpaid and paid-before-ingestion invoice cases. | FR-INT-10, SDD §§6,16.12,17.8–9, ADR-02 supplement, S3-D02 |
| FR-S3-09 | Publish latest versioned status events, expose required operational health and measures and persist transactionally required audit. Reject unauthorized requests and unsafe payloads and redact credentials and protected data. | FR-INT-10, SDD §§18.14,27–28 |
| FR-S3-10 | Deploy reproducibly with pinned infrastructure, separate data ownership and runtime secrets. Enrollment and Billing commit independently of integration failures. No network call runs in a DB write transaction or extends a core business transaction. | ADR-03–05,08,10, NV-12,18,22, SDD §§29–30 |

### Key entities

The Integration Layer owns inbox events, full-data fingerprints, desired target states, tasks, verified external mappings, audit, dead messages, replay claims and the status outbox. The simulator owns its immutable ledger. Enrollment owns registration identity/version and business timestamps. Billing owns invoices and payments. See [SDD §§10.9–10.14, 17–18](../../docs/sdd/SDD-v2.0.md#109-integration_db).

## Success Criteria

| ID | Measurable outcome |
|---|---|
| SC-S3-01 | AT-14 and AT-15 demonstrate active enrolment and confirmed absence on the actual installed Moodle. The core registration remains valid through remote failure and recovers according to the tested retry cycle. |
| SC-S3-02 | Across duplicate delivery, concurrent submissions, outage and lost response, one ledger row exists for the payment and invoice, the original reference survives, and the authoritative invoice remains PAID. |
| SC-S3-03 | Real-broker crash, stale/equal/poison delivery, replay and lease tests show no duplicate local effect, no premature ACK, no version regression and no seventh automatic mutation after six logical debits. |
| SC-S3-04 | Owner/role/token, pending-before-ingestion, audit, restart and redaction assertions pass. At least 95% of valid healthy integration tasks reach SUCCESS within 60 seconds of the corresponding core commit as specified by NFR-03/AT-113. Report fault runs separately. |
| SC-S3-05 | The S3 gate has traced evidence for the applicable ATs, passes planned runtime and root verification with zero failure/error/skip, and has no unresolved P0/P1 or unapproved normative blocker. |

## Assumptions and scope

Use the verified S0–S2 baseline and existing topology, identities and contracts. S3 owns backend synchronization through the simulator. S4 owns Analytics consumption, alerts and frontend screens, including AT-141. S5 owns the full system release suite, coordinated restore AT-111 and restore-specific AT-160. The S3 latency check covers the integration workload only. Approval to plan does not authorize any implementation batch.
