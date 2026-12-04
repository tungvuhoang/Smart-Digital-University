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

S1 recovery covers Student, Catalog, Enrollment and Billing fee-policy preparation. Billing invoice and ESB downstream effects are deferred to their implementation sprints. [SDD §§19–20, 28 and 31](../sdd/SDD-v2.0.md)
