# ADR-02 supplement — Invoice synchronization and alert evidence

Approved by the Project Owner on 2026-11-27 for T-009. This decision defines REST representations and their authoritative data sources.

## Invoice synchronization

Every response from `GET /api/v1/invoices/{id}/sync-status` includes `resourceId` (non-null UUID), `target` (ACCOUNTING), `resourceKey` (nullable string), `desiredVersion` (nullable positive integer), `desiredState` (nullable POSTED), `syncStatus` (non-null enum), `updatedAt` (non-null UTC date-time) and `lastErrorCode` (nullable string).

| Authoritative state | resourceKey | desiredVersion | desiredState | syncStatus | updatedAt | lastErrorCode |
|---|---|---|---|---|---|---|
| Invoice is unpaid | null | null | null | NOT_APPLICABLE | Invoice `updated_at` | null |
| Invoice is PAID and Integration has not received the event | paymentId | 1 | POSTED | PENDING | Invoice `paidAt` | null |
| Integration has received the event | paymentId | Accounting desired version | POSTED | Corresponding `target_state` status | Corresponding `target_state.updated_at` | Error code if present |

Add non-null UTC `updatedAt` and nullable UTC `paidAt` to the internal Billing invoice ownership response. The Accounting key remains `paymentId`. Create no Accounting integration task before payment has been recorded. Return the appropriate dependency failure for an unavailable authority instead of synthesizing NOT_APPLICABLE or PENDING.

## Analytics alert evidence

Use OpenAPI `oneOf` over alert shapes discriminated by `ruleCode`. Every listed evidence property is required. The evidence object rejects unknown properties.

| Rule | Evidence |
|---|---|
| LOW_CREDITS | `studentId`, `termId` and `closureId` UUIDs, `activeCredits` integer 0–24, `threshold` fixed at 12, `cohortAsOf` UTC date-time |
| OVERDUE_PAYMENT | `invoiceId`, `studentId` and `termId` UUIDs, `amountVnd` positive safe integer, `currency` VND, `invoiceStatus` ISSUED, `dueAt` and `evaluatedAt` UTC date-times |
| INTEGRATION_FAILURE | `taskId` and `sourceAggregateId` UUIDs, `target` MOODLE or ACCOUNTING, nonempty `resourceKey`, positive integers `desiredVersion` and `statusVersion`, `syncStatus` FAILED or FAILED_NONRETRYABLE, nullable string `lastErrorCode`, `updatedAt` UTC date-time |

A RESOLVED alert preserves its most recent violation evidence. `resolvedAt` records resolution time.
