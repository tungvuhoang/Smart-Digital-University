package vn.sdu.infrastructure;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.await;
import static vn.sdu.infrastructure.BillingReadIT.*;

// Uses the protected fixture of the mandatory real-Moodle checkpoint.
class MoodleRuntimeAcceptance {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root")).normalize();
    private static final JsonMapper JSON = new JsonMapper();
    @TempDir Path directory;

    @Test
    void realEnrollmentCreationsAndCancellationSurviveTheMoodleOutage() throws Exception {
        var moodle = new Runtime();
        try (var core = new BillingInboxFixture(Files.createDirectory(directory.resolve("core")));
             var esb = new IntegrationIngressFixture(Files.createDirectory(directory.resolve("esb")), core.rabbit)) {
            core.start();
            esb.start();
            var commands = MoodleMappingIT.launchCommands(esb, directory, moodle.settings());
            var scenario = prepare(core);
            assertFalse(moodle.enrolled(moodle.course));
            try (var cleanup = moodle.cleanup(moodle.course)) {
                assertEquals("VERIFIED", MoodleMappingIT.put(commands, "STUDENT", scenario.student(), moodle.user, null));
                assertEquals("VERIFIED", MoodleMappingIT.put(commands, "SECTION", scenario.section(), moodle.course, null));
                var duplicate = UUID.randomUUID();
                assertEquals("MAPPING_CONFLICT", MoodleMappingIT.put(commands, "STUDENT", duplicate, moodle.user, null));
                assertEquals(0L, esb.scalar("SELECT count(*) FROM external_mappings WHERE internal_id=?", duplicate));
                assertEquals(moodle.user, esb.scalar("SELECT external_id FROM external_mappings WHERE internal_id=?",
                        scenario.student()));
                System.out.println("AT-82 PASS duplicate Moodle identity rejected; original mapping retained");

                var first = scenario.register();
                awaitTask(esb, first, "ENROL", "SUCCESS");
                assertTrue(moodle.enrolled(moodle.course), "AT-14 Moodle active enrolment");
                assertOneAttempt(esb, first, "ENROL");
                scenario.cancel(first);
                awaitTask(esb, first, "UNENROL", "SUCCESS");
                assertFalse(moodle.enrolled(moodle.course), "AT-15 Moodle confirmed absence");
                assertOneAttempt(esb, first, "UNENROL");
                System.out.println("AT-14/15 PASS core -> RabbitMQ -> ESB -> Moodle: one logical attempt per operation");

                moodle.web("stop");
                final UUID second;
                try {
                    second = scenario.register();
                    assertNotEquals(first, second);
                    scenario.assertActive(second);
                    awaitTask(esb, second, "ENROL", "RETRYING");
                    assertEquals(3L, esb.scalar("SELECT desired_version FROM target_state"));
                    assertEquals("SUCCESS", esb.scalar("""
                            SELECT status FROM integration_tasks WHERE aggregate_id=? AND operation='UNENROL'
                            """, first));
                } finally {
                    moodle.web("start");
                }
                awaitTask(esb, second, "ENROL", "SUCCESS");
                assertTrue(moodle.enrolled(moodle.course));
                scenario.assertActive(second);
                System.out.println("AT-17/114 fault=MOODLE_STOPPED committed=ACTIVE recovered=SUCCESS");

                esb.kill();
                scenario.cancel(second);
                assertTrue(moodle.enrolled(moodle.course), "Remote membership remains while ESB is down");
                esb.launch(moodle.settings());
                awaitTask(esb, second, "UNENROL", "SUCCESS");
                assertFalse(moodle.enrolled(moodle.course));
                System.out.println("S3 fault=ESB_STOPPED committed=CANCELLED recovered=SUCCESS");
            }
        }
    }

    @Test
    void healthyCoreCommitsReachRealMoodleAndAccountingWithinTheS3Budget() throws Exception {
        var moodle = new Runtime();
        try (var core = new BillingInboxFixture(Files.createDirectory(directory.resolve("core")));
             var esb = new IntegrationIngressFixture(Files.createDirectory(directory.resolve("esb")), core.rabbit);
             var accounting = new AccountingSimulatorFixture(directory.resolve("accounting"))) {
            core.startWithCommitTimestamps();
            esb.start(true);
            accounting.startDatabase();
            accounting.launch(0);
            var settings = moodle.settings();
            settings.putAll(AccountingAdapterIT.settings(accounting.endpoint().toString(), accounting.passwordFile()));
            var commands = MoodleMappingIT.launchCommands(esb, directory, settings);
            var scenario = prepare(core);
            assertFalse(moodle.enrolled(moodle.course));
            try (var cleanup = moodle.cleanup(moodle.course)) {
                assertEquals("VERIFIED", MoodleMappingIT.put(commands, "STUDENT", scenario.student(), moodle.user, null));
                assertEquals("VERIFIED", MoodleMappingIT.put(commands, "SECTION", scenario.section(), moodle.course, null));
                var latencies = new ArrayList<Long>();
                for (int i = 0; i < 5; i++) {
                    UUID registration = scenario.register();
                    long enrolled = latency(esb, registration, "ENROL", registrationCommit(core, registration));
                    latencies.add(enrolled);
                    if (enrolled >= 0) assertTrue(moodle.enrolled(moodle.course));
                    scenario.cancel(registration);
                    long unenrolled = latency(esb, registration, "UNENROL", registrationCommit(core, registration));
                    latencies.add(unenrolled);
                    if (unenrolled >= 0) assertFalse(moodle.enrolled(moodle.course));
                }
                String finance = core.apps.foundation().financeAdminToken();
                for (int i = 0; i < 10; i++) {
                    UUID invoice = UUID.randomUUID();
                    try (var db = core.apps.connection("billing")) {
                        BillingPaymentSchemaIT.issue(db, invoice, UUID.randomUUID(), scenario.student());
                    }
                    var response = BillingPaymentIT.pay(scenario.billing(), invoice, finance, UUID.randomUUID().toString(), "{}");
                    assertEquals(201, response.statusCode());
                    UUID payment = id(JSON.readTree(response.body()), "paymentId");
                    Object committed = core.apps.scalar("billing",
                            "SELECT pg_xact_commit_timestamp(xmin) FROM payments WHERE payment_id=?::uuid", payment.toString());
                    long posted = latency(esb, invoice, "SUBMIT_PAYMENT", committed);
                    latencies.add(posted);
                    if (posted < 0) continue;
                    try (var db = accounting.connect("legacy_accounting_runtime");
                         var query = db.prepareStatement("SELECT invoice_id FROM ledger_records WHERE payment_id=?")) {
                        query.setObject(1, payment);
                        try (var rows = query.executeQuery()) {
                            assertTrue(rows.next());
                            assertEquals(invoice, rows.getObject(1, UUID.class));
                            assertFalse(rows.next());
                        }
                    }
                }
                long withinBudget = latencies.stream().filter(ms -> ms >= 0 && ms < 60_000).count();
                System.out.printf(Locale.ROOT,
                        "AT-113 healthy eligible=%d within60s=%d faultsInjected=0 commitToSuccessMs=%s%n",
                        latencies.size(), withinBudget, latencies);
                assertEquals(20, latencies.size());
                assertTrue(withinBudget * 100 >= latencies.size() * 95, "AT-113 healthy success within 60s");
            }
        }
    }

    private static Object registrationCommit(BillingInboxFixture core, UUID registration) throws Exception {
        return core.apps.scalar("enrollment",
                "SELECT pg_xact_commit_timestamp(xmin) FROM registrations WHERE registration_id=?::uuid", registration.toString());
    }

    private static long latency(IntegrationIngressFixture esb, UUID aggregate, String operation, Object commit)
            throws Exception {
        Instant coreCommit = assertInstanceOf(java.sql.Timestamp.class, commit).toInstant();
        Instant deadline = coreCommit.plusSeconds(60);
        do {
            var integrationCommit = esb.scalar("""
                    SELECT pg_xact_commit_timestamp(xmin) FROM integration_tasks
                    WHERE aggregate_id=? AND operation=? AND status='SUCCESS'
                    """, aggregate, operation);
            if (integrationCommit instanceof java.sql.Timestamp completed) {
                long ms = Duration.between(coreCommit, completed.toInstant()).toMillis();
                assertTrue(ms >= 0, "SUCCESS must follow core commit");
                System.out.printf("AT-113 operation=%s commitToSuccessMs=%d%n", operation, ms);
                return ms;
            }
            Thread.sleep(100);
        } while (Instant.now().isBefore(deadline));
        System.out.printf("AT-113 operation=%s did not reach SUCCESS within observation window%n", operation);
        return -1;
    }

    @Test
    void staleEventsAndCapabilityLossCannotChangeTheRealMoodleState() throws Exception {
        var moodle = new Runtime();
        try (var esb = new IntegrationIngressFixture(directory)) {
            esb.start();
            var commands = MoodleMappingIT.launchCommands(esb, directory, moodle.settings());
            var student = UUID.randomUUID();
            var sectionA = UUID.randomUUID();
            var sectionB = UUID.randomUUID();
            var first = UUID.randomUUID();
            var second = UUID.randomUUID();
            var previous = UUID.randomUUID();
            assertFalse(moodle.enrolled(moodle.course));
            assertFalse(moodle.enrolled(moodle.secondCourse));
            try (var cleanup = moodle.cleanup(moodle.course, moodle.secondCourse)) {
                assertEquals("MOODLE_USER_INVALID", MoodleMappingIT.put(commands, "STUDENT", student, 9_000_000L, null));
                assertEquals("MOODLE_COURSE_INVALID", MoodleMappingIT.put(commands, "SECTION", sectionA, 9_000_000L, null));
                assertEquals("VERIFIED", MoodleMappingIT.put(commands, "STUDENT", student, moodle.user, null));
                assertEquals("VERIFIED", MoodleMappingIT.put(commands, "SECTION", sectionA, moodle.course, null));
                assertEquals("VERIFIED", MoodleMappingIT.put(commands, "SECTION", sectionB, moodle.secondCourse, null));
                var cancel = enrollmentEvent(true, first, student, sectionA, 2);
                var create = enrollmentEvent(false, first, student, sectionA, 1);
                esb.publish(IntegrationIngressFixture.CANCELLED, cancel);
                MoodleAdapterIT.awaitStatus(esb, cancel, "SUCCESS");
                esb.publish(IntegrationIngressFixture.CREATED, create);
                esb.awaitReceipt(create, "IGNORED_STALE");
                assertFalse(moodle.enrolled(moodle.course));
                assertEquals(0L, esb.scalar("SELECT count(*) FROM external_mappings WHERE first_remote_attempt_at IS NOT NULL"));
                assertEquals(2L, esb.scalar("SELECT desired_version FROM target_state WHERE resource_key=?",
                        student + ":" + sectionA));

                var latest = enrollmentEvent(false, second, student, sectionB, 3);
                esb.publish(IntegrationIngressFixture.CREATED, latest);
                MoodleAdapterIT.awaitStatus(esb, latest, "SUCCESS");
                var lateCancel = enrollmentEvent(true, previous, student, sectionB, 2);
                esb.publish(IntegrationIngressFixture.CANCELLED, lateCancel);
                esb.awaitReceipt(lateCancel, "IGNORED_STALE");
                assertTrue(moodle.enrolled(moodle.secondCourse));
                assertEquals(3L, esb.scalar("SELECT desired_version FROM target_state WHERE resource_key=?",
                        student + ":" + sectionB));
                System.out.println("AT-16/83 PASS reordered events preserve actual Moodle state");

                esb.kill();
                var limited = moodle.settings();
                limited.put("MOODLE_WS_TOKEN", moodle.limited);
                esb.launch(limited);
                assertFalse(moodle.seesCourse(moodle.user, moodle.secondCourse, moodle.limited));
                var currentCancel = enrollmentEvent(true, second, student, sectionB, 4);
                esb.publish(IntegrationIngressFixture.CANCELLED, currentCancel);
                MoodleAdapterIT.awaitStatus(esb, currentCancel, "RETRYING");
                assertEquals("READ_BACK_UNVERIFIED", esb.scalar("""
                        SELECT last_error_code FROM integration_tasks WHERE desired_version=4
                        """));
                assertTrue(moodle.enrolled(moodle.secondCourse));
                System.out.println("AT-135 PASS real limited token omitted enrolment; worker did not report UNENROLLED");
            }
        }
    }

    @Test
    void lostMutationResponseKeepsTheMappingFrozenAndRetryReadsActualMoodleFirst() throws Exception {
        var moodle = new Runtime();
        try (var esb = new IntegrationIngressFixture(directory); var proxy = new MoodleProxy(moodle.base)) {
            esb.start();
            var config = moodle.settings();
            config.put("MOODLE_BASE_URL", proxy.origin());
            config.put("MOODLE_RESPONSE_TIMEOUT_MS", "2000");
            var commands = MoodleMappingIT.launchCommands(esb, directory, config);
            var student = UUID.randomUUID();
            var section = UUID.randomUUID();
            assertFalse(moodle.enrolled(moodle.secondCourse));
            try (var cleanup = moodle.cleanup(moodle.secondCourse)) {
                assertEquals("VERIFIED", MoodleMappingIT.put(commands, "STUDENT", student, moodle.user, null));
                assertEquals("VERIFIED", MoodleMappingIT.put(commands, "SECTION", section, moodle.secondCourse, null));
                var event = enrollmentEvent(false, UUID.randomUUID(), student, section, 1);
                esb.publish(IntegrationIngressFixture.CREATED, event);
                assertTrue(proxy.mutationAccepted.await(15, TimeUnit.SECONDS));
                MoodleAdapterIT.awaitStatus(esb, event, "RETRYING");
                assertEquals("MOODLE_TIMEOUT", esb.scalar("SELECT last_error_code FROM integration_tasks"));
                assertTrue(moodle.enrolled(moodle.secondCourse));
                assertEquals("IMMUTABLE_RESOURCE",
                        MoodleMappingIT.put(commands, "SECTION", section, moodle.course, 1L));
                MoodleAdapterIT.awaitStatus(esb, event, "SUCCESS");
                assertEquals(1, proxy.mutations.get());
                assertEquals(2L, esb.scalar("SELECT total_attempts FROM integration_tasks"));
                assertTrue(moodle.enrolled(moodle.secondCourse));
                System.out.println("AT-26/134 PASS real Moodle applied the first mutation; lost reply, immutable mapping, one mutation across two turns");
            }
        }
    }

    @Test
    void recoversAWorkerCrashAfterMoodleAppliedTheMutation() throws Exception {
        var moodle = new Runtime();
        try (var esb = new IntegrationIngressFixture(directory); var proxy = new MoodleProxy(moodle.base)) {
            esb.start();
            var config = moodle.settings();
            config.put("MOODLE_BASE_URL", proxy.origin());
            var commands = MoodleMappingIT.launchCommands(esb, directory, config);
            var student = UUID.randomUUID();
            var section = UUID.randomUUID();
            assertFalse(moodle.enrolled(moodle.secondCourse));
            try (var cleanup = moodle.cleanup(moodle.secondCourse)) {
                assertEquals("VERIFIED", MoodleMappingIT.put(commands, "STUDENT", student, moodle.user, null));
                assertEquals("VERIFIED", MoodleMappingIT.put(commands, "SECTION", section, moodle.secondCourse, null));
                var event = enrollmentEvent(false, UUID.randomUUID(), student, section, 1);
                esb.publish(IntegrationIngressFixture.CREATED, event);
                assertTrue(proxy.mutationAccepted.await(15, TimeUnit.SECONDS));
                esb.kill();
                assertEquals("PROCESSING", esb.scalar("SELECT status FROM integration_tasks"));
                assertEquals(1L, esb.scalar("SELECT total_attempts FROM integration_tasks"));
                assertTrue(moodle.enrolled(moodle.secondCourse));
                esb.launch(config);
                long deadline = System.nanoTime() + Duration.ofSeconds(75).toNanos();
                while (!"SUCCESS".equals(esb.scalar("SELECT status FROM integration_tasks"))
                        && System.nanoTime() < deadline) {
                    Thread.sleep(250);
                }
                assertEquals("SUCCESS", esb.scalar("SELECT status FROM integration_tasks"));
                assertEquals(1, proxy.mutations.get());
                assertEquals(2L, esb.scalar("SELECT total_attempts FROM integration_tasks"));
                assertEquals(1L, esb.scalar("""
                        SELECT count(*) FROM integration_audit WHERE action='INTEGRATION_LEASE_RECOVERED'
                        """));
                System.out.println("AT-85 PASS killed the worker after actual Moodle mutation; lease reclaim reads before any mutation");
            }
        }
    }

    private static ObjectNode enrollmentEvent(boolean cancel, UUID registration, UUID student, UUID section, long version) {
        var event = IntegrationIngressFixture.event(cancel ? "enrollment-cancelled" : "enrollment-created");
        ((ObjectNode) event.required("data")).put("registrationId", registration.toString())
                .put("studentId", student.toString()).put("sectionId", section.toString())
                .put("enrollmentPairVersion", version);
        return event.put("eventId", UUID.randomUUID().toString()).put("aggregateId", registration.toString());
    }

    private static Scenario prepare(BillingInboxFixture fixture) throws Exception {
        var apps = fixture.apps;
        var student = apps.launch("student", Map.of());
        var enrollmentEnv = fixture.rabbit.environment("enrollment");
        enrollmentEnv.putAll(Map.of("SDU_ENROLLMENT_OUTBOX_ENABLED", "true", "SDU_ENROLLMENT_INBOX_ENABLED", "true",
                "SDU_ENROLLMENT_CLOSE_SCHEDULER_ENABLED", "false", "SDU_ENROLLMENT_STUDENT_BASE_URL", student.origin().toString(),
                "SDU_ENROLLMENT_CLIENT_SECRET_FILE", apps.serviceSecret("enrollment").toString()));
        var enrollment = apps.launch("enrollment", enrollmentEnv);
        var billing = fixture.launch(enrollment.origin().toString(), Map.of(
                "SDU_BILLING_STUDENT_BASE_URL", student.origin().toString(), "SDU_BILLING_OUTBOX_ENABLED", "true"));
        var catalogEnv = fixture.rabbit.environment("catalog");
        catalogEnv.putAll(Map.of("SDU_CATALOG_OUTBOX_ENABLED", "true", "SDU_CATALOG_INBOX_ENABLED", "true",
                "SDU_CATALOG_PREPARATION_WORKER_ENABLED", "true", "SDU_CATALOG_ENROLLMENT_BASE_URL", enrollment.origin().toString(),
                "SDU_CATALOG_BILLING_BASE_URL", billing.origin().toString(), "SDU_CATALOG_CLIENT_SECRET_FILE",
                apps.serviceSecret("catalog").toString()));
        var catalog = apps.launch("catalog", catalogEnv);
        String academic = apps.foundation().academicAdminToken();
        String owner = apps.foundation().studentToken();
        UUID studentId = id(expect(get(student.origin(), "/api/v1/me", owner), 200), "studentId");
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String termPath = "/api/v1/admin/terms";
        UUID term = id(expect(call(catalog.origin(), "POST", termPath, academic, """
                {"code":"%s","name":"Moodle S3 acceptance","registrationOpenAt":"%s",
                "registrationCloseAt":"%s","paymentDueAt":"%s"}
                """.formatted(UUID.randomUUID(), now.minusSeconds(30), now.plusSeconds(3600), now.plusSeconds(7200)), null), 201), "termId");
        UUID course = id(expect(call(catalog.origin(), "POST", "/api/v1/admin/courses", academic, """
                {"code":"%s","name":"Moodle S3 acceptance","defaultCredits":3}
                """.formatted(UUID.randomUUID()), null), 201), "courseId");
        String sections = "/api/v1/admin/sections";
        UUID section = id(expect(call(catalog.origin(), "POST", sections, academic, """
                {"termId":"%s","courseId":"%s","sectionCode":"A","capacity":30,"credits":3,
                "scheduleSlots":[{"dayOfWeek":1,"startTime":"08:00:00","endTime":"10:00:00"}]}
                """.formatted(term, course), null), 201), "sectionId");
        expect(call(catalog.origin(), "POST", sections + "/" + section + "/publish", academic, "{}", null), 200);
        expect(call(catalog.origin(), "POST", termPath + "/" + term + "/prepare", academic, "{}", null), 202);
        await("actual Enrollment term READY", () -> "READY".equals(expect(get(catalog.origin(),
                termPath + "/" + term + "/registration-status", academic), 200).path("registrationStatus").asString()));
        expect(call(catalog.origin(), "POST", termPath + "/" + term + "/open", academic, "{}", null), 200);
        return new Scenario(enrollment.origin(), billing.origin(), owner, studentId, section);
    }

    private static UUID id(JsonNode node, String field) {
        return UUID.fromString(node.required(field).asString());
    }

    private static void awaitTask(IntegrationIngressFixture esb, UUID registration, String operation, String state)
            throws Exception {
        await("real Moodle " + operation + " " + state, () -> state.equals(esb.scalar("""
                SELECT status FROM integration_tasks WHERE aggregate_id=? AND operation=?
                """, registration, operation)));
    }

    private static void assertOneAttempt(IntegrationIngressFixture esb, UUID registration, String operation)
            throws Exception {
        assertEquals(1L, esb.scalar("""
                SELECT total_attempts FROM integration_tasks WHERE aggregate_id=? AND operation=?
                """, registration, operation));
    }

    private record Scenario(URI origin, URI billing, String owner, UUID student, UUID section) {
        UUID register() throws Exception {
            return id(expect(call(origin, "POST", "/api/v1/registrations", owner,
                    JSON.createObjectNode().put("sectionId", section.toString()).toString(), UUID.randomUUID()),
                    201), "registrationId");
        }

        void cancel(UUID registration) throws Exception {
            expect(call(origin, "DELETE", "/api/v1/registrations/" + registration, owner, null, null), 204);
        }

        void assertActive(UUID registration) throws Exception {
            var listed = expect(get(origin, "/api/v1/registrations/me", owner), 200).required("items");
            for (var item : listed) {
                if (id(item, "registrationId").equals(registration)) {
                    assertEquals("ACTIVE", item.required("status").asString());
                    return;
                }
            }
            fail("Committed registration is absent from the authoritative owner listing");
        }
    }

    static final class MoodleProxy implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        final AtomicInteger mutations = new AtomicInteger();
        final CountDownLatch mutationAccepted = new CountDownLatch(1);

        MoodleProxy(URI upstream) throws Exception {
            this(upstream, null, null);
        }

        MoodleProxy(URI upstream, CountDownLatch beforeFirstEnrol, CountDownLatch forward) throws Exception {
            var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(executor);
            server.createContext("/webservice/rest/server.php", request -> {
                try (request) {
                    var form = request.getRequestBody().readAllBytes();
                    boolean enrol = new String(form, StandardCharsets.UTF_8).contains("wsfunction=enrol_manual_enrol_users&");
                    boolean firstEnrol = enrol && mutations.incrementAndGet() == 1;
                    if (firstEnrol && beforeFirstEnrol != null) {
                        beforeFirstEnrol.countDown();
                        if (!forward.await(16, TimeUnit.SECONDS)) throw new IOException("Moodle mutation barrier timed out");
                    }
                    var response = http.send(HttpRequest.newBuilder(upstream.resolve("/webservice/rest/server.php"))
                            .timeout(Duration.ofSeconds(10))
                            .header("Content-Type", request.getRequestHeaders().getFirst("Content-Type"))
                            .POST(HttpRequest.BodyPublishers.ofByteArray(form)).build(), HttpResponse.BodyHandlers.ofByteArray());
                    if (firstEnrol && response.statusCode() == 200
                            && JSON.readTree(response.body()).isNull()) {
                        mutationAccepted.countDown();
                        if (beforeFirstEnrol == null) {
                            Thread.sleep(Duration.ofSeconds(4));
                            return;
                        }
                    }
                    request.getResponseHeaders().set("Content-Type", "application/json");
                    request.sendResponseHeaders(response.statusCode(), response.body().length);
                    request.getResponseBody().write(response.body());
                } catch (InterruptedException interruption) {
                    Thread.currentThread().interrupt();
                }
            });
            server.start();
        }

        String origin() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        @Override
        public void close() {
            server.stop(0);
            executor.shutdownNow();
        }
    }

    static final class Runtime {
        private final MoodleTestTarget target = MoodleTestTarget.configured();
        private final URI base = target.origin();
        private final String token;
        private final String limited;
        private final long role;
        private final long user;
        private final long witness;
        private final long course;
        private final long secondCourse;
        private HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

        Runtime() throws Exception {
            var local = target.runtimeDirectory(ROOT);
            token = Files.readString(local.resolve("token")).strip();
            limited = Files.readString(local.resolve("limited-token")).strip();
            var fixture = JSON.readTree(local.resolve("fixture.json").toFile());
            assertEquals("4.5.16 (Build: 20261112)", fixture.required("release").asString());
            role = fixture.required("studentRole").asLong();
            user = fixture.required("unenrolled").asLong();
            witness = fixture.required("enrolled").asLong();
            course = fixture.required("courses").required(0).asLong();
            secondCourse = fixture.required("courses").required(1).asLong();
        }

        Map<String, String> settings() {
            return new HashMap<>(Map.of("MOODLE_BASE_URL", base.toString(), "MOODLE_WS_TOKEN", token,
                    "MOODLE_STUDENT_ROLE_ID", Long.toString(role), "MOODLE_COURSE_READBACK_WITNESS_ID",
                    Long.toString(witness), "SDU_INTEGRATION_WORKER_ENABLED", "true"));
        }

        long fixtureUser() { return user; }
        long fixtureCourse() { return course; }
        URI origin() { return base; }

        Map<String, String> restrictedSettings() {
            var settings = settings();
            settings.put("MOODLE_WS_TOKEN", limited);
            return settings;
        }

        void enrollFixtureUser() throws Exception {
            if (enrolled(course)) return;
            assertTrue(rest("enrol_manual_enrol_users", token,
                    Map.of("enrolments[0][userid]", user, "enrolments[0][courseid]", course,
                            "enrolments[0][roleid]", role)).isNull());
            assertTrue(enrolled(course));
        }

        boolean enrolled(long courseId) throws Exception {
            assertTrue(seesCourse(witness, courseId, token), "known enrolment is visible");
            return seesCourse(user, courseId, token);
        }

        boolean seesCourse(long userId, long courseId, String credential) throws Exception {
            // Read-back may follow a long wait for the worker. Don't carry an idle
            // fixture socket across the Apache keep-alive boundary.
            try (var readback = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
                var courses = rest(readback, "core_enrol_get_users_courses", credential,
                        Map.of("userid", userId, "returnusercount", 0));
                assertTrue(courses.isArray());
                for (var course : courses) {
                    if (course.required("id").asLong() == courseId) return true;
                }
                return false;
            }
        }

        void restore(long courseId) throws Exception {
            if (enrolled(courseId)) {
                assertTrue(rest("enrol_manual_unenrol_users", token,
                        Map.of("enrolments[0][userid]", user, "enrolments[0][courseid]", courseId)).isNull());
                assertFalse(enrolled(courseId));
            }
        }

        AutoCloseable cleanup(long... courses) {
            return () -> {
                for (long course : courses) restore(course);
            };
        }

        JsonNode rest(String function, String credential, Map<String, ?> fields) throws Exception {
            return rest(http, function, credential, fields);
        }

        private JsonNode rest(HttpClient client, String function, String credential, Map<String, ?> fields) throws Exception {
            var form = new LinkedHashMap<String, Object>();
            form.put("wstoken", credential);
            form.put("wsfunction", function);
            form.put("moodlewsrestformat", "json");
            form.putAll(fields);
            var body = form.entrySet().stream().map(field -> URLEncoder.encode(field.getKey(), StandardCharsets.UTF_8)
                    + "=" + URLEncoder.encode(field.getValue().toString(), StandardCharsets.UTF_8))
                    .collect(Collectors.joining("&"));
            var response = client.send(HttpRequest.newBuilder(base.resolve("/webservice/rest/server.php"))
                    .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, response.statusCode());
            return JSON.readTree(response.body());
        }

        void web(String action) throws Exception {
            var command = new ArrayList<>(target.compose(ROOT));
            command.add(action);
            command.add("web");
            var process = new ProcessBuilder(command)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "Moodle Docker command deadline");
            assertEquals(0, process.exitValue(), "Moodle Docker web " + action);
            if (action.equals("start")) {
                http.close();
                http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
                await("Moodle REST readiness after restart", () -> {
                    try {
                        return seesCourse(witness, course, token);
                    } catch (IOException notReady) {
                        return false;
                    }
                });
            }
        }
    }
}
