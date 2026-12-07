package vn.sdu.infrastructure;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static vn.sdu.infrastructure.BillingInboxFixture.await;

class MoodleAdapterIT {
    @TempDir(cleanup = CleanupMode.ON_SUCCESS) Path directory;

    @Test
    void freezesBeforeFormPostAndVerifiesTheResultWithinOneLogicalAttempt() throws Exception {
        var enrolled = new AtomicBoolean();
        var mutations = new AtomicInteger();
        try (var esb = new IntegrationIngressFixture(directory);
             var remote = new MoodleEndpoint((function, fields) -> switch (function) {
                 case "core_user_get_users_by_field" -> activeUser();
                 case "core_course_get_courses_by_field" -> course();
                 case "core_enrol_get_users_courses" -> fields.get("userid").equals("5") || enrolled.get()
                         ? "[{\"id\":2}]" : "[]";
                 case "enrol_manual_enrol_users" -> {
                     assertEquals(Map.of("enrolments[0][userid]", "6", "enrolments[0][courseid]", "2",
                             "enrolments[0][roleid]", "5", "enrolments[0][timestart]", "0",
                             "enrolments[0][timeend]", "0", "enrolments[0][suspend]", "0"), fields);
                     assertEquals(2L, esb.scalar("""
                             SELECT count(*) FROM external_mappings WHERE first_remote_attempt_at IS NOT NULL
                             """));
                     mutations.incrementAndGet();
                     enrolled.set(true);
                     yield "null";
                 }
                 default -> throw new AssertionError(function);
             })) {
            esb.start();
            var event = IntegrationIngressFixture.event("enrollment-created");
            provision(esb, event, true);
            esb.launch(remote.settings());
            esb.publish(IntegrationIngressFixture.CREATED, event);
            awaitStatus(esb, event, "SUCCESS");
            assertEquals(1, mutations.get());
            assertEquals(1L, esb.scalar("SELECT total_attempts FROM integration_tasks"));
            assertEquals(1L, esb.scalar("SELECT count(*) FROM integration_tasks WHERE mapping_version IS NOT NULL"));
        }
    }

    @Test
    void filteredReadBackCannotConfirmAbsenceOrAuthorizeMutation() throws Exception {
        try (var esb = new IntegrationIngressFixture(directory);
             var remote = new MoodleEndpoint((function, fields) -> switch (function) {
                 case "core_user_get_users_by_field" -> activeUser();
                 case "core_course_get_courses_by_field" -> course();
                 case "core_enrol_get_users_courses" -> "[]";
                 default -> throw new AssertionError(function);
             })) {
            esb.start();
            var event = IntegrationIngressFixture.event("enrollment-cancelled");
            provision(esb, event, true);
            esb.launch(remote.settings());
            esb.publish(IntegrationIngressFixture.CANCELLED, event);
            awaitStatus(esb, event, "RETRYING");
            assertEquals("READ_BACK_UNVERIFIED", esb.scalar("SELECT last_error_code FROM integration_tasks"));
            assertEquals(0L, esb.scalar("SELECT count(*) FROM external_mappings WHERE first_remote_attempt_at IS NOT NULL"));
        }
    }

    @Test
    void missingMappingIsAnObservablePermanentFailureWithoutRemoteRequests() throws Exception {
        try (var esb = new IntegrationIngressFixture(directory);
             var remote = new MoodleEndpoint((function, fields) -> { throw new AssertionError(function); })) {
            esb.start();
            var event = IntegrationIngressFixture.event("enrollment-created");
            provision(esb, event, false);
            esb.launch(remote.settings());
            esb.publish(IntegrationIngressFixture.CREATED, event);
            awaitStatus(esb, event, "FAILED_NONRETRYABLE");
            assertEquals("MAPPING_NOT_FOUND", esb.scalar("SELECT last_error_code FROM integration_tasks"));
            assertEquals(0, remote.calls.get());
            assertEquals(0L, esb.scalar("SELECT total_attempts FROM integration_tasks"));
        }
    }

    @Test
    void rejectsAnExceptionInAnHttpSuccessResponse() throws Exception {
        try (var esb = new IntegrationIngressFixture(directory);
             var remote = new MoodleEndpoint((function, fields) ->
                     "{\"exception\":\"moodle_exception\",\"errorcode\":\"invalidtoken\"}")) {
            esb.start();
            var event = IntegrationIngressFixture.event("enrollment-created");
            provision(esb, event, true);
            esb.launch(remote.settings());
            esb.publish(IntegrationIngressFixture.CREATED, event);
            awaitStatus(esb, event, "FAILED_NONRETRYABLE");
            assertEquals("MOODLE_REJECTED", esb.scalar("SELECT last_error_code FROM integration_tasks"));
            assertEquals(1, remote.calls.get());
        }
    }

    @Test
    void rateLimitSetsABoundedWorkerRetryWithTheRemoteFloor() throws Exception {
        try (var esb = new IntegrationIngressFixture(directory);
             var remote = new MoodleEndpoint((function, fields) -> "{}", 429, "27")) {
            esb.start();
            var event = IntegrationIngressFixture.event("enrollment-created");
            provision(esb, event, true);
            esb.launch(remote.settings());
            esb.publish(IntegrationIngressFixture.CREATED, event);
            awaitStatus(esb, event, "RETRYING");
            assertEquals("MOODLE_RATE_LIMITED", esb.scalar("SELECT last_error_code FROM integration_tasks"));
            assertEquals(true, esb.scalar("""
                    SELECT next_attempt_at >= updated_at+interval '27 seconds' FROM integration_tasks
                    """));
            assertEquals(1L, esb.scalar("SELECT total_attempts FROM integration_tasks"));
        }
    }

    @Test
    void aNullMutationResponseWithoutTheDesiredReadBackRemainsRetryable() throws Exception {
        try (var esb = new IntegrationIngressFixture(directory);
             var remote = new MoodleEndpoint((function, fields) -> switch (function) {
                 case "core_user_get_users_by_field" -> activeUser();
                 case "core_course_get_courses_by_field" -> course();
                 case "core_enrol_get_users_courses" -> fields.get("userid").equals("5") ? "[{\"id\":2}]" : "[]";
                 case "enrol_manual_enrol_users" -> "null";
                 default -> throw new AssertionError(function);
             })) {
            esb.start();
            var event = IntegrationIngressFixture.event("enrollment-created");
            provision(esb, event, true);
            esb.launch(remote.settings());
            esb.publish(IntegrationIngressFixture.CREATED, event);
            awaitStatus(esb, event, "RETRYING");
            assertEquals("READ_BACK_MISMATCH", esb.scalar("SELECT last_error_code FROM integration_tasks"));
            assertEquals(1L, esb.scalar("SELECT total_attempts FROM integration_tasks"));
        }
    }

    @Test
    void inactiveOrMissingExternalUserNeverConfirmsAnUnenrolment() throws Exception {
        try (var esb = new IntegrationIngressFixture(directory);
             var remote = new MoodleEndpoint((function, fields) -> "[{\"id\":6,\"suspended\":true,\"confirmed\":1}]")) {
            esb.start();
            var event = IntegrationIngressFixture.event("enrollment-cancelled");
            provision(esb, event, true);
            esb.launch(remote.settings());
            esb.publish(IntegrationIngressFixture.CANCELLED, event);
            awaitStatus(esb, event, "FAILED_NONRETRYABLE");
            assertEquals("MOODLE_USER_INVALID", esb.scalar("SELECT last_error_code FROM integration_tasks"));
            assertEquals(0L, esb.scalar("SELECT count(*) FROM external_mappings WHERE first_remote_attempt_at IS NOT NULL"));
        }
    }

    static void provision(IntegrationIngressFixture esb, ObjectNode event, boolean includeCourse) throws Exception {
        var data = event.required("data");
        mapping(esb, "STUDENT", UUID.fromString(data.required("studentId").asString()), 6);
        if (includeCourse) mapping(esb, "SECTION", UUID.fromString(data.required("sectionId").asString()), 2);
    }

    static void mapping(IntegrationIngressFixture esb, String entity, UUID id, long externalId) throws Exception {
        esb.update("""
                INSERT INTO external_mappings(mapping_id,target_instance_id,entity_type,internal_id,external_id,
                    mapping_version,status,verified_at)
                VALUES (gen_random_uuid(),'moodle-demo',?,?,?,1,'VERIFIED',clock_timestamp())
                """, entity, id, externalId);
    }

    static void awaitStatus(IntegrationIngressFixture esb, ObjectNode event, String expected) throws Exception {
        var id = BillingInboxFixture.id(event, "eventId");
        await("Moodle task " + expected, () ->
                expected.equals(esb.scalar("SELECT status FROM integration_tasks WHERE event_id=?", id)));
    }

    static String course() {
        return "{\"courses\":[{\"id\":2,\"visible\":1,\"groupmode\":0,\"groupmodeforce\":0}],\"warnings\":[]}";
    }

    private static String activeUser() {
        return "[{\"id\":6,\"suspended\":false,\"confirmed\":1}]";
    }

    interface Response {
        String reply(String function, Map<String, String> fields) throws Exception;
    }

    static final class MoodleEndpoint implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        final AtomicInteger calls = new AtomicInteger();

        MoodleEndpoint(Response response) throws Exception {
            this(response, 200, null);
        }

        MoodleEndpoint(Response response, int status, String retryAfter) throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/webservice/rest/server.php", exchange -> {
                try (exchange) {
                    calls.incrementAndGet();
                    assertEquals("POST", exchange.getRequestMethod());
                    assertTrue(exchange.getRequestURI().getRawQuery() == null);
                    assertTrue(exchange.getRequestHeaders().getFirst("Content-Type")
                            .startsWith("application/x-www-form-urlencoded"));
                    var form = new HashMap<String, String>();
                    var raw = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    for (var field : raw.split("&")) {
                        var pair = field.split("=", 2);
                        form.put(URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
                                URLDecoder.decode(pair[1], StandardCharsets.UTF_8));
                    }
                    assertEquals("fixture-only", form.remove("wstoken"));
                    assertEquals("json", form.remove("moodlewsrestformat"));
                    var body = response.reply(form.remove("wsfunction"), form).getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    if (retryAfter != null) exchange.getResponseHeaders().set("Retry-After", retryAfter);
                    exchange.sendResponseHeaders(status, body.length);
                    exchange.getResponseBody().write(body);
                } catch (Exception failure) {
                    throw new java.io.IOException(failure);
                }
            });
            server.setExecutor(executor);
            server.start();
        }

        Map<String, String> settings() {
            return Map.of("MOODLE_BASE_URL", "http://127.0.0.1:" + server.getAddress().getPort(),
                    "MOODLE_WS_TOKEN", "fixture-only", "MOODLE_STUDENT_ROLE_ID", "5",
                    "MOODLE_COURSE_READBACK_WITNESS_ID", "5", "SDU_INTEGRATION_WORKER_ENABLED", "true");
        }

        @Override
        public void close() {
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
