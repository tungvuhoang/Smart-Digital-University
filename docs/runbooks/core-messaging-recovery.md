# Core messaging recovery

Enrollment readiness follows healthy core dependencies. The outbox publisher reports messaging degradation independently when RabbitMQ or a required binding is unavailable. A successful core command and its outbox row survive broker loss in the service's PostgreSQL database.

## Oldest unpublished event

Run the same check separately against each service-owned outbox using authorized monitoring access. The command uses the configured libpq connection for that service. An `ALERT` row means the database clock is more than 60 seconds ahead of the oldest unpublished event timestamp. An empty backlog reports an age of zero and `OK`.

```sh
psql -X -v ON_ERROR_STOP=1 --file docs/runbooks/outbox-age.sql
```

During broker recovery, inspect the owning publisher and the broker's queue depth. On the broker, `rabbitmqctl -q list_queues -p sdu name messages messages_ready messages_unacknowledged` shows total, ready and in-flight deliveries. An in-flight delivery still contributes to total depth until the manual ACK reaches RabbitMQ. Compare depths at the same queue before publication, after enqueue and after ACK.

## Replay after a binding gap

1. Pause the affected consumer and identify the missing event range from its inbox and the producing service's retained archive.
2. Repair the required binding from the centrally maintained RabbitMQ definitions. Verify the queue, routing key and other required destinations.
3. Read the identified events from the producing service's `PUBLISHED` outbox archive. Use the publisher's canonical UTF-8 JSON encoding and verify it against the stored payload hash. Publish to the original exchange and routing key. Preserve the event ID as the AMQP message ID along with the correlation ID, type and persistent delivery mode. Use mandatory delivery and require a positive publisher confirm with no return.
4. Resume the affected consumer. Verify its committed inbox receipts and projections against the owning service and verify pending deliveries are acknowledged. Replaying an already-applied event preserves the original local effect.
5. Record the actor, time, affected queue, original event IDs and outcome in the recovery audit. Keep the archive and inbox receipts available for subsequent reconciliation.

After a broker restart, retain the broker volumes and confirm durable messages are still present. After a publisher restart, allow the expired claim to be recovered by the normal lease and fencing protocol. Verify the original event ID and payload when it is delivered again.

In the isolated S5 rehearsal, restore the backed-up broker volume on the same node name and pinned image. Record the durable control's original route, AMQP ID, persistent mode and body before starting the consumer. The isolated test can inspect that message with the management API in requeue mode. Rebuild the broker from central definitions on a fresh owned volume for the archive branch. Compare the required bindings with those definitions, verify the missing receipt against the producer archive, repair the missing binding and select only the original missing ID for replay. Keep the ingress and Analytics capture fenced through an interruption after the first committed receipt. After restart, confirm the repeat delivery and retain the original receipt and payload hash. An unpublished event from the selected checkpoint must publish through its owning outbox and arrive with the previously inventoried hash. [RabbitMQ 4.1 HTTP API](https://www.rabbitmq.com/docs/4.1/http-api-reference)

S5 Batch A verified broker outage, confirm timeout, publisher lease reclaim, delivery on both sides of the consumer commit, DLX outage and archive replay on isolated fixtures. Reconciliation preserved the original event identity and a single local effect. The coordinated restore rehearsal in T-094 still requires its own checkpoint and must verify recovery from an interruption before certification, original cohort evidence and a fresh operational sample. [Batch A fault evidence](task-evidence.md#t-092--s5-fault-restart-và-redelivery) · [Batch B scope](../../specs/004-s5-system-verification/tasks.md#batch-b--recovery-và-payment-incident-t-093t-096)

For Integration status, read the archive from `integration_db.outbox_events` and use `university.integration.status-changed.v1` on `sdu.domain.events.v1`. The required consumer queue is `sdu.analytics.events.v1`. Compare the original payload SHA-256 with the canonical bytes before replay. Verify the required binding through the read-only Rabbit observer. A positive broker confirm can coexist with a missing consumer binding when another queue still matches. After repair and replay, compare the consumer receipt and latest status version with Integration's authoritative target state and record the recovery audit. Keep the published archive row and its original publication metadata.

## S4 Analytics baseline and recovery

Use this acceptance procedure once Analytics and the approved S4-D04 controls are implemented.

1. Fix a reproducible coverage boundary. For initial bootstrap, inventory all relevant retained original events through a consistent cut for Student, Catalog, Enrollment, Billing and Integration. For repair, also record the last verified boundary and the affected range. Use owner-authorized operations in each producing service. Account for pending outbox work through the cut before finalizing the inventory. Preserve the producer, route, event ID and canonical hash manifest or its verifiable digest. Where needed, quiesce source writers and schedulers briefly under approved operations to establish the cut. Analytics uses its own database and does not read these source databases.
2. Check all nine required bindings to `sdu.analytics.events.v1` against central definitions. Replay missing archived events through the recovery procedure above. Record matching durable inbox receipts and reconcile the resulting aggregate heads and effects against owning service evidence. Track unresolved gaps. An empty queue, a fresh event or health UP cannot replace the manifest and reconciliation, and a quarantine receipt cannot attest a valid effect.
3. Record bootstrap or repair audit with actor, timestamps, boundary, inventory digest, binding verification, reconciliation result and reference. Complete the replay only after all expected IDs are accounted for and the reconciliation passes. Preserve the evidence across Analytics/broker restart. Without sufficient evidence, stop baseline certification and report the affected range. Leave any known gap open until repair, replay and reconciliation have passed.
4. For freshness, collect current binding/dependency/processing checks and ready plus unacknowledged depth. Keep the last verified empty observation durably. When depth is nonzero and that observation is absent, untrustworthy or at least 60 seconds old, backlog is unknown or beyond the conservative age threshold. A sample older than 60 seconds expires. Restart requires a new operational check and cannot alone clear a gap. Check INCOMPLETE for missing baseline/inputs, STALE for established but degraded baseline and FRESH for a quiet, healthy observed term.

For the S4-D04-A depth check, provision a dedicated `quorum-observer` secret readable by the broker plugin and the Analytics observer client. Keep it separate from the Rabbit management, AMQP and deployment identities. On the private RabbitMQ listener, send `GET /api/sdu/analytics/quorum-depth` with the `sdu_quorum_observer` credential and a fresh 32-character lowercase hexadecimal `X-SDU-Observation-Id`. Require HTTP 200, the matching observation ID, the allowlisted vhost and queue, and both nonnegative integer counts. The broker query is bounded at 1.5 seconds and the Analytics request at 3 seconds. On timeout, missing queue, loss of quorum or an invalid response, report unknown and retain the previous empty boundary. Record an accepted empty measurement at the local UTC request start. Use the nine-binding check and the independent archive procedure above to investigate gaps.

For S4-D04-B, keep the Analytics store and original cohort evidence during operational replay. For destructive loss follow the coordinated restore procedure. Verify checkpoint checksum, schema, closure, cohort identifier, original timestamp, ordered membership digest, and the linked snapshot and LOW_CREDITS effects. Compare against the recorded checkpoint evidence. If the original capture is missing or cannot be proved, record the affected closure and blocker and keep it INCOMPLETE. Keep capture workers fenced for the affected scope. A genuinely new deployment needs explicit bootstrap evidence. Invalidate restored operational samples before traffic and recheck archive coverage, bindings, receipts, fingerprints and replay completion. [Backup and restore](backup-restore.md)

While producers are quiesced and archives stable, export each owner's inventory with `psql -X -qAt -v boundary=<common-UTC-cut> -f analytics-archive-export.sql`, using that owner's connection only. Record all five export digests, counts, boundary and owner attestations even for a legitimately empty source. For each export run the Analytics JAR as `java -jar analytics-service-0.1.0-SNAPSHOT.jar verify-archive <producer> <export>`. Check the exit code before retaining its output as `<producer>.verified.csv`. Discard partial output on failure. Record why the five manifests cover the full cut and retain them with restricted access.

After checking the full export, the owning producer operator can run `java -jar analytics-service-0.1.0-SNAPSHOT.jar replay-archive <producer> <export> <event-id-file>`. The event ID file contains one approved original UUID per line. Use the owner's restricted publisher identity through `SDU_ARCHIVE_REPLAY_AMQP_USER`, `SDU_ARCHIVE_REPLAY_AMQP_PASSWORD_FILE`, `SDU_RABBIT_HOST` and `SDU_RABBIT_PORT`. Run the command separately from Analytics runtime. Save the acknowledged event IDs and reconcile them against original receipts. After any ambiguous outcome, reconcile the affected interval and replay only original event IDs.

After controlled replay, compare domain projections and linked alert effects with owner evidence. Record the results and replay completion in the audit. With scope and topology stable, run `analytics-baseline-certify.sql` from the directory containing the five verified files against Analytics only. Supply `boundary`, `actor`, `audit_reference`, `authority_audit`, `archive_audit` and `replay_audit` as psql variables. The transaction requires matching receipts, retained fingerprints, current heads and a valid current operational sample after the boundary before recording the baseline and repairing gaps. A failed check leaves the existing gap open.

## S4 Integration audit inspection

After the S4-D07 provider is available, authenticate as SYSTEM_ADMIN through the configured Gateway and issue `GET /api/v1/integrations/audit`. Use `correlationId` to include records without a task link, or `taskId` to inspect one task. Use `page` and `size` for further results, ordered by createdAt DESC and auditId DESC. Keep tokens out of command logs and saved evidence. Inspect the returned action, outcome, timestamps and linked IDs. Refer protected actor, reason and metadata questions to authorized audit operators. This procedure is read-only.

## Billing finalization recovery

Use the finance finalization-status endpoint to identify the run, loaded registration count, invoice counts, latest error and completion time. A replacement worker can reclaim a processing lease after ten seconds on the database clock. A recorded retryable failure becomes eligible after two seconds. Both paths use the same run and preserve the committed student outcomes. For a VERIFIED term, the worker resumes from the existing work set without calling Enrollment again. It records SUCCESS only when the durable outcomes cover the verified students and no DRAFT or pending student remains. Empty runs use the same completion check.

For FAILED_NONRETRYABLE, capture the run and closure IDs, failure audit, snapshot hash and count, frozen fee policy and due date, and any mismatch between the work set, invoices and outbox. Obtain explicit Project Owner approval for the diagnosed repair and record the approval in the incident evidence. The authorized operator executes the reviewed repair in the Billing database using the maintenance identity.

1. Lock the Billing term, then its existing run. Recheck that the run is FAILED_NONRETRYABLE, has no active claim and still matches the investigated closure and failure.
2. Revalidate the source evidence and apply only the approved repair. For a missing unprocessed student row, establish from the verified snapshot that the student belongs to the work set and check for existing invoice or issuance effects before restoring the missing PENDING row. Preserve all completed outcomes, the VERIFIED snapshot, frozen policy and invoice records. For an unverified snapshot, validate the saved checkpoint against the authoritative closure before resuming. If the evidence remains inconsistent, leave the run blocked.
3. Within the repair transaction, insert the `FINALIZATION_REMEDIATED` audit using the verified operator identity, run ID, incident correlation ID, reason, approval reference and repair details. Set the existing run and term finalization status to PENDING in the same transaction after revalidation. Preserve the original failure audit and snapshot status. Roll back if any mandatory check or audit write fails.
4. Observe normal worker recovery. Verify unchanged issuance effects for completed students, newly completed outcomes for repaired work, and the final run audit and counters. Record the result in the incident evidence.

## Billing worker deployment

Set `SDU_BILLING_ISSUANCE_ENABLED=true` and `SDU_BILLING_OUTBOX_ENABLED=true` in the Billing process environment. Each worker is opt-in. The snapshot loader is enabled by default and uses Billing's existing Enrollment URL and service credential. The publisher requires the RabbitMQ host and port, Billing RabbitMQ password file, management URI and read-only observer password file. The Billing inbox also requires `SDU_BILLING_INBOX_ENABLED=true` for Enrollment event delivery.

The Compose `billing-service` entry enables inbox, issuance and outbox in the existing `s1` profile. It mounts the Billing database, Billing RabbitMQ, observer and OIDC credentials as read-only files. Enable the Gateway `s1` application profile as described in [bootstrap](bootstrap.md). The Compose smoke verifies Draft creation, issuance from the scoped Enrollment snapshot and confirmed Billing publication against the central RabbitMQ definitions. Keep Billing and its internal endpoints on the private network.

## Pending draft reconciliation

Observe `sdu.billing.draft.reconciliation.pending` and `sdu.billing.draft.reconciliation.oldest.seconds`. Use Billing-scoped monitoring access for the operational check. The default threshold is 60 seconds. Set `sdu.billing_pending_age_seconds` in the monitoring session to use the environment's threshold.

```sh
psql -X -v ON_ERROR_STOP=1 --file docs/runbooks/billing-draft-reconciliation-age.sql
```

An `ALERT` means at least one reconciliation marker exceeded the threshold on the Billing database clock. Compare the affected student-term projection to Enrollment's authoritative state and inspect missing or delayed events through the inbox, queue and source archive. The DRAFT returned by the read API stays at its last valid state while pending. Normal event delivery or the verified finalization snapshot clears or supersedes the marker. Confirm that the oldest age and alert clear when the backlog resolves. Preserve the exact invoice credit cap and use the binding-gap replay procedure when archive replay is required.

S1 recovery covers Student, Catalog, Enrollment and Billing fee-policy preparation. S2 adds Billing invoice finalization and messaging recovery. ESB downstream effects are verified in S3. [SDD §§9.8, 15.5, 19–20, 28 and 31](../sdd/SDD-v2.0.md)
