package vn.sdu.infrastructure;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IntegrationInboxIT {
    @TempDir
    Path directory;

    @Test
    void storesOnlyCurrentPairAndImmutablePaymentAndQuarantinesConflicts() throws Exception {
        try (var esb = new IntegrationIngressFixture(directory)) {
            esb.start();
            esb.launch();
            var create = IntegrationIngressFixture.event("enrollment-created");
            var cancel = IntegrationIngressFixture.event("enrollment-cancelled");
            var original = (ObjectNode) create.required("data");
            String key = original.required("studentId").asString() + ":" + original.required("sectionId").asString();

            esb.publish(IntegrationIngressFixture.CANCELLED, cancel);
            esb.awaitReceipt(cancel, "APPLIED");
            assertEquals("UNENROLLED", esb.scalar("SELECT desired_state FROM target_state WHERE resource_key=?", key));
            esb.publish(IntegrationIngressFixture.CREATED, create);
            esb.awaitReceipt(create, "IGNORED_STALE");

            var reenrol = newDelivery(create);
            String registrationId = UUID.randomUUID().toString();
            reenrol.put("aggregateId", registrationId);
            ((ObjectNode) reenrol.required("data")).put("registrationId", registrationId).put("enrollmentPairVersion", 3);
            esb.publish(IntegrationIngressFixture.CREATED, reenrol);
            esb.awaitReceipt(reenrol, "APPLIED");
            esb.publish(IntegrationIngressFixture.CREATED, reenrol.deepCopy());
            var equal = newDelivery(reenrol);
            esb.publish(IntegrationIngressFixture.CREATED, equal);
            esb.awaitReceipt(equal, "IGNORED_EQUAL");
            var staleConflict = newDelivery(cancel);
            ((ObjectNode) staleConflict.required("data")).put("credits", 4);
            esb.publish(IntegrationIngressFixture.CANCELLED, staleConflict);
            esb.awaitDead(staleConflict, "AGGREGATE_VERSION_CONFLICT");

            var duplicateConflict = reenrol.deepCopy();
            ((ObjectNode) duplicateConflict.required("data")).put("credits", 4);
            esb.publish(IntegrationIngressFixture.CREATED, duplicateConflict);
            esb.awaitDead(duplicateConflict, "EVENT_ID_CONFLICT");
            BillingInboxFixture.await("duplicate delivery counter", () -> esb.metric("sdu.inbox.duplicates") == 1d);
            assertEquals(2d, esb.metric("sdu.inbox.quarantine"));
            assertEquals(3L, esb.scalar("SELECT desired_version FROM target_state WHERE resource_key=?", key));
            assertEquals("ENROLLED", esb.scalar("SELECT desired_state FROM target_state WHERE resource_key=?", key));
            assertEquals("SUPERSEDED", esb.scalar("""
                    SELECT status FROM integration_tasks WHERE resource_key=? AND desired_version=2
                    """, key));
            assertEquals(2L, esb.scalar("SELECT count(*) FROM integration_tasks WHERE resource_key=?", key));

            var payment = IntegrationIngressFixture.event("payment-recorded");
            esb.publish(IntegrationIngressFixture.PAYMENT, payment);
            esb.awaitReceipt(payment, "APPLIED");
            var duplicate = newDelivery(payment);
            esb.publish(IntegrationIngressFixture.PAYMENT, duplicate);
            esb.awaitReceipt(duplicate, "IGNORED_EQUAL");
            String paymentId = payment.required("data").required("paymentId").asString();
            assertEquals(1L, esb.scalar("""
                    SELECT count(*) FROM integration_tasks
                    WHERE target='ACCOUNTING' AND resource_key=? AND desired_version=1
                    """, paymentId));
            var conflict = newDelivery(payment);
            ((ObjectNode) conflict.required("data")).put("amountVnd", 1);
            esb.publish(IntegrationIngressFixture.PAYMENT, conflict);
            esb.awaitDead(conflict, "AGGREGATE_VERSION_CONFLICT");
            assertEquals(1_350_000L, esb.scalar("""
                    SELECT (desired_payload->>'amountVnd')::bigint FROM target_state WHERE resource_key=?
                    """, paymentId));
            assertEquals(3L, esb.scalar("SELECT count(*) FROM outbox_events WHERE status='PENDING'"));

            var invalid = newDelivery(payment);
            ((ObjectNode) invalid.required("data")).remove("paidAt");
            esb.publish(IntegrationIngressFixture.PAYMENT, invalid);
            esb.awaitDead(invalid, "INVALID_EVENT_SCHEMA");
            var unsupported = newDelivery(payment).put("eventType", "PaymentRecorded.v2");
            esb.publish(IntegrationIngressFixture.PAYMENT, unsupported);
            esb.awaitDead(unsupported, "UNSUPPORTED_EVENT");
            awaitAck(esb);
        }
    }

    @Test
    void rollsBackReceiptStateAndTaskOnOutboxFailureAndAcknowledgesOnlyAfterRecovery() throws Exception {
        try (var esb = new IntegrationIngressFixture(directory)) {
            esb.start();
            esb.execute("""
                    CREATE FUNCTION reject_status_fixture() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN RAISE EXCEPTION 'controlled outbox failure'; END $$;
                    CREATE TRIGGER reject_status_fixture BEFORE INSERT ON outbox_events
                        FOR EACH ROW EXECUTE FUNCTION reject_status_fixture()
                    """);
            esb.launch();
            var event = IntegrationIngressFixture.event("enrollment-created");
            esb.publish(IntegrationIngressFixture.CREATED, event);
            esb.awaitDeliveryFailures(1);
            awaitInFlight(esb);
            assertEquals(0L, esb.scalar("SELECT count(*) FROM inbox_events"));
            assertEquals(0L, esb.scalar("SELECT count(*) FROM target_state"));
            assertEquals(0L, esb.scalar("SELECT count(*) FROM integration_tasks"));
            assertEquals(0L, esb.scalar("SELECT count(*) FROM outbox_events"));
            esb.execute("DROP TRIGGER reject_status_fixture ON outbox_events");
            esb.awaitReceipt(event, "APPLIED");
            awaitAck(esb);
            assertEquals(1L, esb.scalar("SELECT count(*) FROM target_state"));
            assertEquals(1L, esb.scalar("SELECT count(*) FROM integration_tasks"));
            assertEquals(1L, esb.scalar("SELECT count(*) FROM outbox_events"));

            esb.execute("REVOKE CONNECT ON DATABASE integration_db FROM integration_runtime");
            try {
                var payment = IntegrationIngressFixture.event("payment-recorded");
                esb.publish(IntegrationIngressFixture.PAYMENT, payment);
                esb.awaitDeliveryFailures(2);
                awaitInFlight(esb);
                assertEquals(1L, esb.scalar("SELECT count(*) FROM inbox_events"));
                esb.execute("GRANT CONNECT ON DATABASE integration_db TO integration_runtime");
                esb.awaitReceipt(payment, "APPLIED");
                awaitAck(esb);
            } finally {
                esb.execute("GRANT CONNECT ON DATABASE integration_db TO integration_runtime");
            }
        }
    }

    @Test
    void redeliversOnBothSidesOfCommitAndKeepsOneEffect() throws Exception {
        try (var esb = new IntegrationIngressFixture(directory)) {
            esb.start();
            esb.execute("""
                    CREATE FUNCTION hold_inbox_commit_fixture() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                        PERFORM set_config('lock_timeout', '20s', true);
                        PERFORM pg_advisory_xact_lock(430074);
                        RETURN NEW;
                    END $$;
                    CREATE CONSTRAINT TRIGGER hold_inbox_commit_fixture
                        AFTER INSERT ON outbox_events DEFERRABLE INITIALLY DEFERRED
                        FOR EACH ROW EXECUTE FUNCTION hold_inbox_commit_fixture()
                    """);
            var event = IntegrationIngressFixture.event("enrollment-created");
            esb.launch();
            try (var db = esb.connect(); var lock = db.createStatement()) {
                lock.execute("SELECT pg_advisory_lock(430074)");
                esb.publish(IntegrationIngressFixture.CREATED, event);
                String pending = "SELECT pid FROM pg_locks WHERE locktype='advisory' AND objid=430074 AND NOT granted";
                BillingInboxFixture.await("consumer reaches the before-commit barrier", () -> esb.scalar(pending) != null);
                awaitInFlight(esb);
                assertEquals(0L, esb.scalar("SELECT count(*) FROM inbox_events"));
                esb.kill();
                var pid = esb.scalar(pending);
                if (pid != null) {
                    try (var runtime = esb.connectRuntime();
                         var terminate = runtime.prepareStatement("SELECT pg_terminate_backend(?, 5000)")) {
                        terminate.setObject(1, pid);
                        try (var ended = terminate.executeQuery()) {
                            assertTrue(ended.next() && ended.getBoolean(1));
                        }
                    }
                }
            }
            assertEquals(0L, esb.scalar("SELECT count(*) FROM integration_tasks"));
            esb.execute("DROP TRIGGER hold_inbox_commit_fixture ON outbox_events");
            BillingInboxFixture.await("broker recovers the uncommitted event", () -> esb.rabbit.ready(IntegrationIngressFixture.INGRESS) == 1);
            Object task;
            try (var barrier = new BillingMessagingRecoveryIT.AckBarrier(esb.rabbit.environment("integration"))) {
                esb.launch(barrier.settings());
                assertTrue(barrier.ack.await(18, TimeUnit.SECONDS), "ESB sends manual ACK after commit");
                awaitInFlight(esb);
                esb.awaitReceipt(event, "APPLIED");
                task = esb.scalar("SELECT task_id FROM integration_tasks");
                assertNotNull(task);
                esb.kill();
            }
            esb.launch();
            BillingInboxFixture.await("ESB deduplicates the committed event after broker redelivery",
                    () -> esb.metric("sdu.inbox.duplicates") == 1d);
            awaitAck(esb);
            assertEquals(task, esb.scalar("SELECT task_id FROM integration_tasks"));
            assertEquals(1L, esb.scalar("SELECT count(*) FROM inbox_events"));
            assertEquals(1L, esb.scalar("SELECT count(*) FROM integration_tasks"));
            assertEquals(1L, esb.scalar("SELECT count(*) FROM outbox_events"));
        }
    }

    @Test
    void concurrentConsumersSerializePairVersions() throws Exception {
        try (var esb = new IntegrationIngressFixture(directory)) {
            esb.start();
            esb.launch();
            var create = IntegrationIngressFixture.event("enrollment-created");
            var cancel = IntegrationIngressFixture.event("enrollment-cancelled");
            String newRegistration = UUID.randomUUID().toString();
            create.put("aggregateId", newRegistration);
            ((ObjectNode) create.required("data")).put("registrationId", newRegistration).put("enrollmentPairVersion", 3);
            String resource = "sdu:integration:resource:MOODLE:" + create.at("/data/studentId").asString()
                    + ":" + create.at("/data/sectionId").asString();
            try (var second = esb.anotherConsumer()) {
                try (var db = esb.connect();
                     var lock = db.prepareStatement("SELECT pg_advisory_lock(hashtextextended(?,0))")) {
                    lock.setString(1, resource);
                    lock.execute();
                    int barrierPid = backendPid(db);
                    esb.publish(IntegrationIngressFixture.CREATED, create);
                    esb.publish(IntegrationIngressFixture.CANCELLED, cancel);
                    BillingInboxFixture.await("two consumers wait on the same resource concurrently", () ->
                            2L == (long) esb.scalar("""
                                    SELECT count(DISTINCT waiter.pid) FROM pg_locks waiter
                                    JOIN pg_locks barrier USING (locktype, database, classid, objid, objsubid)
                                    WHERE locktype='advisory' AND NOT waiter.granted AND barrier.granted
                                    AND barrier.pid=? AND waiter.pid<>barrier.pid
                                    """, barrierPid));
                }
                esb.awaitReceipt(create, "APPLIED");
                awaitAck(esb);
            }
            assertEquals(2L, esb.scalar("SELECT count(*) FROM inbox_events"));
            assertEquals(3L, esb.scalar("SELECT desired_version FROM target_state"));
            assertEquals("ENROLLED", esb.scalar("SELECT desired_state FROM target_state"));
            assertEquals(0L, esb.scalar("SELECT count(*) FROM integration_tasks WHERE operation='UNENROL' AND status<>'SUPERSEDED'"));
        }
    }

    private static int backendPid(java.sql.Connection connection) throws Exception {
        try (var query = connection.createStatement(); var row = query.executeQuery("SELECT pg_backend_pid()")) {
            assertTrue(row.next());
            return row.getInt(1);
        }
    }

    private static ObjectNode newDelivery(ObjectNode event) {
        return event.deepCopy().put("eventId", UUID.randomUUID().toString());
    }

    private static void awaitInFlight(IntegrationIngressFixture esb) throws Exception {
        BillingInboxFixture.await("delivery is unacknowledged", () ->
                esb.rabbit.ready(IntegrationIngressFixture.INGRESS) == 0
                        && esb.rabbit.depth(IntegrationIngressFixture.INGRESS) == 1);
    }

    private static void awaitAck(IntegrationIngressFixture esb) throws Exception {
        BillingInboxFixture.await("delivery is acknowledged",
                () -> esb.rabbit.depth(IntegrationIngressFixture.INGRESS) == 0);
    }
}
