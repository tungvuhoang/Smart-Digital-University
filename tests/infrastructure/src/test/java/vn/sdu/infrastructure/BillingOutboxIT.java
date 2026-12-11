package vn.sdu.infrastructure;

import com.sun.tools.attach.VirtualMachine;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.management.ObjectName;
import javax.management.openmbean.CompositeData;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXServiceURL;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.JSON;
import static vn.sdu.infrastructure.BillingInboxFixture.await;
import static vn.sdu.infrastructure.CoreRecoveryBroker.EXCHANGE;

class BillingOutboxIT {
    private static final String TYPE = "InvoiceIssued.v1";
    private static final String ROUTE = "university.billing.invoice-issued.v1";
    private static final String QUEUE = "sdu.analytics.events.v1";
    @TempDir static Path temp;
    private static BillingInboxFixture fixture;

    @BeforeAll
    static void start() throws Exception {
        fixture = new BillingInboxFixture(temp);
        fixture.start();
    }

    @AfterAll
    static void stop() throws Exception {
        if (fixture != null) fixture.close();
    }

    @Test
    void blocksDriftAndArchivesTheOriginalEventAfterRepair() throws Exception {
        var event = enqueue();
        binding(false);
        try (var app = launch(Map.of())) {
            await("topology drift recorded", () -> "TOPOLOGY_UNAVAILABLE".equals(error(event)));
            assertEquals("PENDING", state(event));
            assertEquals("DEGRADED", messagingStatus(app));
            assertEquals(200, BillingReadIT.call(app.origin(), "GET", "/actuator/health/readiness",
                    null, null, null).statusCode());
            binding(true);
            await("archive", () -> "PUBLISHED".equals(state(event)));
            assertEquals("UP", messagingStatus(app));
            assertEquals(1, fixture.number("SELECT count(*) FROM outbox_events WHERE event_id=? AND published_at IS NOT NULL", event));
            try (var connection = fixture.rabbit.connect(); var channel = connection.createChannel()) {
                var message = channel.basicGet(QUEUE, true);
                assertNotNull(message);
                assertEquals(event.toString(), message.getProps().getMessageId());
                assertEquals(TYPE, message.getProps().getType());
                assertEquals(2, message.getProps().getDeliveryMode());
                assertEquals("application/json", message.getProps().getContentType());
                assertEquals("UTF-8", message.getProps().getContentEncoding());
                JsonNode archived = JSON.readTree(payload(event));
                assertEquals(archived, JSON.readTree(message.getBody()));
                assertEquals(archived.required("correlationId").asString(), message.getProps().getCorrelationId());
                assertNull(channel.basicGet(QUEUE, true));
            }
        } finally {
            binding(true);
        }
    }

    @Test
    void mandatoryReturnWinsOverThePositiveConfirmWhenBindingDisappearsAfterValidation() throws Exception {
        var event = enqueue();
        S1Applications.Application app = null;
        try {
            try (var db = fixture.apps.connection("billing"); var statement = db.createStatement()) {
                db.setAutoCommit(false);
                statement.execute("LOCK TABLE outbox_events IN ACCESS EXCLUSIVE MODE");
                app = launch(Map.of());
                await("publisher passed topology validation and reached claim", () -> fixture.number("""
                        SELECT count(*) FROM pg_locks WHERE relation='outbox_events'::regclass AND NOT granted
                        """) > 0);
                binding(false);
                db.commit();
            }
            await("positive confirm accompanied by mandatory return", () -> "MANDATORY_RETURN".equals(error(event)));
            assertEquals("PENDING", state(event));
            assertEquals(0, fixture.rabbit.ready(QUEUE));
        } finally {
            if (app != null) app.close();
            binding(true);
            fixture.execute("DELETE FROM outbox_events WHERE event_id=?", event);
        }
    }

    @Test
    void confirmTimeoutRetriesTheSameEventAndExpiredClaimFencesTheOldConfirm() throws Exception {
        try (var proxy = new ConfirmProxy(fixture.rabbit, "billing")) {
            var event = enqueue();
            byte[] original;
            try (var worker = launch(proxy.settings())) {
                await("confirm timeout", () -> "CONFIRM_TIMEOUT".equals(error(event)));
                assertNotEquals("PUBLISHED", state(event));
                original = delivery(event);
            }
            try (var worker = launch(Map.of())) {
                await("retry is archived", () -> "PUBLISHED".equals(state(event)));
                assertArrayEquals(original, delivery(event));
            }
            drain();
        }
        try (var proxy = new ConfirmProxy(fixture.rabbit, "billing")) {
            var event = enqueue();
            try (var worker = launch(proxy.settings())) {
                assertTrue(proxy.confirm.await(18, TimeUnit.SECONDS), "actual broker confirm not observed");
                assertNotNull(fixture.scalar("SELECT claim_token FROM outbox_events WHERE event_id=?", event));
                byte[] first = delivery(event);
                fixture.execute("UPDATE outbox_events SET lease_until=clock_timestamp()-interval '1 second' WHERE event_id=?", event);
                proxy.release.countDown();
                await("expired claim re-published and archived", () -> "PUBLISHED".equals(state(event)));
                assertEquals(2, fixture.number("SELECT attempts FROM outbox_events WHERE event_id=?", event));
                assertArrayEquals(first, delivery(event));
            }
        } finally {
            drain();
        }
    }

    private static S1Applications.Application launch(Map<String, String> overrides) throws Exception {
        var env = fixture.rabbit.environment("billing");
        env.put("SDU_BILLING_OUTBOX_ENABLED", "true");
        env.put("SDU_BILLING_FINALIZATION_WORKER_ENABLED", "false");
        env.put("SPRING_JMX_ENABLED", "true");
        env.put("MANAGEMENT_ENDPOINTS_JMX_EXPOSURE_INCLUDE", "health");
        env.putAll(overrides);
        return fixture.apps.launch("billing", env);
    }

    private static String messagingStatus(S1Applications.Application app) throws Exception {
        var vm = VirtualMachine.attach(Long.toString(app.process().pid()));
        String address;
        try {
            address = vm.startLocalManagementAgent();
        } finally {
            vm.detach();
        }
        try (var connector = JMXConnectorFactory.connect(new JMXServiceURL(address))) {
            var health = new ObjectName("org.springframework.boot:type=Endpoint,name=Health");
            Object result = connector.getMBeanServerConnection().invoke(health, "healthForPath",
                    new Object[]{new String[]{"outboxPublisher"}}, new String[]{String[].class.getName()});
            if (result instanceof Map<?, ?> data) return String.valueOf(data.get("status"));
            if (result instanceof CompositeData data) return String.valueOf(data.get("status"));
            throw new AssertionError("Unexpected Billing messaging health response: " + result);
        }
    }

    private static UUID enqueue() throws Exception {
        var event = UUID.randomUUID();
        var invoice = UUID.randomUUID();
        var correlation = UUID.randomUUID();
        var envelope = JSON.createObjectNode().put("eventId", event.toString()).put("eventType", TYPE)
                .put("occurredAt", BillingInboxFixture.CLOSE_AT).put("correlationId", correlation.toString())
                .putNull("causationId").put("aggregateType", "Invoice").put("aggregateId", invoice.toString())
                .put("aggregateVersion", 2).put("producer", "billing-service");
        envelope.putObject("data").put("invoiceId", invoice.toString()).put("studentId", UUID.randomUUID().toString())
                .put("termId", UUID.randomUUID().toString()).put("closureId", UUID.randomUUID().toString())
                .put("feePolicyId", UUID.randomUUID().toString()).put("status", "ISSUED").put("totalCredits", 3)
                .put("amountVnd", 1350000).put("currency", "VND").put("dueAt", BillingInboxFixture.DUE_AT)
                .put("issuedAt", BillingInboxFixture.CLOSE_AT).putNull("paidAt").putNull("paymentId");
        fixture.execute("""
                INSERT INTO outbox_events(event_id,event_type,aggregate_type,aggregate_id,aggregate_version,routing_key,
                    correlation_id,payload,payload_hash,occurred_at,status,next_attempt_at)
                SELECT ?,?,'Invoice',?,2,?,?,?::jsonb,encode(sha256(convert_to(?,'UTF8')),'hex'),
                    ?::timestamptz,'PENDING',clock_timestamp()
                """, event, TYPE, invoice, ROUTE, correlation, envelope.toString(), envelope.toString(),
                BillingInboxFixture.CLOSE_AT);
        return event;
    }

    private static String payload(UUID event) throws Exception {
        return (String) fixture.scalar("SELECT payload::text FROM outbox_events WHERE event_id=?", event);
    }

    private static String state(UUID event) throws Exception {
        return (String) fixture.scalar("SELECT status FROM outbox_events WHERE event_id=?", event);
    }

    private static String error(UUID event) throws Exception {
        return (String) fixture.scalar("SELECT last_error_code FROM outbox_events WHERE event_id=?", event);
    }

    private static byte[] delivery(UUID event) throws Exception {
        var body = new AtomicReference<byte[]>();
        try (var connection = fixture.rabbit.connect(); var channel = connection.createChannel()) {
            await("broker delivery " + event, () -> {
                var message = channel.basicGet(QUEUE, true);
                if (message == null) return false;
                if (!event.toString().equals(message.getProps().getMessageId())) return false;
                body.set(message.getBody());
                return true;
            });
        }
        return body.get();
    }

    private static void drain() throws Exception {
        try (var connection = fixture.rabbit.connect(); var channel = connection.createChannel()) {
            channel.queuePurge(QUEUE);
        }
    }

    private static void binding(boolean present) throws Exception {
        try (var connection = fixture.rabbit.connect(); var channel = connection.createChannel()) {
            if (present) channel.queueBind(QUEUE, EXCHANGE, ROUTE);
            else channel.queueUnbind(QUEUE, EXCHANGE, ROUTE);
        }
    }

    // Pass real AMQP traffic through while controlling when the worker sees the broker's Basic.Ack.
    static final class ConfirmProxy implements AutoCloseable {
        final CountDownLatch confirm = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        private final ServerSocket server;
        private volatile Socket downstream;
        private volatile Socket upstream;

        ConfirmProxy(CoreRecoveryBroker rabbit, String service) throws Exception {
            server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
            var environment = rabbit.environment(service);
            String host = environment.get("SDU_RABBIT_HOST");
            int port = Integer.parseInt(environment.get("SDU_RABBIT_PORT"));
            Thread.startVirtualThread(() -> {
                try (var client = server.accept(); var broker = new Socket(host, port)) {
                    downstream = client;
                    upstream = broker;
                    Thread.startVirtualThread(() -> {
                        try {
                            client.getInputStream().transferTo(broker.getOutputStream());
                        } catch (IOException closed) {
                            // Closing either side ends the fault-injection connection.
                        }
                    });
                    var frames = new DataInputStream(broker.getInputStream());
                    var output = client.getOutputStream();
                    while (true) {
                        byte[] header = frames.readNBytes(7);
                        if (header.length == 0) return;
                        int length = java.nio.ByteBuffer.wrap(header, 3, 4).getInt();
                        byte[] payload = frames.readNBytes(length + 1);
                        if (header[0] == 1 && payload.length >= 5
                                && Arrays.equals(payload, 0, 4, new byte[]{0, 60, 0, 80}, 0, 4)) {
                            confirm.countDown();
                            if (!release.await(7, TimeUnit.SECONDS)) continue;
                        }
                        output.write(header);
                        output.write(payload);
                        output.flush();
                    }
                } catch (IOException closed) {
                    if (!server.isClosed()) throw new java.io.UncheckedIOException(closed);
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                }
            });
        }

        Map<String, String> settings() {
            return Map.of("SDU_RABBIT_HOST", "127.0.0.1", "SDU_RABBIT_PORT", Integer.toString(server.getLocalPort()));
        }

        @Override
        public void close() throws IOException {
            server.close();
            release.countDown();
            if (downstream != null) downstream.close();
            if (upstream != null) upstream.close();
        }
    }
}
