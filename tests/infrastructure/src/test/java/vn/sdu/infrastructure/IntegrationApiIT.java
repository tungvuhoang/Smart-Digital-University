package vn.sdu.infrastructure;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static vn.sdu.infrastructure.BillingGatewayIT.expect;
import static vn.sdu.infrastructure.BillingGatewayIT.expectJson;

class IntegrationApiIT {
    private static final JsonMapper JSON = new JsonMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    @TempDir(cleanup = CleanupMode.ON_SUCCESS) Path directory;

    @Test
    void validatesCommandsBeforeEffectsAndSecuresStatusAndManagement() throws Exception {
        try (var stack = new Stack(directory)) {
            String admin = stack.apps.foundation().systemAdminToken();
            String student = stack.apps.foundation().studentToken();
            String finance = stack.apps.foundation().financeAdminToken();
            String task = "/api/v1/integrations/tasks/" + UUID.randomUUID();
            String registration = "/api/v1/registrations/" + UUID.randomUUID() + "/sync-status";
            String invoice = "/api/v1/invoices/" + UUID.randomUUID() + "/sync-status";
            expect(stack.request("GET", task, null, null, Map.of()), 401, "UNAUTHENTICATED");
            expect(stack.request("GET", task, student, null, Map.of()), 403, "FORBIDDEN");
            expect(stack.request("GET", task, finance, null, Map.of()), 403, "FORBIDDEN");
            expect(stack.request("GET", registration, student, null, Map.of()), 404, "RESOURCE_NOT_FOUND");
            expect(stack.request("GET", registration, finance, null, Map.of()), 403, "FORBIDDEN");
            expect(stack.request("GET", invoice, finance, null, Map.of()), 404, "RESOURCE_NOT_FOUND");
            expect(stack.request("GET", task, stack.apps.foundation().serviceToken(), null, Map.of()), 401, "INVALID_TOKEN");

            var commands = Map.of("Idempotency-Key", "A".repeat(128));
            for (String invalid : new String[] {"", "a\0b", "\uD83D\uDE80".repeat(1001)}) {
                expect(stack.request("POST", task + "/replay", admin, reason(invalid), commands), 400, "INVALID_REQUEST");
                expect(stack.request("POST", "/api/v1/integrations/reconcile", admin,
                        reconcile(UUID.randomUUID(), invalid), Map.of()), 400, "INVALID_REQUEST");
            }
            expect(stack.request("POST", task + "/replay", admin, reason("a"),
                    Map.of("Idempotency-Key", "A".repeat(129))), 400, "INVALID_REQUEST");
            expect(stack.request("POST", task + "/replay", admin, reason(" \u2003 "),
                    commands), 404, "RESOURCE_NOT_FOUND");
            expect(stack.request("POST", "/api/v1/integrations/reconcile", admin,
                    reconcile(UUID.randomUUID(), "\u2003"), Map.of()), 404, "RESOURCE_NOT_FOUND");
            expect(stack.request("PUT", "/api/v1/integrations/mappings/STUDENT/" + UUID.randomUUID(),
                    admin, "{\"externalId\":7,\"reason\":\"\\u2003\"}", Map.of()), 400, "INVALID_REQUEST");
            assertEquals(0L, stack.esb.scalar("SELECT count(*) FROM idempotency_requests"));
            assertEquals(0L, stack.esb.scalar("SELECT count(*) FROM target_state"));
            verifyInvoiceStatusAndReconcile(stack, student, finance, admin, directory);
        }
    }

    private static void verifyInvoiceStatusAndReconcile(Stack stack, String student, String finance, String admin,
                                                        Path directory)
            throws Exception {
        String owner = expectJson(request(stack.student, "GET", "/api/v1/me", student, null, Map.of()), 200)
                .required("studentId").asString();
        UUID invoice = UUID.randomUUID();
        try (var db = stack.apps.connection("billing")) {
            BillingPaymentSchemaIT.issue(db, invoice, UUID.randomUUID(), UUID.fromString(owner));
        }
        String other = stack.apps.foundation().studentToken("sdu-test-student-002");
        String path = "/api/v1/invoices/" + invoice + "/sync-status";
        var unpaid = expectJson(stack.request("GET", path, student, null, Map.of()), 200);
        assertEquals("NOT_APPLICABLE", unpaid.required("syncStatus").asString());
        assertTrue(unpaid.required("resourceKey").isNull());
        assertEquals(stack.timestamp("billing", "invoices", "invoice_id", invoice, "updated_at"),
                unpaid.required("updatedAt").asString());
        expect(stack.request("GET", path, other, null, Map.of("X-Student-Id", owner)), 404, "RESOURCE_NOT_FOUND");

        var paid = expectJson(request(stack.billing, "POST", "/api/v1/invoices/" + invoice + "/simulate-payment",
                finance, "{}", Map.of("Idempotency-Key", UUID.randomUUID().toString())), 201);
        UUID payment = UUID.fromString(paid.required("paymentId").asString());
        var pending = expectJson(stack.request("GET", path, finance, null, Map.of()), 200);
        assertEquals("PENDING", pending.required("syncStatus").asString());
        assertEquals(payment.toString(), pending.required("resourceKey").asString());
        assertEquals(paid.required("paidAt"), pending.required("updatedAt"));
        expect(stack.request("GET", path, other, null, Map.of()), 404, "RESOURCE_NOT_FOUND");
        assertEquals(0L, stack.esb.scalar("SELECT count(*) FROM integration_tasks"));

        var event = stack.event("billing", invoice, "PaymentRecorded.v1");
        stack.esb.publish(IntegrationIngressFixture.PAYMENT, event);
        stack.esb.awaitReceipt(event, "APPLIED");
        var ingested = expectJson(stack.request("GET", path, student, null, Map.of()), 200);
        var storedAt = (java.sql.Timestamp) stack.esb.scalar(
                "SELECT updated_at FROM target_state WHERE resource_key=?", payment.toString());
        assertEquals(storedAt.toInstant().toString(), ingested.required("updatedAt").asString());

        stack.esb.execute("REVOKE INSERT ON integration_audit FROM integration_runtime");
        try {
            expect(stack.request("POST", "/api/v1/integrations/reconcile", admin,
                    reconcile(payment, "Audit rollback"), Map.of()), 503, "DEPENDENCY_UNAVAILABLE");
            assertEquals(null, stack.esb.scalar("SELECT next_reconcile_at FROM target_state WHERE resource_key=?",
                    payment.toString()));
        } finally {
            stack.esb.execute("GRANT INSERT ON integration_audit TO integration_runtime");
        }
        for (int size : new int[] {999, 1000}) {
            String explanation = " \u2003" + "\uD83D\uDE80".repeat(size - 3) + "\n";
            var scheduled = expectJson(stack.request("POST", "/api/v1/integrations/reconcile", admin,
                    reconcile(payment, explanation), Map.of()), 202);
            assertTrue(scheduled.required("accepted").asBoolean());
            assertEquals(1L, stack.esb.scalar("""
                    SELECT count(*) FROM integration_audit WHERE action='INTEGRATION_RECONCILE_SCHEDULED'
                        AND outcome='SUCCESS' AND reason=?
                    """, explanation));
        }
        assertEquals(storedAt, stack.esb.scalar("SELECT updated_at FROM target_state WHERE resource_key=?",
                payment.toString()));
        assertEquals(1L, stack.esb.scalar("SELECT count(*) FROM outbox_events"));
        var invalid = IntegrationIngressFixture.event("payment-recorded");
        ((ObjectNode) invalid.required("data")).remove("paidAt");
        stack.esb.publish(IntegrationIngressFixture.PAYMENT, invalid);
        stack.esb.awaitDead(invalid, "INVALID_EVENT_SCHEMA");
        var dead = expectJson(stack.request("GET", "/api/v1/integrations/dead-messages",
                admin, null, Map.of()), 200).at("/items/0");
        assertEquals(java.util.Set.of("deadMessageId", "eventId", "sourceQueue", "routingKey", "errorCode",
                "status", "receivedAt"), java.util.Set.copyOf(dead.propertyNames()));

        // Revoke a narrowly scoped fixture privilege to distinguish dependency failure from absence.
        try (var db = stack.apps.connection("billing"); var sql = db.createStatement()) {
            sql.execute("REVOKE SELECT ON payments FROM billing_runtime");
            try {
                expect(stack.request("GET", path, finance, null, Map.of()), 503, "DEPENDENCY_UNAVAILABLE");
            } finally {
                sql.execute("GRANT SELECT ON payments TO billing_runtime");
            }
        }
        verifyAccountingReplay(stack, admin, path, invoice, payment, directory);
    }

    private static void verifyAccountingReplay(Stack stack, String admin, String sync, UUID invoice, UUID payment,
                                                Path directory) throws Exception {
        try (var accounting = new AccountingSimulatorFixture(directory.resolve("accounting"))) {
            accounting.startDatabase();
            accounting.launch(0);
            var wrong = Files.writeString(directory.resolve("incorrect-accounting-password"), UUID.randomUUID().toString());
            stack.esb.kill();
            stack.launchIntegration(AccountingAdapterIT.settings(accounting.endpoint().toString(), wrong));
            AccountingAdapterIT.waitForStatus(stack.esb, payment, "FAILED_NONRETRYABLE", "ACCOUNTING_UNAUTHORIZED");
            var task = stack.esb.scalar("SELECT task_id FROM integration_tasks WHERE resource_key=?", payment.toString());
            String replay = "/api/v1/integrations/tasks/" + task + "/replay";
            var header = Map.of("Idempotency-Key", UUID.randomUUID().toString());
            String body = reason("Corrected Accounting credential");
            expect(stack.request("POST", replay, admin, body, header), 409, "INTEGRATION_NOT_REPLAYABLE");
            stack.esb.kill();
            stack.launchIntegration(AccountingAdapterIT.settings(accounting.endpoint().toString(), accounting.passwordFile()));
            var original = request(stack.esb.origin(), "POST", replay, admin, body, header,
                    HttpResponse.BodyHandlers.ofInputStream());
            try (var unread = original.body()) {
                assertEquals(202, original.statusCode());
            }
            var committed = stack.esb.scalar("""
                    SELECT response_body::text FROM idempotency_requests
                    WHERE idempotency_key=? AND resource_id=? AND response_status=202
                    """, header.get("Idempotency-Key"), task);
            AccountingAdapterIT.waitForStatus(stack.esb, payment, "SUCCESS", null);
            var accepted = stack.request("POST", replay, admin, body, header);
            var replayed = expectJson(accepted, 202);
            assertEquals(task.toString(), replayed.required("taskId").asString());
            assertEquals(JSON.readTree(committed.toString()), replayed);
            assertEquals(accepted.body(), stack.request("POST", replay, admin, body, header).body());
            assertEquals("SUCCESS", expectJson(stack.request("GET", sync, admin, null, Map.of()),
                    200).required("syncStatus").asString());
            assertEquals("PAID", stack.apps.scalar("billing", "SELECT status FROM invoices WHERE invoice_id=?",
                    invoice.toString()));
            try (var db = accounting.connect("legacy_accounting_runtime"); var sql = db.createStatement();
                 var rows = sql.executeQuery("SELECT payment_id,invoice_id FROM ledger_records")) {
                assertTrue(rows.next());
                assertEquals(payment, rows.getObject(1, UUID.class));
                assertEquals(invoice, rows.getObject(2, UUID.class));
                assertTrue(!rows.next());
            }
        }
    }

    @Test
    void rendersAuthoritativeRegistrationLifecycleAndFencesReplay() throws Exception {
        var failMoodle = new AtomicBoolean();
        var enrolled = new AtomicBoolean(true);
        try (var remote = new MoodleAdapterIT.MoodleEndpoint((function, fields) -> {
            if (failMoodle.get()) return "{\"exception\":\"moodle_exception\",\"errorcode\":\"invalidtoken\"}";
            return switch (function) {
                case "core_user_get_users_by_field" -> "[{\"id\":" + fields.get("values[0]")
                        + ",\"confirmed\":1,\"suspended\":false}]";
                case "core_course_get_courses_by_field" -> MoodleAdapterIT.course();
                case "core_enrol_get_users_courses" -> fields.get("userid").equals("5") || enrolled.get()
                        ? "[{\"id\":2}]" : "[]";
                case "enrol_manual_enrol_users" -> { enrolled.set(true); yield "null"; }
                case "enrol_manual_unenrol_users" -> { enrolled.set(false); yield "null"; }
                default -> throw new AssertionError(function);
            };
        }); var stack = new Stack(directory, remote.settings())) {
            String admin = stack.apps.foundation().systemAdminToken();
            String student = stack.apps.foundation().studentToken();
            String other = stack.apps.foundation().studentToken("sdu-test-student-002");
            String owner = expectJson(request(stack.student, "GET", "/api/v1/me", student, null, Map.of()), 200)
                    .required("studentId").asString();
            UUID section;
            try (var db = stack.apps.connection("enrollment")) {
                section = StudentApiIT.RegistrationEndpointIT.seedOpenSection(db);
            }
            UUID registration = stack.register(section, student);
            String registrationPath = "/api/v1/registrations/" + registration;
            String sync = registrationPath + "/sync-status";
            assertStatus(stack, sync, student, "PENDING", 1,
                    stack.timestamp("enrollment", "registrations", "registration_id", registration, "registered_at"));
            expect(stack.request("GET", sync, other, null, Map.of("X-Student-Id", owner)), 404, "RESOURCE_NOT_FOUND");
            assertEquals(0L, stack.esb.scalar("SELECT count(*) FROM target_state"));
            mapping(stack, admin, "STUDENT/" + owner, 6, 201, null);
            mapping(stack, admin, "SECTION/" + section, 2, 201, null);
            String studentMapping = "/api/v1/integrations/mappings/STUDENT/" + owner;
            String put = "{\"externalId\":6,\"reason\":\"Verified correction\"}";
            int mappingCalls = remote.calls.get();
            expect(stack.request("PUT", studentMapping, admin, put, Map.of()), 428, "PRECONDITION_REQUIRED");
            expect(stack.request("PUT", studentMapping, admin, put, Map.of("If-Match", "\"9\"")),
                    412, "VERSION_MISMATCH");
            expect(stack.request("PUT", studentMapping, admin,
                    "{\"externalId\":6,\"reason\":\"Invalid property\",\"url\":\"https://invalid.test\"}",
                    Map.of("If-Match", "\"1\"")), 400, "INVALID_REQUEST");
            assertEquals(mappingCalls, remote.calls.get());
            mapping(stack, admin, "STUDENT/" + owner, 6, 200, "\"1\"");
            var listed = expectJson(stack.request("GET", "/api/v1/integrations/mappings?entityType=STUDENT&status=VERIFIED",
                    admin, null, Map.of()), 200).at("/items/0");
            assertEquals(2, listed.required("mappingVersion").asInt());
            var created = stack.event("enrollment", registration, "EnrollmentCreated.v1");
            stack.esb.publish(IntegrationIngressFixture.CREATED, created);
            MoodleAdapterIT.awaitStatus(stack.esb, created, "SUCCESS");
            var createdTask = taskId(stack, created);
            var targetTime = (java.sql.Timestamp) stack.esb.scalar("SELECT updated_at FROM target_state");
            assertStatus(stack, sync, student, "SUCCESS", 1, targetTime.toInstant().toString());
            assertEquals(204, request(stack.enrollment, "DELETE", registrationPath, student, null, Map.of()).statusCode());
            var cancelledAt = stack.timestamp("enrollment", "registrations", "registration_id", registration, "cancelled_at");
            assertStatus(stack, sync, student, "PENDING", 2, cancelledAt);
            expect(stack.request("GET", sync, other, null, Map.of()), 404, "RESOURCE_NOT_FOUND");

            failMoodle.set(true);
            var cancelled = stack.event("enrollment", registration, "EnrollmentCancelled.v1");
            stack.esb.publish(IntegrationIngressFixture.CANCELLED, cancelled);
            MoodleAdapterIT.awaitStatus(stack.esb, cancelled, "FAILED_NONRETRYABLE");
            var cancelledTask = taskId(stack, cancelled);
            UUID latest = stack.register(section, student);
            var reenrolled = stack.event("enrollment", latest, "EnrollmentCreated.v1");
            stack.esb.publish(IntegrationIngressFixture.CREATED, reenrolled);
            MoodleAdapterIT.awaitStatus(stack.esb, reenrolled, "FAILED_NONRETRYABLE");
            var current = taskId(stack, reenrolled);
            assertStatus(stack, sync, student, "SUPERSEDED", 2, cancelledAt);
            String tasks = "/api/v1/integrations/tasks";
            assertEquals("SUCCESS", expectJson(stack.request("GET", tasks + "/" + createdTask, admin, null, Map.of()),
                    200).required("status").asString());
            assertEquals(createdTask.toString(), expectJson(stack.request("GET", tasks + "?status=SUCCESS",
                    admin, null, Map.of()), 200).at("/items/0/taskId").asString());
            long outbox = (long) stack.esb.scalar("SELECT count(*) FROM outbox_events");
            int calls = remote.calls.get();
            for (UUID stale : new UUID[] {createdTask, cancelledTask}) {
                expect(stack.request("POST", tasks + "/" + stale + "/replay", admin, reason("Outdated"),
                        Map.of("Idempotency-Key", UUID.randomUUID().toString())), 409, "STALE_INTEGRATION_TASK");
            }
            assertEquals(calls, remote.calls.get());
            assertEquals(outbox, stack.esb.scalar("SELECT count(*) FROM outbox_events"));
            String replay = tasks + "/" + current + "/replay";
            expect(stack.request("POST", replay, admin, reason("No correction"),
                    Map.of("Idempotency-Key", "blocked")), 409, "INTEGRATION_NOT_REPLAYABLE");
            failMoodle.set(false);
            var accepted = verifyAtomicReplay(stack, admin, replay, current);
            MoodleAdapterIT.awaitStatus(stack.esb, reenrolled, "SUCCESS");
            assertEquals(accepted.body(), stack.request("POST", replay, admin,
                    reason("\uD83D\uDE80".repeat(999) + " "), Map.of("Idempotency-Key", "CaseSensitive")).body());
        }
    }

    private static HttpResponse<String> verifyAtomicReplay(Stack stack, String admin, String replay, UUID task)
            throws Exception {
        String explanation = "\uD83D\uDE80".repeat(999) + " ";
        String body = reason(explanation);
        UUID trace = UUID.randomUUID();
        var header = Map.of("Idempotency-Key", "CaseSensitive", "X-Correlation-Id", trace.toString());
        stack.esb.execute("""
                CREATE FUNCTION reject_replay_audit_fixture() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.action='INTEGRATION_TASK_REPLAY' AND NEW.outcome='SUCCESS' THEN
                        RAISE EXCEPTION 'Controlled replay audit failure';
                    END IF;
                    RETURN NEW;
                END $$;
                CREATE TRIGGER reject_replay_audit_fixture BEFORE INSERT ON integration_audit
                    FOR EACH ROW EXECUTE FUNCTION reject_replay_audit_fixture();
                """);
        long before = (long) stack.esb.scalar("SELECT count(*) FROM outbox_events");
        try {
            expect(stack.request("POST", replay, admin, body, header), 503, "DEPENDENCY_UNAVAILABLE");
            assertEquals("FAILED_NONRETRYABLE", stack.esb.scalar("SELECT status FROM integration_tasks WHERE task_id=?", task));
            assertEquals(0L, stack.esb.scalar("SELECT count(*) FROM idempotency_requests"));
            assertEquals(before, stack.esb.scalar("SELECT count(*) FROM outbox_events"));
        } finally {
            stack.esb.execute("DROP TRIGGER reject_replay_audit_fixture ON integration_audit");
        }

        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        HttpResponse<String> accepted;
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> atBarrier(stack, admin, replay, body, header, ready, start));
            var second = executor.submit(() -> atBarrier(stack, admin, replay, body, header, ready, start));
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            accepted = first.get(15, TimeUnit.SECONDS);
            var duplicate = second.get(15, TimeUnit.SECONDS);
            var payload = expectJson(accepted, 202);
            expectJson(duplicate, 202);
            assertEquals(accepted.body(), duplicate.body());
            assertEquals("PENDING", payload.required("status").asString());
            assertEquals(1, payload.required("retryCycle").asInt());
            assertEquals(0, payload.required("attempts").asInt());
            assertEquals(1, payload.required("totalAttempts").asInt());
            assertTrue(payload.required("updatedAt").asString().endsWith("Z"));
            assertEquals(accepted.body(), stack.request("POST", replay, admin, body, header).body());
        }
        expect(stack.request("POST", replay, admin, reason("Different"), header), 409, "IDEMPOTENCY_KEY_REUSED");
        expect(stack.request("POST", replay, admin, body, Map.of("Idempotency-Key", "casesensitive")),
                409, "INTEGRATION_NOT_REPLAYABLE");
        assertEquals(1L, stack.esb.scalar("""
                SELECT count(*) FROM integration_audit WHERE action='INTEGRATION_TASK_REPLAY'
                    AND outcome='SUCCESS' AND reason=? AND correlation_id=? AND actor=?
                """, explanation, trace, stack.apps.foundation().issuer() + " "
                + BillingPaymentIT.principal(admin).required("sub").asString()));
        return accepted;
    }

    private static HttpResponse<String> atBarrier(Stack stack, String admin, String replay, String body,
                                                   Map<String, String> header, CountDownLatch ready, CountDownLatch start)
            throws Exception {
        ready.countDown();
        assertTrue(start.await(5, TimeUnit.SECONDS));
        return stack.request("POST", replay, admin, body, header);
    }

    private static UUID taskId(Stack stack, ObjectNode event) throws Exception {
        return (UUID) stack.esb.scalar("SELECT task_id FROM integration_tasks WHERE event_id=?",
                UUID.fromString(event.required("eventId").asString()));
    }

    private static void mapping(Stack stack, String admin, String path, long external, int status, String version)
            throws Exception {
        var response = stack.request("PUT", "/api/v1/integrations/mappings/" + path, admin,
                JSON.createObjectNode().put("externalId", external).put("reason", "Confirmed mapping").toString(),
                version == null ? Map.of() : Map.of("If-Match", version));
        var result = expectJson(response, status);
        assertEquals("\"" + result.required("mappingVersion").asLong() + "\"",
                response.headers().firstValue("ETag").orElseThrow());
    }

    private static void assertStatus(Stack stack, String path, String user, String expected, long version, String date)
            throws Exception {
        var body = expectJson(stack.request("GET", path, user, null, Map.of()), 200);
        assertEquals(expected, body.required("syncStatus").asString());
        assertEquals(version, body.required("desiredVersion").asLong());
        assertEquals(date, body.required("updatedAt").asString());
    }

    private static String reconcile(UUID id, String reason) {
        return JSON.createObjectNode().put("target", "ACCOUNTING").put("resourceKey", id.toString())
                .put("reason", reason).toString();
    }

    private static String reason(String reason) {
        return JSON.createObjectNode().put("reason", reason).toString();
    }

    static HttpResponse<String> request(String origin, String method, String path, String token, String body,
                                        Map<String, String> headers) throws Exception {
        return request(origin, method, path, token, body, headers, HttpResponse.BodyHandlers.ofString());
    }

    private static <T> HttpResponse<T> request(String origin, String method, String path, String token, String body,
                                              Map<String, String> headers, HttpResponse.BodyHandler<T> handler)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create(origin + path)).timeout(Duration.ofSeconds(15));
        if (token != null) request.header("Authorization", "Bearer " + token);
        headers.forEach(request::header);
        if (body != null) request.header("Content-Type", "application/json");
        return HTTP.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body)).build(), handler);
    }

    static final class Stack implements AutoCloseable {
        final S1Applications apps;
        final IntegrationIngressFixture esb;
        private final String student;
        private final String enrollment;
        private final String billing;

        Stack(Path directory) throws Exception {
            this(directory, Map.of());
        }

        Stack(Path directory, Map<String, String> integrationSettings) throws Exception {
            apps = new S1Applications(Files.createDirectory(directory.resolve("core")));
            esb = new IntegrationIngressFixture(Files.createDirectory(directory.resolve("integration")));
            try {
                apps.start();
                student = apps.launch("student", Map.of()).origin().toString();
                enrollment = apps.launch("enrollment", Map.of("SDU_ENROLLMENT_STUDENT_BASE_URL", student,
                        "SDU_ENROLLMENT_CLIENT_SECRET_FILE", apps.serviceSecret("enrollment").toString())).origin().toString();
                billing = apps.launch("billing", Map.of()).origin().toString();
                esb.start();
                launchIntegration(integrationSettings);
            } catch (Exception | Error error) {
                try {
                    close();
                } catch (Exception closeError) {
                    error.addSuppressed(closeError);
                }
                throw error;
            }
        }

        void launchIntegration(Map<String, String> integrationSettings) throws Exception {
            var settings = new HashMap<>(apps.integrationIdentity());
            settings.put("SDU_INTEGRATION_STUDENT_BASE_URL", student);
            settings.put("SDU_INTEGRATION_ENROLLMENT_BASE_URL", enrollment);
            settings.put("SDU_INTEGRATION_BILLING_BASE_URL", billing);
            settings.putAll(integrationSettings);
            esb.launch(settings);
        }

        String gateway() throws Exception {
            return apps.launchGateway(Map.of("SDU_GATEWAY_STUDENT_BASE_URL", student,
                    "SDU_GATEWAY_ENROLLMENT_BASE_URL", enrollment, "SDU_GATEWAY_BILLING_BASE_URL", billing,
                    "SDU_GATEWAY_CATALOG_BASE_URL", apps.launch("catalog", Map.of()).origin().toString(),
                    "SDU_GATEWAY_INTEGRATION_BASE_URL", esb.origin())).origin().toString();
        }

        HttpResponse<String> request(String method, String path, String token, String body,
                                     Map<String, String> headers) throws Exception {
            return IntegrationApiIT.request(esb.origin(), method, path, token, body, headers);
        }

        UUID register(UUID section, String studentToken) throws Exception {
            var result = expectJson(IntegrationApiIT.request(enrollment, "POST", "/api/v1/registrations", studentToken,
                    JSON.createObjectNode().put("sectionId", section.toString()).toString(),
                    Map.of("Idempotency-Key", UUID.randomUUID().toString())), 201);
            return UUID.fromString(result.required("registrationId").asString());
        }

        ObjectNode event(String service, UUID aggregate, String type) throws Exception {
            try (var db = apps.connection(service); var query = db.prepareStatement(
                    "SELECT payload::text FROM outbox_events WHERE aggregate_id=? AND event_type=?")) {
                query.setObject(1, aggregate);
                query.setString(2, type);
                try (var rows = query.executeQuery()) {
                    assertTrue(rows.next());
                    return (ObjectNode) JSON.readTree(rows.getString(1));
                }
            }
        }

        String timestamp(String service, String table, String key, UUID id, String field) throws Exception {
            var value = (java.sql.Timestamp) apps.scalar(service, "SELECT " + field + " FROM " + table
                    + " WHERE " + key + "=?", id.toString());
            return value.toInstant().toString();
        }

        @Override
        public void close() throws Exception {
            try {
                esb.close();
            } finally {
                apps.close();
            }
        }
    }
}
