# ADR — Fast-track Development

**Accepted** · 2026-12-03 · Decision owner: SDU Project Owner

The Project Owner approved a governance amendment to sequence verification across specific S1 task batches. Baseline `18f633d` has T-001 through T-031 verified with 193 passing tests in the last root clean verification. The amendment advances the Constitution from 2.0.0 to 2.1.0.

## Approved scope

| Batch | Tasks in execution order |
|---|---|
| 1 | T-032–T-033 |
| 2 | T-034–T-035 |
| 3A | T-036–T-037 |
| 3B | T-038–T-039 |
| 4A | T-040–T-041 |
| 4B | T-042–T-043 |

Batch approval defines scope. On 2026-12-03 the Project Owner split Batch 3 into 3A and 3B. Run root verification at the end of each. Batch 3B requires T-037 to be fully verified and a separate execution instruction.

On 2026-12-04 the Project Owner split Batch 4 into 4A and 4B. Batch 4A ends after root verification of T-040–T-041. Batch 4B requires verified completion of Batch 4A and a separate execution instruction.

The Project Owner must separately instruct execution of each batch. Execute its tasks sequentially and in dependency order. Read relevant normative sources once per authorized batch and supplement the reading when an individual task or new evidence requires it. Stop at specification conflicts or missing required sources or approvals under AGENTS.md §1.

On 2026-12-05 the Project Owner split S2 Billing Batch 3 into two execution batches.

| S2 batch | Tasks in execution order |
|---|---|
| 3A | T-052–T-053 |
| 3B | T-054–T-055 |

Run root verification at the end of each batch. Batch 3A requires S2 Batch 2 PASS. Batch 3B requires verified completion of Batch 3A and a separate execution instruction. The S2 Batch 3 PASS prerequisite for Batch 4 requires both 3A and 3B to pass.

## Verification and completion

1. Keep test-first execution, applicable red/green checks, targeted tests, relevant module verification and real infrastructure checks for each task. Keep the smoke suite for docs/config. Use full verification whenever existing quality gates cannot validate a targeted run. Infrastructure checks use real services. Test skips, weakened assertions, gate bypasses and H2 or mock substitution for required infrastructure remain prohibited.
2. Record per-task evidence. After the targeted gate passes and root is outstanding, record `IMPLEMENTED — TARGETED PASS, ROOT VERIFY PENDING`. That status permits the next dependent task in the same authorized batch to start if its other prerequisites are satisfied. Dependencies outside the batch and prerequisites that explicitly require verified completion still require full PASS.
3. Run `.\mvnw.cmd -B -ntp clean verify` at the end of the batch and for tasks executed individually. Preserve every existing sprint gate and mandatory task-specific gate. T-043 requires all preceding S0/S1 tasks verified, so Batch 4B also needs a root run covering T-042 before T-043 starts. T-043 retains its own root verification and S1 GO/NO-GO handoff.
4. Mark a task `[x]` and report full PASS only when every acceptance criterion and gate, including applicable root verification, has passed. Evidence stays separate per task and may reference a shared root run that covers the task. A failing targeted or root gate halts progress until the failure is corrected and the required verification passes.

ADR-01–10, NV-01–24, AT-01–160, every acceptance criterion, security, transaction boundaries, database ownership and business contracts remain binding. End each batch at its approved boundary. A new sprint requires its gate and a separate execution instruction.

## Implementation records

- [AGENTS.md](../../AGENTS.md)
- [Constitution](../../.specify/memory/constitution.md) and [byte-identical mirror](../../specs/constitution.md)
- [S0–S1 plan](../../specs/s0-s1/plan.md) and [tasks](../../specs/s0-s1/tasks.md)
- [S2 Billing plan](../../specs/001-s2-billing/plan.md) and [tasks](../../specs/001-s2-billing/tasks.md)
- [Verification evidence](../runbooks/task-evidence.md)
