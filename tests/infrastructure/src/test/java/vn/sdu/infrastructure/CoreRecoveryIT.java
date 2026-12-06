package vn.sdu.infrastructure;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.GetResponse;
import com.sun.tools.attach.VirtualMachine;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import javax.management.ObjectName;
import javax.management.openmbean.CompositeData;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXServiceURL;
import org.erdtman.jcs.JsonCanonicalizer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.CoreRecoveryBroker.*;

class CoreRecoveryIT {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final JsonMapper JSON = new JsonMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private static final String TERMS = "/api/v1/admin/terms";
    private static final String SECTIONS = "/api/v1/admin/sections";
    private static final String CREATED = "EnrollmentCreated.v1";
    private static final String PUBLISHED = "SectionPublished.v1";
    private static final Duration RECOVERY = Duration.ofSeconds(80);
    @TempDir static Path directory;
    private static S1Applications apps;
    private static CoreRecoveryBroker broker;
    private static S1Applications.Application student;
    private static S1Applications.Application billing;
    private static S1Applications.Application catalog;
    private static S1Applications.Application enrollment;

    @BeforeAll
    static void start() throws Exception {
        apps = new S1Applications(directory);
        apps.start();
        broker = new CoreRecoveryBroker(directory.resolve("broker"));
        broker.start();
        student = launchStudent();
        billing = apps.launch("billing", Map.of());
        enrollment = launchEnrollment();
        catalog = launchCatalog(true);
    }

    @AfterAll
    static void stop() throws Exception {
        try {
            if (apps != null) apps.close();
        } finally {
            if (broker != null) broker.close();
        }
    }

    @Test
    void brokerOutageRegistration() throws Exception {
        var section = openTerm();
        String token = apps.foundation().studentToken();
        UUID studentId = id(expect(call(student.origin(), "GET", "/api/v1/me", token, null, null), 200), "studentId");
        awaitPublished("student", studentId, "StudentStatusChanged.v1");
        UUID key = UUID.randomUUID();
        int before = broker.depth(INTEGRATION);
        assertEquals(0, before);
        assertEquals(0, broker.ready(INTEGRATION));
        Event retained;
        JsonNode registration;
        broker.pause();
        try {
            registration = register(section, token, key);
            UUID id = id(registration, "registrationId");
            retained = event("enrollment", id, CREATED);
            assertNotEquals("PUBLISHED", retained.state());
            assertEquals(1L, number("enrollment", "SELECT count(*) FROM registrations WHERE registration_id=? AND status='ACTIVE'", id));
            assertEquals(1L, number("enrollment", "SELECT used_seats FROM seat_ledger WHERE section_id=?", section.section()));
            assertEquals(3L, number("enrollment", "SELECT credits FROM student_term_state WHERE term_id=?", section.term()));
            assertEquals(1L, number("enrollment", "SELECT count(*) FROM idempotency_requests WHERE resource_id=? AND response_status=201", id));
            assertEquals(registration, register(section, token, key));
            assertEquals(retained.id(), event("enrollment", id, CREATED).id());
            var initial = oldestUnpublished();
            assertEquals("OK", initial.alert());
            var overdue = await("real backlog crosses the alert threshold", RECOVERY, () -> {
                var sample = oldestUnpublished();
                return "ALERT".equals(sample.alert()) ? sample : null;
            });
            assertTrue(overdue.pending() >= 1 && overdue.age() > 60);
            System.out.printf("CoreRecoveryIT outbox backlog pending=%d ageSeconds=%.3f alert=%s%n",
                    overdue.pending(), overdue.age(), overdue.alert());
        } finally {
            broker.resume();
        }
        var archived = awaitPublished("enrollment", id(registration, "registrationId"), CREATED);
        assertSameEvent(retained, archived);
        await("integration queue receives registration event", RECOVERY, () -> broker.ready(INTEGRATION) == 1 ? true : null);
        int enqueued = await("broker observes total queue depth after enqueue", Duration.ofSeconds(15), () -> {
            int depth = broker.depth(INTEGRATION);
            return depth == 1 ? depth : null;
        });
        try (var connection = broker.connect(); var channel = connection.createChannel()) {
            GetResponse received = channel.basicGet(INTEGRATION, false);
            assertDelivery(archived, received);
            assertEquals(1, broker.depth(INTEGRATION), "The in-flight delivery still counts before manual ACK");
            channel.basicAck(received.getEnvelope().getDeliveryTag(), false);
        }
        await("integration queue is empty after manual ACK", Duration.ofSeconds(10),
                () -> broker.depth(INTEGRATION) == 0 ? true : null);
        System.out.printf("CoreRecoveryIT queue=%s depth before=%d enqueued=%d afterManualAck=%d%n",
                INTEGRATION, before, enqueued, broker.depth(INTEGRATION));
        assertEquals("OK", oldestUnpublished().alert());
    }

    @Test
    void archiveReplay() throws Exception {
        var section = draftSection();
        publish(section);
        var archived = awaitPublished("catalog", section.section(), PUBLISHED);
        await("Enrollment commits the original inbox receipt", RECOVERY, () -> observedSection(section, archived));
        await("Enrollment acknowledges its original delivery", RECOVERY, () -> broker.depth(ENROLLMENT) == 0 ? true : null);
        var projectionVersion = scalar("enrollment", "SELECT xmin::text FROM catalog_projection WHERE section_id=?", section.section());
        terminate(enrollment);
        try {
            assertEquals(0, broker.ready(ENROLLMENT));
            replay(archived);
            replay(archived);
            assertEquals(2, broker.ready(ENROLLMENT));
        } finally {
            restartEnrollment();
        }
        await("Enrollment acknowledges both archive replays", RECOVERY, () -> broker.depth(ENROLLMENT) == 0 ? true : null);
        assertNotNull(observedSection(section, archived));
        assertEquals(projectionVersion, scalar("enrollment", "SELECT xmin::text FROM catalog_projection WHERE section_id=?", section.section()));
        assertSameEvent(archived, event("catalog", section.section(), PUBLISHED));
    }

    @Test
    void partialBindingRecovery() throws Exception {
        var section = draftSection();
        terminate(catalog);
        catalog = launchCatalog(false);
        publish(section);
        assertEquals("PENDING", event("catalog", section.section(), PUBLISHED).state());
        terminate(catalog);

        Event archived;
        try (var db = apps.connection("catalog"); var statement = db.createStatement()) {
            db.setAutoCommit(false);
            statement.execute("LOCK TABLE outbox_events IN ACCESS EXCLUSIVE MODE");
            catalog = launchCatalog(true);
            // A waiting claim proves the publisher passed its topology read before the binding is removed.
            await("Catalog publisher finishes topology validation and reaches its claim", Duration.ofSeconds(20), () ->
                    number("catalog", "SELECT count(*) FROM pg_locks WHERE relation='outbox_events'::regclass AND NOT granted")
                            > 0 ? true : null);
            broker.sectionBinding(false);
            db.commit();
        }
        try {
            archived = awaitPublished("catalog", section.section(), PUBLISHED);
            assertEquals(0L, number("enrollment", "SELECT count(*) FROM catalog_projection WHERE section_id=?", section.section()));
            assertEquals(0L, number("enrollment", "SELECT count(*) FROM inbox_events WHERE event_id=?", archived.id()));
            terminate(enrollment);
        } finally {
            broker.sectionBinding(true);
        }
        try {
            replay(archived);
            assertEquals(1, broker.ready(ENROLLMENT));
        } finally {
            restartEnrollment();
        }
        await("the repaired consumer applies the archived event", RECOVERY, () -> observedSection(section, archived));
        await("the repaired consumer acknowledges delivery", RECOVERY, () -> broker.depth(ENROLLMENT) == 0 ? true : null);
        assertSameEvent(archived, event("catalog", section.section(), PUBLISHED));
        System.out.printf("CoreRecoveryIT archive recovery route=%s eventId=%s outcome=APPLIED%n", archived.route(), archived.id());
    }

    @Test
    void brokerRestart() throws Exception {
        var section = openTerm();
        assertEquals(0, broker.ready(INTEGRATION));
        var registration = register(section, apps.foundation().studentToken(), UUID.randomUUID());
        UUID id = id(registration, "registrationId");
        var archived = awaitPublished("enrollment", id, CREATED);
        assertEquals(1, broker.ready(INTEGRATION));
        boolean portsChanged = broker.restart();
        try {
            assertEquals(1, broker.ready(INTEGRATION));
            acknowledge(archived, INTEGRATION);
        } finally {
            if (portsChanged) {
                System.out.println("CoreRecoveryIT Docker remapped RabbitMQ ports after restart");
                terminate(enrollment);
                terminate(student);
                student = launchStudent();
                restartEnrollment();
            }
        }
        assertEquals(1L, number("enrollment", "SELECT count(*) FROM registrations WHERE registration_id=? AND status='ACTIVE'", id));
        assertSameEvent(archived, event("enrollment", id, CREATED));
    }

    @Test
    void readinessIndependent() throws Exception {
        var section = openTerm();
        await("outbox is initially healthy", RECOVERY, () -> "UP".equals(messagingStatus()) ? true : null);
        broker.pause();
        try {
            await("outbox publisher reports messaging DEGRADED", Duration.ofSeconds(15),
                    () -> "DEGRADED".equals(messagingStatus()) ? true : null);
            var readiness = expect(call(enrollment.origin(), "GET", "/actuator/health/readiness", null, null, null), 200);
            assertEquals("UP", readiness.required("status").asString());
            expect(call(enrollment.origin(), "GET", "/api/v1/sections/" + section.section() + "/availability",
                    apps.foundation().studentToken(), null, null), 200);
            System.out.printf("CoreRecoveryIT during outage messaging=%s readiness=%s%n",
                    messagingStatus(), readiness.required("status").asString());
        } finally {
            broker.resume();
        }
        await("outbox returns to UP after broker recovery", RECOVERY, () -> "UP".equals(messagingStatus()) ? true : null);
    }

    @Test
    void expiredOutboxAfterRestart() throws Exception {
        var section = openTerm();
        assertEquals(0, broker.ready(INTEGRATION));
        try (var barrier = apps.connection("enrollment"); var lock = barrier.createStatement()) {
            lock.execute("SELECT pg_advisory_lock(410156)");
            installConfirmBarrier();
            var registered = register(section, apps.foundation().studentToken(), UUID.randomUUID());
            UUID registration = id(registered, "registrationId");
            var claimed = await("broker has accepted event while PUBLISHED update waits", Duration.ofSeconds(20), () -> {
                var current = event("enrollment", registration, CREATED);
                return "PUBLISHING".equals(current.state()) && broker.ready(INTEGRATION) == 1 ? current : null;
            });
            assertEquals(1L, claimed.attempts());
            terminate(enrollment);
            assertSameEvent(claimed, event("enrollment", registration, CREATED));
            assertEquals("PUBLISHING", event("enrollment", registration, CREATED).state());
            lock.execute("SELECT pg_advisory_unlock(410156)");
            restartEnrollment();
            var recovered = awaitPublished("enrollment", registration, CREATED);
            assertSameEvent(claimed, recovered);
            assertEquals(2L, recovered.attempts());
            try (var connection = broker.connect(); var channel = connection.createChannel()) {
                var first = channel.basicGet(INTEGRATION, false);
                var second = channel.basicGet(INTEGRATION, false);
                assertDelivery(recovered, first);
                assertDelivery(recovered, second);
                assertArrayEquals(first.getBody(), second.getBody());
                channel.basicNack(second.getEnvelope().getDeliveryTag(), true, true);
            }
            try (var esb = new IntegrationIngressFixture(Files.createTempDirectory(directory, "esb-confirm"), broker)) {
                esb.start();
                esb.launch();
                verifyCamelEffect(esb, recovered);
            }
            assertEquals(1L, number("enrollment", "SELECT count(*) FROM registrations WHERE registration_id=?", registration));
            assertEquals(1L, number("enrollment", "SELECT used_seats FROM seat_ledger WHERE section_id=?", section.section()));
            System.out.printf("CoreRecoveryIT interrupted claim recovered eventId=%s attempts=%d%n", recovered.id(), recovered.attempts());
        }
    }

    @Test
    void repairsIntegrationBindingAndReplaysTheOriginalEnrollmentArchive() throws Exception {
        var section = openTerm();
        var env = enrollmentEnvironment();
        env.put("SDU_ENROLLMENT_OUTBOX_ENABLED", "false");
        terminate(enrollment);
        enrollment = apps.launch("enrollment", env);
        var registered = register(section, apps.foundation().studentToken(), UUID.randomUUID());
        UUID registration = id(registered, "registrationId");
        var original = event("enrollment", registration, CREATED);
        assertEquals("PENDING", original.state());
        terminate(enrollment);

        try (var esb = new IntegrationIngressFixture(Files.createTempDirectory(directory, "esb-replay"), broker)) {
            esb.start();
            try {
                try (var db = apps.connection("enrollment"); var lock = db.createStatement()) {
                    db.setAutoCommit(false);
                    lock.execute("LOCK TABLE outbox_events IN ACCESS EXCLUSIVE MODE");
                    restartEnrollment();
                    await("Enrollment validated topology and reached the claim", RECOVERY, () ->
                            number("enrollment", """
                                    SELECT count(*) FROM pg_locks
                                    WHERE relation='outbox_events'::regclass AND NOT granted
                                    """) > 0 ? true : null);
                    integrationBinding(false);
                    db.commit();
                }
                var archived = awaitPublished("enrollment", registration, CREATED);
                assertSameEvent(original, archived);
                assertEquals(0, broker.ready(INTEGRATION));
                assertEquals(0L, esb.scalar("SELECT count(*) FROM inbox_events"));
            } finally {
                integrationBinding(true);
            }
            var archived = event("enrollment", registration, CREATED);
            replay(archived);
            replay(archived);
            assertEquals(2, broker.ready(INTEGRATION));
            esb.launch();
            verifyCamelEffect(esb, archived);
        }
    }

    private static void integrationBinding(boolean present) throws Exception {
        try (var connection = broker.connect(); var channel = connection.createChannel()) {
            String route = IntegrationIngressFixture.CREATED;
            if (present) channel.queueBind(INTEGRATION, EXCHANGE, route);
            else channel.queueUnbind(INTEGRATION, EXCHANGE, route);
        }
    }

    private static void verifyCamelEffect(IntegrationIngressFixture esb, Event source) throws Exception {
        await("Camel acknowledges both deliveries", RECOVERY,
                () -> broker.depth(INTEGRATION) == 0 ? true : null);
        assertEquals("APPLIED", esb.scalar("SELECT outcome FROM inbox_events WHERE event_id=?", source.id()));
        assertEquals(1L, esb.scalar("SELECT count(*) FROM inbox_events"));
        assertEquals(1L, esb.scalar("SELECT count(*) FROM integration_tasks WHERE event_id=?", source.id()));
        assertEquals(1L, esb.scalar("SELECT count(*) FROM target_state WHERE desired_version=1 AND desired_state='ENROLLED'"));
        assertEquals(1L, esb.scalar("SELECT count(*) FROM outbox_events WHERE payload->>'causationId'=?", source.id().toString()));
    }

    private static S1Applications.Application launchStudent() throws Exception {
        var env = broker.environment("student");
        env.put("SDU_STUDENT_OUTBOX_ENABLED", "true");
        return apps.launch("student", env);
    }

    private static S1Applications.Application launchCatalog(boolean publisher) throws Exception {
        var env = broker.environment("catalog");
        env.putAll(Map.of("SDU_CATALOG_OUTBOX_ENABLED", Boolean.toString(publisher), "SDU_CATALOG_INBOX_ENABLED", "true",
                "SDU_CATALOG_PREPARATION_WORKER_ENABLED", "true", "SDU_CATALOG_BILLING_BASE_URL", billing.origin().toString(),
                "SDU_CATALOG_ENROLLMENT_BASE_URL", enrollment.origin().toString(),
                "SDU_CATALOG_CLIENT_SECRET_FILE", apps.serviceSecret("catalog").toString()));
        return apps.launch("catalog", env);
    }

    private static S1Applications.Application launchEnrollment() throws Exception {
        return apps.launch("enrollment", enrollmentEnvironment());
    }

    private static Map<String, String> enrollmentEnvironment() {
        var env = broker.environment("enrollment");
        env.putAll(Map.of("SDU_ENROLLMENT_OUTBOX_ENABLED", "true", "SDU_ENROLLMENT_INBOX_ENABLED", "true",
                "SDU_ENROLLMENT_CLOSE_SCHEDULER_ENABLED", "false", "SDU_ENROLLMENT_STUDENT_BASE_URL", student.origin().toString(),
                "SDU_ENROLLMENT_CLIENT_SECRET_FILE", apps.serviceSecret("enrollment").toString(),
                "SPRING_JMX_ENABLED", "true", "MANAGEMENT_ENDPOINTS_JMX_EXPOSURE_INCLUDE", "health"));
        return env;
    }

    private static void restartEnrollment() throws Exception {
        enrollment = launchEnrollment();
        terminate(catalog);
        catalog = launchCatalog(true);
    }

    private static Section openTerm() throws Exception {
        var section = draftSection();
        String academic = apps.foundation().academicAdminToken();
        String finance = apps.foundation().financeAdminToken();
        UUID policy = id(expect(call(billing.origin(), "PUT", TERMS + "/" + section.term() + "/fee-policy", finance,
                "{\"unitPriceVnd\":480000,\"currency\":\"VND\"}", null), 201), "feePolicyId");
        publish(section);
        expect(call(catalog.origin(), "POST", TERMS + "/" + section.term() + "/prepare", academic, "{}", null), 202);
        await("prepared manifest and snapshot reach Enrollment", RECOVERY, () -> {
            var status = expect(call(catalog.origin(), "GET", TERMS + "/" + section.term() + "/registration-status",
                    academic, null, null), 200);
            return "READY".equals(status.path("registrationStatus").asString()) ? status : null;
        });
        var lifecycle = expect(call(catalog.origin(), "POST", TERMS + "/" + section.term() + "/open", academic, "{}", null), 200);
        assertEquals("OPEN", lifecycle.required("status").asString());
        assertEquals(policy, id(lifecycle, "feePolicyId"));
        assertEquals(1L, number("billing", "SELECT count(*) FROM term_fee_policies WHERE fee_policy_id=? AND status='FROZEN'", policy));
        return section;
    }

    private static Section draftSection() throws Exception {
        String academic = apps.foundation().academicAdminToken();
        Instant now = Instant.ofEpochSecond(number("enrollment", "SELECT floor(extract(epoch FROM clock_timestamp()))"));
        UUID term = id(expect(call(catalog.origin(), "POST", TERMS, academic, """
                {"code":"%s","name":"Recovery term","registrationOpenAt":"%s",
                 "registrationCloseAt":"%s","paymentDueAt":"%s"}
                """.formatted(UUID.randomUUID(), now.minusSeconds(30), now.plusSeconds(3600), now.plusSeconds(7200)), null), 201), "termId");
        UUID course = id(expect(call(catalog.origin(), "POST", "/api/v1/admin/courses", academic, """
                {"code":"%s","name":"Recovery course","defaultCredits":3}
                """.formatted(UUID.randomUUID()), null), 201), "courseId");
        UUID section = id(expect(call(catalog.origin(), "POST", SECTIONS, academic, """
                {"termId":"%s","courseId":"%s","sectionCode":"A","capacity":30,"credits":3,
                 "scheduleSlots":[{"dayOfWeek":1,"startTime":"08:00:00","endTime":"10:00:00"}]}
                """.formatted(term, course), null), 201), "sectionId");
        return new Section(term, section);
    }

    private static void publish(Section section) throws Exception {
        expect(call(catalog.origin(), "POST", SECTIONS + "/" + section.section() + "/publish",
                apps.foundation().academicAdminToken(), "{}", null), 200);
    }

    private static JsonNode register(Section section, String token, UUID key) throws Exception {
        return expect(call(enrollment.origin(), "POST", "/api/v1/registrations", token,
                "{\"sectionId\":\"" + section.section() + "\"}", key), 201);
    }

    private static void installConfirmBarrier() throws Exception {
        try (var db = apps.connection("enrollment"); var ddl = db.createStatement()) {
            ddl.execute("""
                    CREATE FUNCTION recovery_hold_publish_confirm() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                      IF NEW.event_type='EnrollmentCreated.v1' AND NEW.status='PUBLISHED' THEN
                        PERFORM pg_advisory_xact_lock(410156);
                      END IF;
                      RETURN NEW;
                    END $$
                    """);
            ddl.execute("""
                    CREATE TRIGGER recovery_hold_publish_confirm BEFORE UPDATE ON outbox_events
                    FOR EACH ROW EXECUTE FUNCTION recovery_hold_publish_confirm()
                    """);
        }
    }

    private static Backlog oldestUnpublished() throws Exception {
        String command = Files.readString(ROOT.resolve("docs/runbooks/outbox-age.sql"));
        try (var db = apps.connection("enrollment"); var statement = db.createStatement(); var rows = statement.executeQuery(command)) {
            assertTrue(rows.next());
            return new Backlog(rows.getLong(1), rows.getDouble(2), rows.getString(3));
        }
    }

    private static String messagingStatus() throws Exception {
        var vm = VirtualMachine.attach(Long.toString(enrollment.process().pid()));
        String address;
        try {
            address = vm.startLocalManagementAgent();
        } finally {
            vm.detach();
        }
        try (var connector = JMXConnectorFactory.connect(new JMXServiceURL(address))) {
            var server = connector.getMBeanServerConnection();
            var health = new ObjectName("org.springframework.boot:type=Endpoint,name=Health");
            Object result = server.invoke(health, "healthForPath", new Object[]{new String[]{"outboxPublisher"}},
                    new String[]{String[].class.getName()});
            if (result instanceof Map<?, ?> value) return String.valueOf(value.get("status"));
            if (result instanceof CompositeData value) return String.valueOf(value.get("status"));
            throw new AssertionError("Unexpected outbox health response: " + result.getClass().getName());
        }
    }

    private static Boolean observedSection(Section section, Event event) throws Exception {
        var snapshot = JSON.readTree(event.payload()).required("data");
        long projections = number("enrollment", """
                SELECT count(*) FROM catalog_projection
                WHERE section_id=? AND term_id=? AND snapshot_version=? AND snapshot_hash=?
                """, section.section(), section.term(), snapshot.required("snapshotVersion").asLong(),
                snapshot.required("snapshotHash").asString());
        long receipts = number("enrollment", "SELECT count(*) FROM inbox_events WHERE event_id=? AND outcome='APPLIED'", event.id());
        return projections == 1 && receipts == 1 ? true : null;
    }

    private static Event event(String owner, UUID aggregate, String type) throws Exception {
        try (var db = apps.connection(owner); var query = db.prepareStatement("""
                SELECT event_id,correlation_id,event_type,routing_key,payload::text,payload_hash,status,attempts
                FROM outbox_events WHERE aggregate_id=? AND event_type=?
                """)) {
            query.setObject(1, aggregate);
            query.setString(2, type);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) return null;
                var found = new Event(rows.getObject(1, UUID.class), rows.getObject(2, UUID.class), rows.getString(3),
                        rows.getString(4), rows.getString(5), rows.getString(6), rows.getString(7), rows.getLong(8));
                assertFalse(rows.next(), "An aggregate event must have one archive record");
                return found;
            }
        }
    }

    private static Event awaitPublished(String owner, UUID aggregate, String type) throws Exception {
        return await("event is marked PUBLISHED in " + owner, RECOVERY, () -> {
            var event = event(owner, aggregate, type);
            return event != null && "PUBLISHED".equals(event.state()) ? event : null;
        });
    }

    private static void assertSameEvent(Event original, Event recovered) {
        assertEquals(original.id(), recovered.id());
        assertEquals(original.payload(), recovered.payload());
        assertEquals(original.hash(), recovered.hash());
        assertEquals(original.route(), recovered.route());
    }

    private static void replay(Event archive) throws Exception {
        assertEquals("PUBLISHED", archive.state());
        var properties = new AMQP.BasicProperties.Builder().messageId(archive.id().toString())
                .correlationId(archive.correlation().toString()).type(archive.type()).contentType("application/json")
                .contentEncoding("UTF-8").deliveryMode(2).build();
        try (var connection = broker.connect(); var channel = connection.createChannel()) {
            broker.replay(channel, archive.route(), properties, canonicalBody(archive));
        }
    }

    private static void acknowledge(Event event, String queue) throws Exception {
        try (var connection = broker.connect(); var channel = connection.createChannel()) {
            GetResponse received = channel.basicGet(queue, false);
            assertDelivery(event, received);
            channel.basicAck(received.getEnvelope().getDeliveryTag(), false);
        }
    }

    private static void assertDelivery(Event event, GetResponse received) throws Exception {
        assertNotNull(received, "RabbitMQ must deliver the archived event");
        assertEquals(event.id().toString(), received.getProps().getMessageId());
        assertEquals(event.correlation().toString(), received.getProps().getCorrelationId());
        assertEquals(event.type(), received.getProps().getType());
        assertEquals("application/json", received.getProps().getContentType());
        assertEquals("UTF-8", received.getProps().getContentEncoding());
        assertEquals(2, received.getProps().getDeliveryMode());
        assertArrayEquals(canonicalBody(event), received.getBody());
    }

    private static byte[] canonicalBody(Event event) throws Exception {
        byte[] canonical = new JsonCanonicalizer(event.payload()).getEncodedUTF8();
        assertEquals(event.hash(), HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical)));
        return canonical;
    }

    private static Object scalar(String owner, String sql, Object... parameters) throws Exception {
        try (var db = apps.connection(owner); var query = db.prepareStatement(sql)) {
            for (int index = 0; index < parameters.length; index++) query.setObject(index + 1, parameters[index]);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                return rows.getObject(1);
            }
        }
    }

    private static long number(String owner, String sql, Object... parameters) throws Exception {
        return ((Number) scalar(owner, sql, parameters)).longValue();
    }

    private static <T> T await(String condition, Duration bound, Callable<T> check) throws Exception {
        long deadline = System.nanoTime() + bound.toNanos();
        do {
            T value = check.call();
            if (value != null) return value;
            Thread.sleep(200);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Timed out waiting for " + condition);
    }

    private static void terminate(S1Applications.Application app) throws Exception {
        app.process().destroyForcibly();
        assertTrue(app.process().waitFor(10, TimeUnit.SECONDS));
    }

    private static HttpResponse<String> call(URI service, String method, String path, String token, String body, UUID key)
            throws Exception {
        var request = HttpRequest.newBuilder(service.resolve(path)).timeout(Duration.ofSeconds(9));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body != null) request.header("Content-Type", "application/json");
        if (key != null) request.header("Idempotency-Key", key.toString());
        return HTTP.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode expect(HttpResponse<String> response, int code) {
        assertEquals(code, response.statusCode(), response.body());
        return JSON.readTree(response.body());
    }

    private static UUID id(JsonNode body, String field) {
        return UUID.fromString(body.required(field).asString());
    }

    record Event(UUID id, UUID correlation, String type, String route, String payload, String hash, String state, long attempts) {}
    record Section(UUID term, UUID section) {}
    record Backlog(long pending, double age, String alert) {}
}
