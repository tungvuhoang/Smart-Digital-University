package vn.sdu.infrastructure;

import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
