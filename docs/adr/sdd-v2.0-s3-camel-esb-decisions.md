# ADR — S3 Camel ESB decisions

**Approved by the SDU Project Owner** · 2026-12-06 · Baseline `abbfa48`

## S3-D01 — Verified reconciliation of a failed task

Allow `FAILED → SUCCESS` for the current Moodle or Accounting task when authorized read-back proves the exact desired remote identity and business state. Verify applicable mappings and access. Lock target state before task and recheck the active lease, claim token and desired version before completion. Commit the task and latest target state, incremented statusVersion, canonical status event and audit together. Preserve the failure evidence and all retry counters. Task list and detail return the actual persisted SUCCESS. This read-only path authorizes no new mutation or retry cycle. For a mismatch or unverified outcome, retain FAILED and require authorized replay for another mutation cycle, subject to the definitive Accounting conflict rule in S3-C01. The approval covers FAILED only. See [SDD §§9.7, 24](../sdd/SDD-v2.0.md#97-integration-task-state) and [Constitution III](../../.specify/memory/constitution.md#iii-state-machines-closed-world-transitions).

## S3-D02 — Registration sync status before ingestion

An existing authorized registration with absent or lagging Integration state returns 200 PENDING using registrationId, MOODLE, studentId:sectionId, authoritative enrollmentPairVersion, ENROLLED for ACTIVE or UNENROLLED for CANCELLED, Enrollment's business updatedAt and a null error code. Enrollment supplies required non-null UTC updatedAt from registered_at or cancelled_at as appropriate. A matching desired version supplies the stored sync result. A provably newer desired version preserves the existing historical SUPERSEDED view. Reads create no records. Existing ownership and error semantics still apply. See [SDD §16.12](../sdd/SDD-v2.0.md#1612-integration-status-apis), [Enrollment contract](../../contracts/openapi/enrollment-v1.yaml) and [Integration contract](../../contracts/openapi/integration-v1.yaml).

The internal Ownership response gains one required field. Older strict decoders for the closed six-field response could reject the new field, and the new consumer requires the upgraded provider. Repository inspection found Enrollment as the provider and an existing infrastructure ownership assertion, with no existing production caller of this endpoint. The named S0/S1 OpenAPI remains a historical sprint snapshot. Upgrade the Enrollment provider and verify both lifecycle states before enabling the S3 consumer. The public status payload uses the existing eight fields and PENDING enum. See [S3 plan](../../specs/002-s3-camel-esb/plan.md).

## S3-D03 — Logical attempt and crash accounting

Debit one logical execution before its first remote request using a fenced, committed transaction. All component requests in the turn share the debit. Each cycle allows one initial execution and up to five automatic retries. A breaker rejection before execution spends zero. A task admitted as a HALF_OPEN probe is bound by the same budget. Periodic read-only reconciliation spends zero and cannot open an automatic mutation cycle. Preserve a committed debit after a crash or lease loss because a request may have escaped. A replacement claim may use a remaining budgeted execution with read-back first. At exhaustion use read-back only until an authorized replay creates a new cycle. Replay resets attempts, keeps totalAttempts and increments retryCycle. See [SDD §§24.2–24.10](../sdd/SDD-v2.0.md#242-remote-calls) and [AT-89/90](../sdd/SDD-v2.0.md#316-integration-tests).

## S3-C01 — Definitive Accounting conflict after FAILED

Project Owner approved FAILED → FAILED_NONRETRYABLE only when authoritative canonical Accounting read-back verifies remote and payment identity and proves a definitive data conflict for the current desired version. Timeout, connectivity error and incomplete or unverified responses are insufficient. Lock target state before task and verify the lease, claimToken and version at commit. Commit task, latest target state, incremented statusVersion, canonical status event and audit with integrity incident evidence together. Preserve error history and all attempt counters. The operation issues no mutation or new retry cycle and leaves the committed PAID invoice intact. Replay requires verified corrected preconditions plus §24.7 authorization, idempotency and audit.

## S3-C02 — Historical SUCCESS and stale work

Project Owner confirmed that a successful historical task retains SUCCESS after a newer desired version. Apply stale supersession only to tasks that have not completed successfully and only via allowed transitions. Reject stale replay with STALE_INTEGRATION_TASK regardless of task status and prevent stale remote mutation. Historical task lists and details retain SUCCESS, while the historical registration sync view reports SUPERSEDED. Obsolescence alone changes neither latest target state nor its status event. Verified drift may reopen only the current successful task under §9.7.

Constitution 2.3.0 records the approved state machine. These approvals are design decisions. Runtime evidence and execution batch authorization follow the existing [Fast-track governance](adr-fast-track-development.md).

## T-071 replay header contract correction

On 2026-12-07, the Project Owner approved aligning the canonical Integration OpenAPI replay header with SDD §14.1. The required, case-sensitive `Idempotency-Key` is a string with a length of 1 through 128 and pattern `^[A-Za-z0-9\_.:-]{1,128}$`. The PostgreSQL constraint already enforces the same character set and length. The existing replay rules and Batch 5A verification checkpoints apply. [SDD §14.1](../sdd/SDD-v2.0.md#141-required-header)

## T-071 mapping and reconcile reason length

On 2026-12-07, the Project Owner approved `maxLength: 1000` for the required `reason` in the canonical Mapping PUT and Reconcile POST request schemas. Count Unicode code points. Reject values above the limit before mutation and persist the full valid reason with the audit in the same transaction. The existing `integration_audit.reason VARCHAR(1000)` supports the approved limit. [SDD §10.9](../sdd/SDD-v2.0.md#109-integration_db) · [SDD §27.9](../sdd/SDD-v2.0.md#279-audit)

## T-071 audit reason character validation

The Project Owner approved rejecting U+0000 in Replay, Mapping and Reconcile reasons before any mutation or remote call. Mapping retains the Java 21 whitespace definition used by `String.isBlank()`. It includes Unicode spaces such as U+2003 and U+3000 and excludes no-break spaces U+00A0, U+2007 and U+202F. The Integration OpenAPI expresses the same set explicitly. Replay and Reconcile retain their nonempty string rule. Persist accepted reasons verbatim in the existing audit transaction.
