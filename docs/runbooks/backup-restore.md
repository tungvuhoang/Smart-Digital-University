# Coordinated backup and restore

## Capture a checkpoint

1. Block new mutation traffic at the entrypoint. Pause schedulers, outbox publishers, RabbitMQ consumers and external workers that are deployed. Let in-flight database transactions finish and account for outstanding deliveries and external calls before taking copies.
2. Record the UTC checkpoint identifier, application and image versions, issuer, DB migration versions, archive ranges and the outbox/inbox state. Record the broker node name and topology. For deployed integrations, capture the relevant Moodle desired-state versions and accounting payment IDs and read-back results. Keep secrets and personal data in their approved stores.
3. Dump each owned PostgreSQL database independently with `pg_dump --format=custom --file=<checkpoint>/<database>.dump <database>` using its authorized backup credentials. Include Keycloak's database. Retain bootstrap inputs, TLS and secret references separately. Verify the archives with `pg_restore --list` and record their checksums.
4. Preserve the quiesced RabbitMQ data volume using the supported procedure for the pinned broker and record its node identity. Retain the declared topology and definitions. A definitions export describes topology and permissions and contains no queued message bodies. Preserve the event archive and its event IDs for reconciliation. Record backup completion before unpausing processing.

## Restore and reconcile

1. Keep mutation traffic and workers stopped. Verify checkpoint metadata and checksums. Provision the isolated databases and roles and restore each dump using its authorized role. Verify each schema history and application database isolation. Restore Keycloak configuration and issuer, then verify the same realm, client and subject identities.
2. Restore the matched broker volume with its recorded node identity and supported version, or reprovision the topology from the approved definitions. Compare queues, bindings and policies. Use the archive and local outbox/inbox state to identify missing deliveries.
3. Replay only the identified gaps through the supported controlled replay path. Preserve each original event ID and payload. Verify consumer inbox and version checks, quarantine malformed or conflicting messages and retain tombstones. Check Enrollment seats, credits and active registrations against authoritative rows.
4. For deployed Billing and external integration, reconcile invoices to immutable closing snapshots, Moodle to the latest desired version for each student/section pair and Accounting by immutable payment ID. Escalate unmatched external records as integrity incidents. Preserve evidence and resolve discrepancies before resuming processing.
5. Verify health, IAM, DB isolation, broker topology, pending outbox/inbox and business invariants. Resume consumers and workers, then restore mutation traffic after the integrity checks pass.

### Analytics evidence

With Analytics quiesced for the dump, export the cohort checkpoint using `psql -X -q -f analytics-cohort-checkpoint.sql` on Analytics' own database. Retain its SHA-256 alongside the dump checksum and checkpoint metadata in the approved backup store. The evidence identifies committed captures and their closure, snapshot, membership and LOW_CREDITS effects. Keep independent evidence for any committed captures required after the selected checkpoint. The backup interval alone cannot prove which captures committed after it.

Before starting any restored Analytics worker, run `analytics-restore-fence.sql` against the restored Analytics database as the authorized operator with `-v actor=...` and `-v audit_reference=...`. It fences capture and invalidates the historical sample. Re-export the cohort checkpoint and compare it with independent expected evidence. Keep the fence and recovery gap if any required capture is absent or mismatched. After checking the dump and original captures, record the two independently obtained cohort SHA-256 values and the checkpoint audit reference using `analytics-restore-authorize.sql`. This permits future closure captures. Dashboard baseline certification still requires archive reconciliation and a new operational sample. For a verified first deployment, record the deployment audit reference through `analytics-bootstrap-authorization.sql` before admitting events.

S0 verifies the bootstrap and persistence smoke scenarios. Full coordinated restore and event replay acceptance under AT-111 is **DEFERRED TO S5**. [SDD §§30.5–30.6 and AT-111](../sdd/SDD-v2.0.md)
