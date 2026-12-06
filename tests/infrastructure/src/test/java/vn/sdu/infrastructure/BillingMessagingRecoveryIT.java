package vn.sdu.infrastructure;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.GetResponse;
import com.sun.net.httpserver.HttpServer;
import com.sun.tools.attach.VirtualMachine;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.management.ObjectName;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXServiceURL;
import org.erdtman.jcs.JsonCanonicalizer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.*;
import static vn.sdu.infrastructure.BillingReadIT.call;
import static vn.sdu.infrastructure.BillingReadIT.expect;
import static vn.sdu.infrastructure.CoreRecoveryBroker.EXCHANGE;

class BillingMessagingRecoveryIT {
    private static final String ANALYTICS = "sdu.analytics.events.v1";
    private static final String ISSUED = "InvoiceIssued.v1";
    private static final String CREATE_ROUTE = "university.enrollment.created.v1";
    private static final Map<String, String> METRICS = Map.of("SPRING_JMX_ENABLED", "true",
            "MANAGEMENT_ENDPOINTS_JMX_EXPOSURE_INCLUDE", "metrics");
    @TempDir Path temp;
    private BillingInboxFixture fixture;

    @BeforeEach
    void start() throws Exception {
        fixture = new BillingInboxFixture(temp);
        fixture.start();
    }

    @AfterEach
    void stop() throws Exception {
        if (fixture != null) fixture.close();
    }

    @Test
    void commitsDuringBrokerOutageAndRecoversTheSameConfirmedEventAfterWorkerAndBrokerRestart() throws Exception {
        UUID term = UUID.randomUUID(), student = UUID.randomUUID();
        UUID run = verifySingleStudent(term, student);
        assertEquals(0, fixture.rabbit.ready(ANALYTICS));
        fixture.execute("""
                CREATE FUNCTION hold_invoice_publish_mark() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.correlation_id='%s'::uuid AND NEW.status='PUBLISHED' THEN
                        PERFORM pg_advisory_xact_lock(420055);
                    END IF;
                    RETURN NEW;
                END $$;
                """.formatted(run));
        fixture.execute("""
                CREATE TRIGGER hold_invoice_publish_mark BEFORE UPDATE ON outbox_events
                FOR EACH ROW EXECUTE FUNCTION hold_invoice_publish_mark()
                """);
        Event retained;
        UUID invoice;
        try (var barrier = fixture.apps.connection("billing"); var lock = barrier.createStatement()) {
            lock.execute("SELECT pg_advisory_lock(420055)");
            fixture.rabbit.pause();
            boolean paused = true;
            try (var worker = launchPublisher(true)) {
                await("issuance commits while RabbitMQ is stopped", () -> "SUCCESS".equals(fixture.scalar(
                        "SELECT status FROM billing_finalization_runs WHERE run_id=?", run)));
                invoice = (UUID) fixture.scalar("""
                        SELECT invoice_id FROM invoices WHERE term_id=? AND student_id=? AND status='ISSUED'
                        """, term, student);
                assertNotNull(invoice);
                retained = event("billing", invoice, ISSUED);
                assertFalse("PUBLISHED".equals(retained.status()));
                assertEquals(200, call(worker.origin(), "GET", "/actuator/health/readiness", null, null, null).statusCode());
                var metrics = metrics(worker);
                await("Billing reports a pending and ageing outbox during the outage",
                        () -> metric(metrics, "sdu.outbox.pending", "VALUE") == 1
                                && metric(metrics, "sdu.outbox.oldest.unpublished.age", "VALUE") > 0);
                fixture.rabbit.resume();
                paused = false;
                await("broker confirmed the delivery and the PUBLISHED update is blocked", () ->
                        fixture.rabbit.ready(ANALYTICS) == 1 && fixture.number("""
                                SELECT count(*) FROM pg_locks WHERE locktype='advisory' AND objid=420055 AND NOT granted
                                """) == 1);
                assertEquals("PUBLISHING", event("billing", invoice, ISSUED).status());
                kill(worker);
            } finally {
                if (paused) fixture.rabbit.resume();
                lock.execute("SELECT pg_advisory_unlock(420055)");
            }
        } finally {
            fixture.execute("DROP TRIGGER hold_invoice_publish_mark ON outbox_events");
            fixture.execute("DROP FUNCTION hold_invoice_publish_mark()");
        }
        var interrupted = event("billing", invoice, ISSUED);
        assertEquals("PUBLISHING", interrupted.status());
        assertSameEvent(retained, interrupted);
        fixture.rabbit.restart();
        assertEquals(1, fixture.rabbit.ready(ANALYTICS), "the persistent first delivery must survive restart");
        byte[] first = takeDelivery(interrupted);

        // Age only the fault-injected lease, then let the restarted publisher reclaim it normally.
        fixture.execute("UPDATE outbox_events SET lease_until=clock_timestamp()-interval '1 second' WHERE event_id=?",
                interrupted.id());
        try (var worker = launchPublisher(false)) {
            await("interrupted InvoiceIssued is archived after reclaim",
                    () -> "PUBLISHED".equals(event("billing", invoice, ISSUED).status()));
            var archived = event("billing", invoice, ISSUED);
            assertSameEvent(retained, archived);
            assertEquals(interrupted.attempts() + 1, archived.attempts());
            assertArrayEquals(first, takeDelivery(archived));
            assertEquals(0, fixture.rabbit.ready(ANALYTICS));
            var metrics = metrics(worker);
            assertEquals(1, metric(metrics, "sdu.outbox.expired.leases", "COUNT"));
            assertEquals(0, metric(metrics, "sdu.outbox.pending", "VALUE"));
            assertEquals(0, metric(metrics, "sdu.outbox.oldest.unpublished.age", "VALUE"));
            assertEquals(1, fixture.number("""
                    SELECT count(*) FROM audit_records WHERE resource_id=? AND correlation_id=?
                        AND action='FINALIZATION_INVOICE_ISSUED' AND outcome='SUCCESS'
                    """, invoice, run));
            assertEquals(1, fixture.number("""
                    SELECT count(*) FROM invoice_lines WHERE invoice_id=? AND credits=3 AND line_amount_vnd=1350000
                    """, invoice));
        }
    }

    @Test
    void replaysEnrollmentArchiveAfterBindingGapAndRedeliversAfterBillingCommitBeforeAck() throws Exception {
        var apps = fixture.apps;
        var student = apps.launch("student", Map.of());
        var enrollmentEnvironment = fixture.rabbit.environment("enrollment");
        enrollmentEnvironment.putAll(Map.of("SDU_ENROLLMENT_INBOX_ENABLED", "true",
                "SDU_ENROLLMENT_CLOSE_SCHEDULER_ENABLED", "false",
                "SDU_ENROLLMENT_STUDENT_BASE_URL", student.origin().toString(),
                "SDU_ENROLLMENT_CLIENT_SECRET_FILE", apps.serviceSecret("enrollment").toString()));
        var enrollment = apps.launch("enrollment", enrollmentEnvironment);
        var billing = fixture.launch(enrollment.origin().toString());
        var catalogEnvironment = fixture.rabbit.environment("catalog");
        catalogEnvironment.putAll(Map.of("SDU_CATALOG_OUTBOX_ENABLED", "true", "SDU_CATALOG_INBOX_ENABLED", "true",
                "SDU_CATALOG_PREPARATION_WORKER_ENABLED", "true", "SDU_CATALOG_ENROLLMENT_BASE_URL",
                enrollment.origin().toString(), "SDU_CATALOG_BILLING_BASE_URL", billing.origin().toString(),
                "SDU_CATALOG_CLIENT_SECRET_FILE", apps.serviceSecret("catalog").toString()));
        var catalog = apps.launch("catalog", catalogEnvironment);
        UUID section = openSection(catalog);
        UUID registration = field(expect(call(enrollment.origin(), "POST", "/api/v1/registrations",
                apps.foundation().studentToken(), "{\"sectionId\":\"" + section + "\"}", UUID.randomUUID()), 201),
                "registrationId");
        var pending = event("enrollment", registration, CREATE);
        assertEquals("PENDING", pending.status());
        enrollmentEnvironment.put("SDU_ENROLLMENT_OUTBOX_ENABLED", "true");
        try {
            try (var db = apps.connection("enrollment"); var lock = db.createStatement()) {
                db.setAutoCommit(false);
                lock.execute("LOCK TABLE outbox_events IN ACCESS EXCLUSIVE MODE");
                apps.launch("enrollment", enrollmentEnvironment);
                await("Enrollment publisher passed topology validation and is attempting to claim",
                        () -> number("enrollment", """
                                SELECT count(*) FROM pg_locks WHERE relation='outbox_events'::regclass AND NOT granted
                                """) > 0);
                billingBinding(false);
                db.commit();
            }
            await("Enrollment archives the event with surviving Integration and Analytics bindings",
                    () -> "PUBLISHED".equals(event("enrollment", registration, CREATE).status()));
            assertEquals(0, fixture.number("SELECT count(*) FROM inbox_events WHERE event_id=?", pending.id()));
            assertEquals(0, fixture.number("SELECT count(*) FROM invoice_lines WHERE registration_id=?", registration));
            await("the opened event was acknowledged before the recovery attempt", () -> fixture.rabbit.depth(QUEUE) == 0);
            billing.close();
        } finally {
            billingBinding(true);
        }
        var archived = event("enrollment", registration, CREATE);
        assertSameEvent(pending, archived);

        Object committed;
        try (var barrier = new AckBarrier(fixture.rabbit.environment("billing"));
             var consumer = fixture.launch(enrollment.origin().toString(), barrier.settings())) {
            replay(archived);
            assertTrue(barrier.ack.await(18, TimeUnit.SECONDS), "Billing did not ACK the committed receipt");
            committed = draftEffects(archived, registration);
            assertNotNull(committed, "the receipt, projection, invoice and line must already be visible");
            // Keep the ACK blocked while RabbitMQ reports the in-flight delivery.
            await("exactly one unsettled Billing delivery and no ready messages while the ACK is blocked",
                    () -> fixture.rabbit.depth(QUEUE) == 1 && fixture.rabbit.ready(QUEUE) == 0);
            kill(consumer);
        }
        try (var consumer = fixture.launch(enrollment.origin().toString(), METRICS)) {
            var metrics = metrics(consumer);
            await("RabbitMQ redelivers the unsettled event and Billing detects the duplicate",
                    () -> metric(metrics, "sdu.inbox.duplicates", "COUNT") == 1 && fixture.rabbit.depth(QUEUE) == 0);
            assertEquals(committed, draftEffects(archived, registration));
            replay(archived);
            await("operator replay is also deduplicated and ACKed",
                    () -> metric(metrics, "sdu.inbox.duplicates", "COUNT") == 2 && fixture.rabbit.depth(QUEUE) == 0);
            assertEquals(committed, draftEffects(archived, registration));
            assertEquals(1, fixture.number("SELECT count(*) FROM inbox_events WHERE event_id=?", archived.id()));
            assertEquals(1, fixture.number("SELECT count(*) FROM invoice_lines WHERE registration_id=?", registration));
            assertEquals(0, metric(metrics, "sdu.inbox.processing.failures", "COUNT"));
            assertSameEvent(archived, event("enrollment", registration, CREATE));
        }
    }

    private UUID verifySingleStudent(UUID term, UUID student) throws Exception {
        long price = 450000;
        UUID policy = fixture.policy(term, price);
        var row = registration(term, student, 3);
        row.remove(List.of("status", "enrollmentPairVersion", "registeredAt", "cancelledAt"));
        var closed = lifecycle(term, policy, true, 4, price);
        closed.remove(List.of("termVersion", "unitPriceVnd", "readyAt", "openedAt"));
        closed.put("version", 4).put("registrationCount", 1).put("snapshotHash", BillingSnapshotIT.hash(List.of(row)));
        var page = JSON.createObjectNode().put("termId", term.toString())
                .put("closureId", closed.required("closureId").asString()).put("totalRegistrations", 1).putNull("nextCursor");
        page.putArray("items").add(row);
        var authority = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        authority.createContext("/internal/v1/terms/" + term + "/", request -> {
            try (request) {
                var payload = request.getRequestURI().getPath().endsWith("registration-status") ? closed : page;
                byte[] bytes = JSON.writeValueAsBytes(payload);
                request.getResponseHeaders().set("Content-Type", "application/json");
                request.sendResponseHeaders(200, bytes.length);
                request.getResponseBody().write(bytes);
            }
        });
        authority.start();
        try (var loader = fixture.launch("http://127.0.0.1:" + authority.getAddress().getPort())) {
            UUID run = field(expect(call(loader.origin(), "POST", "/api/v1/admin/terms/" + term + "/finalize-invoices",
                    fixture.apps.foundation().financeAdminToken(), "{}", null), 202), "runId");
            await("Billing verifies the invoice input before stopping RabbitMQ", () -> "SNAPSHOT_VERIFIED".equals(
                    fixture.scalar("SELECT status FROM billing_finalization_runs WHERE run_id=?", run)));
            return run;
        } finally {
            authority.stop(0);
        }
    }

    private UUID openSection(S1Applications.Application catalog) throws Exception {
        String academic = fixture.apps.foundation().academicAdminToken();
        Instant now = Instant.ofEpochSecond(number("enrollment", "SELECT floor(extract(epoch FROM clock_timestamp()))"));
        String terms = "/api/v1/admin/terms";
        String sections = "/api/v1/admin/sections";
        UUID term = field(expect(call(catalog.origin(), "POST", terms, academic, """
                {"code":"%s","name":"Messaging recovery","registrationOpenAt":"%s",
                 "registrationCloseAt":"%s","paymentDueAt":"%s"}
                """.formatted(UUID.randomUUID(), now.minusSeconds(30), now.plusSeconds(3600), now.plusSeconds(7200)),
                null), 201), "termId");
        UUID course = field(expect(call(catalog.origin(), "POST", "/api/v1/admin/courses", academic, """
                {"code":"%s","name":"Messaging recovery","defaultCredits":3}
                """.formatted(UUID.randomUUID()), null), 201), "courseId");
        UUID section = field(expect(call(catalog.origin(), "POST", sections, academic, """
                {"termId":"%s","courseId":"%s","sectionCode":"A","capacity":30,"credits":3,
                 "scheduleSlots":[{"dayOfWeek":1,"startTime":"08:00:00","endTime":"10:00:00"}]}
                """.formatted(term, course), null), 201), "sectionId");
        expect(call(catalog.origin(), "POST", sections + "/" + section + "/publish", academic, "{}", null), 200);
        String lifecycle = terms + "/" + term;
        expect(call(catalog.origin(), "POST", lifecycle + "/prepare", academic, "{}", null), 202);
        await("Enrollment is READY", () -> "READY".equals(expect(call(catalog.origin(), "GET", lifecycle
                + "/registration-status", academic, null, null), 200).required("registrationStatus").asString()));
        expect(call(catalog.origin(), "POST", lifecycle + "/open", academic, "{}", null), 200);
        return section;
    }

    private Object draftEffects(Event event, UUID registration) throws Exception {
        return fixture.scalar("""
                SELECT jsonb_build_object('receipt',to_jsonb(r),'projection',to_jsonb(p),
                    'invoice',to_jsonb(i),'line',to_jsonb(l))::text
                FROM inbox_events r JOIN enrollment_projection p ON p.registration_id=r.aggregate_id
                JOIN invoice_lines l USING (registration_id) JOIN invoices i USING (invoice_id)
                WHERE r.event_id=? AND r.outcome='APPLIED' AND p.registration_id=? AND p.status='ACTIVE'
                    AND i.status='DRAFT' AND i.total_credits=3 AND i.amount_vnd=1350000
                    AND l.credits=3 AND l.line_amount_vnd=1350000
                """, event.id(), registration);
    }

    private S1Applications.Application launchPublisher(boolean issuance) throws Exception {
        var env = fixture.rabbit.environment("billing");
        env.putAll(METRICS);
        env.putAll(Map.of("SDU_BILLING_OUTBOX_ENABLED", "true", "SDU_BILLING_ISSUANCE_ENABLED", Boolean.toString(issuance),
                "SDU_BILLING_FINALIZATION_WORKER_ENABLED", "false"));
        return fixture.apps.launch("billing", env);
    }

    private void billingBinding(boolean present) throws Exception {
        try (var connection = fixture.rabbit.connect(); var channel = connection.createChannel()) {
            if (present) channel.queueBind(QUEUE, EXCHANGE, CREATE_ROUTE);
            else channel.queueUnbind(QUEUE, EXCHANGE, CREATE_ROUTE);
        }
    }

    private void replay(Event archive) throws Exception {
        assertEquals("PUBLISHED", archive.status());
        try (var connection = fixture.rabbit.connect(); var channel = connection.createChannel()) {
            var props = new AMQP.BasicProperties.Builder().messageId(archive.id().toString())
                    .correlationId(archive.correlation().toString()).type(archive.type()).contentType("application/json")
                    .contentEncoding("UTF-8").deliveryMode(2).build();
            fixture.rabbit.replay(channel, archive.route(), props, canonicalBody(archive));
        }
    }

    private byte[] takeDelivery(Event event) throws Exception {
        try (var connection = fixture.rabbit.connect(); var channel = connection.createChannel()) {
            GetResponse delivery = channel.basicGet(ANALYTICS, false);
            assertNotNull(delivery);
            assertEquals(event.id().toString(), delivery.getProps().getMessageId());
            assertEquals(event.correlation().toString(), delivery.getProps().getCorrelationId());
            assertEquals(event.type(), delivery.getProps().getType());
            assertEquals(2, delivery.getProps().getDeliveryMode());
            assertEquals("application/json", delivery.getProps().getContentType());
            assertEquals("UTF-8", delivery.getProps().getContentEncoding());
            assertArrayEquals(canonicalBody(event), delivery.getBody());
            channel.basicAck(delivery.getEnvelope().getDeliveryTag(), false);
            return delivery.getBody();
        }
    }

    private Event event(String service, UUID aggregate, String type) throws Exception {
        try (var db = fixture.apps.connection(service); var query = db.prepareStatement("""
                SELECT event_id,correlation_id,event_type,routing_key,payload::text,payload_hash,status,attempts
                FROM outbox_events WHERE aggregate_id=? AND event_type=?
                """)) {
            query.setObject(1, aggregate);
            query.setString(2, type);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next(), "the owning outbox must contain the event");
                var event = new Event(rows.getObject(1, UUID.class), rows.getObject(2, UUID.class), rows.getString(3),
                        rows.getString(4), rows.getString(5), rows.getString(6), rows.getString(7), rows.getLong(8));
                assertFalse(rows.next(), "the owning outbox must contain exactly one matching event");
                return event;
            }
        }
    }

    private static void assertSameEvent(Event first, Event second) {
        assertEquals(first.id(), second.id());
        assertEquals(first.correlation(), second.correlation());
        assertEquals(first.type(), second.type());
        assertEquals(first.route(), second.route());
        assertEquals(first.payload(), second.payload());
        assertEquals(first.hash(), second.hash());
    }

    private static byte[] canonicalBody(Event event) throws Exception {
        byte[] body = new JsonCanonicalizer(event.payload()).getEncodedUTF8();
        assertEquals(event.hash(), HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body)));
        return body;
    }

    static JMXServiceURL metrics(S1Applications.Application app) throws Exception {
        var vm = VirtualMachine.attach(Long.toString(app.process().pid()));
        try {
            return new JMXServiceURL(vm.startLocalManagementAgent());
        } finally {
            vm.detach();
        }
    }

    static double metric(JMXServiceURL url, String name, String statistic) throws Exception {
        try (var connector = JMXConnectorFactory.connect(url)) {
            var bean = new ObjectName("org.springframework.boot:type=Endpoint,name=Metrics");
            JsonNode metric = JSON.valueToTree(connector.getMBeanServerConnection().invoke(bean, "metric",
                    new Object[]{name, List.of()}, new String[]{String.class.getName(), List.class.getName()}));
            return metric.required("measurements").valueStream()
                    .filter(item -> statistic.equals(item.required("statistic").asString()))
                    .findFirst().orElseThrow().required("value").asDouble();
        }
    }

    private long number(String service, String sql) throws Exception {
        try (var db = fixture.apps.connection(service); var statement = db.createStatement();
             var rows = statement.executeQuery(sql)) {
            assertTrue(rows.next());
            return rows.getLong(1);
        }
    }

    private static UUID field(JsonNode json, String key) {
        return UUID.fromString(json.required(key).asString());
    }

    private static void kill(S1Applications.Application worker) throws Exception {
        assertTrue(worker.process().destroyForcibly().waitFor(10, TimeUnit.SECONDS));
    }

    private record Event(UUID id, UUID correlation, String type, String route, String payload, String hash,
                         String status, long attempts) {}

    // The consumer reaches this barrier only after its database transaction returns and it sends Basic.Ack.
    private static final class AckBarrier implements AutoCloseable {
        private final CountDownLatch ack = new CountDownLatch(1);
        private final ServerSocket server;
        private volatile Socket downstream;
        private volatile Socket upstream;

        AckBarrier(Map<String, String> brokerEnv) throws IOException {
            server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
            Thread.startVirtualThread(() -> {
                try (var client = server.accept(); var broker = new Socket(brokerEnv.get("SDU_RABBIT_HOST"),
                        Integer.parseInt(brokerEnv.get("SDU_RABBIT_PORT")))) {
                    downstream = client;
                    upstream = broker;
                    Thread.startVirtualThread(() -> {
                        try {
                            broker.getInputStream().transferTo(client.getOutputStream());
                        } catch (IOException closed) {
                            // Worker termination closes the test connection.
                        }
                    });
                    forwardUntilAck(client, broker);
                } catch (IOException closed) {
                    if (!server.isClosed() && ack.getCount() != 0) throw new java.io.UncheckedIOException(closed);
                }
            });
        }

        private void forwardUntilAck(Socket client, Socket broker) throws IOException {
            var input = new DataInputStream(client.getInputStream());
            var output = broker.getOutputStream();
            output.write(input.readNBytes(8)); // AMQP protocol header precedes the frames.
            while (true) {
                byte[] header = input.readNBytes(7);
                if (header.length < 7) return;
                int length = ByteBuffer.wrap(header, 3, 4).getInt();
                byte[] payload = input.readNBytes(length + 1);
                if (header[0] == 1 && payload.length >= 5
                        && Arrays.equals(payload, 0, 4, new byte[]{0, 60, 0, 80}, 0, 4)) {
                    ack.countDown();
                    continue;
                }
                output.write(header);
                output.write(payload);
            }
        }

        Map<String, String> settings() {
            return Map.of("SDU_RABBIT_HOST", "127.0.0.1", "SDU_RABBIT_PORT", Integer.toString(server.getLocalPort()));
        }

        @Override
        public void close() throws IOException {
            server.close();
            if (downstream != null) downstream.close();
            if (upstream != null) upstream.close();
        }
    }
}
