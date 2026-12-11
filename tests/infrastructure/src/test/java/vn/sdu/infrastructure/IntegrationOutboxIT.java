package vn.sdu.infrastructure;

import com.rabbitmq.client.GetResponse;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.erdtman.jcs.JsonCanonicalizer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.await;
import static vn.sdu.infrastructure.CoreRecoveryBroker.EXCHANGE;

class IntegrationOutboxIT {
    static final String STATUS = "university.integration.status-changed.v1";
    static final String ANALYTICS = "sdu.analytics.events.v1";
    static final Map<String, String> PUBLISH = Map.of("SDU_INTEGRATION_OUTBOX_ENABLED", "true");
    @TempDir Path directory;

    @Test
    void publishesLatestStatusWithCanonicalIdentityAndPersistentBody() throws Exception {
        try (var esb = new IntegrationIngressFixture(directory)) {
            esb.start();
            esb.launch(PUBLISH);
            for (String kind : new String[]{"enrollment-created", "enrollment-cancelled"}) {
                var input = IntegrationIngressFixture.event(kind);
                boolean created = kind.equals("enrollment-created");
                esb.publish(created ? IntegrationIngressFixture.CREATED : IntegrationIngressFixture.CANCELLED, input);
                esb.awaitReceipt(input, "APPLIED");
                var delivery = take(esb, ANALYTICS);
                var event = new JsonMapper().readTree(delivery.getBody());
                var id = UUID.fromString(delivery.getProps().getMessageId());
                long version = created ? 1 : 2;
                assertEquals(input.required("eventId"), event.required("causationId"));
                assertEquals(input.required("correlationId").asString(), delivery.getProps().getCorrelationId());
                assertEquals("IntegrationStatusChanged.v1", delivery.getProps().getType());
                assertEquals("application/json", delivery.getProps().getContentType());
                assertEquals("UTF-8", delivery.getProps().getContentEncoding());
                assertEquals(2, delivery.getProps().getDeliveryMode());
                assertEquals(id.toString(), event.required("eventId").asString());
                assertEquals(version, event.required("aggregateVersion").asLong());
                assertEquals(version, event.required("data").required("statusVersion").asLong());
                assertEquals(version, event.required("data").required("desiredVersion").asLong());
                assertEquals("PENDING", event.required("data").required("syncStatus").asString());
                assertEquals(esb.scalar("SELECT target_state_id::text FROM target_state"), event.required("aggregateId").asString());
                assertArrayEquals(body(esb, id), delivery.getBody());
                await("event archived after positive, routed confirm", () ->
                        "PUBLISHED".equals(esb.scalar("SELECT status FROM outbox_events WHERE event_id=?", id)));
            }
        }
    }

    @Test
    void blocksMissingBindingsAndHonorsMandatoryReturnInTheValidationGap() throws Exception {
        try (var esb = new IntegrationIngressFixture(directory)) {
            esb.start();
            esb.launch();
            var input = IntegrationIngressFixture.event("payment-recorded");
            esb.publish(IntegrationIngressFixture.PAYMENT, input);
            esb.awaitReceipt(input, "APPLIED");
            esb.kill();
            UUID id = (UUID) esb.scalar("SELECT event_id FROM outbox_events");
            byte[] original = body(esb, id);
            binding(esb, false);
            esb.launch(PUBLISH);
            await("observer detects missing binding", () -> "TOPOLOGY_UNAVAILABLE".equals(
                    esb.scalar("SELECT last_error_code FROM outbox_events")));
            assertEquals(1d, esb.metric("sdu.outbox.pending"));
            assertTrue(esb.metric("sdu.outbox.oldest.unpublished.age") > 0d);
            await("broker reports integration queue depth", () -> esb.metric(
                    "sdu.rabbit.queue.depth?tag=queue:sdu.integration.events.v1") == 0d);
            assertNull(esb.scalar("SELECT published_at FROM outbox_events"));
            esb.kill();
            binding(esb, true);
            esb.execute("UPDATE outbox_events SET next_attempt_at=clock_timestamp()");
            try (var db = esb.connect(); var lock = db.createStatement()) {
                db.setAutoCommit(false);
                lock.execute("LOCK TABLE outbox_events IN ACCESS EXCLUSIVE MODE");
                esb.launch(PUBLISH);
                awaitClaimBarrier(esb);
                binding(esb, false);
                db.commit();
            }
            await("positive unroutable confirm did not publish the event", () -> "MANDATORY_RETURN".equals(
                    esb.scalar("SELECT last_error_code FROM outbox_events")));
            assertTrue(esb.metric("sdu.outbox.mandatory.returns") >= 1d);
            assertNull(esb.scalar("SELECT published_at FROM outbox_events"));
            binding(esb, true);
            assertArrayEquals(original, take(esb, ANALYTICS).getBody());
            await("repaired binding permits normal retry", () ->
                    "PUBLISHED".equals(esb.scalar("SELECT status FROM outbox_events WHERE event_id=?", id)));
        }
    }

    @Test
    void retriesUnchangedStatusEventAfterRealBrokerConfirmTimesOut() throws Exception {
        try (var esb = new IntegrationIngressFixture(directory)) {
            esb.start();
            esb.launch();
            var event = IntegrationIngressFixture.event("payment-recorded");
            esb.publish(IntegrationIngressFixture.PAYMENT, event);
            esb.awaitReceipt(event, "APPLIED");
            esb.kill();
            UUID id = (UUID) esb.scalar("SELECT event_id FROM outbox_events");
            byte[] original = body(esb, id);
            try (var proxy = new BillingOutboxIT.ConfirmProxy(esb.rabbit, "integration")) {
                var settings = new HashMap<>(PUBLISH);
                settings.putAll(proxy.settings());
                settings.put("SDU_INTEGRATION_INBOX_ENABLED", "false");
                esb.launch(settings);
                assertTrue(proxy.confirm.await(18, TimeUnit.SECONDS), "RabbitMQ sent a real publisher confirm");
                await("ESB records a missing confirm", () ->
                        "CONFIRM_TIMEOUT".equals(esb.scalar("SELECT last_error_code FROM outbox_events WHERE event_id=?", id)));
                assertNull(esb.scalar("SELECT published_at FROM outbox_events WHERE event_id=?", id));
                var first = take(esb, ANALYTICS);
                assertEquals(id.toString(), first.getProps().getMessageId());
                assertArrayEquals(original, first.getBody());
                esb.kill();
            }
            esb.launch(PUBLISH);
            var retry = take(esb, ANALYTICS);
            assertEquals(id.toString(), retry.getProps().getMessageId());
            assertArrayEquals(original, retry.getBody());
            await("a confirmed routed retry archives the status event", () ->
                    "PUBLISHED".equals(esb.scalar("SELECT status FROM outbox_events WHERE event_id=?", id)));
        }
    }

    static void awaitClaimBarrier(IntegrationIngressFixture esb) throws Exception {
        await("topology validation finished before publisher claim", () -> (long) esb.scalar("""
                SELECT count(*) FROM pg_locks WHERE relation='outbox_events'::regclass AND NOT granted
                """) > 0);
    }

    static void binding(IntegrationIngressFixture esb, boolean present) throws Exception {
        try (var connection = esb.rabbit.connect(); var channel = connection.createChannel()) {
            if (present) channel.queueBind(ANALYTICS, EXCHANGE, STATUS);
            else channel.queueUnbind(ANALYTICS, EXCHANGE, STATUS);
        }
    }

    static byte[] body(IntegrationIngressFixture esb, UUID event) throws Exception {
        return new JsonCanonicalizer((String) esb.scalar("SELECT payload::text FROM outbox_events WHERE event_id=?",
                event)).getEncodedUTF8();
    }

    static GetResponse take(IntegrationIngressFixture esb, String queue) throws Exception {
        try (var connection = esb.rabbit.connect(); var channel = connection.createChannel()) {
            var status = new AtomicReference<GetResponse>();
            await("persistent status delivery", () -> {
                var delivery = channel.basicGet(queue, false);
                if (delivery == null) return false;
                channel.basicAck(delivery.getEnvelope().getDeliveryTag(), false);
                if (!STATUS.equals(delivery.getEnvelope().getRoutingKey())) return false;
                status.set(delivery);
                return true;
            });
            return status.get();
        }
    }
}
