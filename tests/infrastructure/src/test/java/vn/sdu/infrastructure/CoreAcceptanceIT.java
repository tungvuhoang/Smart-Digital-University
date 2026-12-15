package vn.sdu.infrastructure;

import com.sun.tools.attach.VirtualMachine;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.management.ObjectName;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXServiceURL;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class CoreAcceptanceIT {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final String K6_IMAGE = "grafana/k6:1.8.3@sha256:2cd9cd09e4119340a122aaf06f30cf3009c19db23b87954909fba0d3eda58e08";
    private static final String TERMS = "/api/v1/admin/terms";
    private static final String SECTIONS = "/api/v1/admin/sections";
    private static final String REGISTRATIONS = "/api/v1/registrations";
    private static final JsonMapper JSON = new JsonMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private static final Pattern SQL_STATE = Pattern.compile("Registration persistence failure .* sqlState=([0-9A-Z]{5}|null)$");

    @TempDir static Path directory;
    private static S1Applications apps;
    private static CoreRecoveryBroker broker;
    private static S1Applications.Application gateway;
    private static JMXServiceURL enrollmentMetrics;
    private static Path enrollmentLog;

    @BeforeAll
    static void start() throws Exception {
        apps = new S1Applications(directory);
        apps.start(null, 160);
        broker = new CoreRecoveryBroker(directory.resolve("broker"));
        broker.start();
        var student = apps.launch("student", messaging("student"));
        var billing = apps.launch("billing", Map.of());
        var enrollmentEnv = messaging("enrollment");
        enrollmentEnv.putAll(Map.of("SDU_ENROLLMENT_INBOX_ENABLED", "true",
                "SDU_ENROLLMENT_STUDENT_BASE_URL", student.origin().toString(),
                "SDU_ENROLLMENT_CLIENT_SECRET_FILE", apps.serviceSecret("enrollment").toString(),
                "SPRING_JMX_ENABLED", "true", "MANAGEMENT_ENDPOINTS_JMX_EXPOSURE_INCLUDE", "metrics"));
        var enrollment = apps.launch("enrollment", enrollmentEnv);
        enrollmentLog = enrollment.log();
        var vm = VirtualMachine.attach(Long.toString(enrollment.process().pid()));
        try {
            enrollmentMetrics = new JMXServiceURL(vm.startLocalManagementAgent());
        } finally {
            vm.detach();
        }
        var catalogEnv = messaging("catalog");
        catalogEnv.putAll(Map.of("SDU_CATALOG_INBOX_ENABLED", "true", "SDU_CATALOG_PREPARATION_WORKER_ENABLED", "true",
                "SDU_CATALOG_BILLING_BASE_URL", billing.origin().toString(),
                "SDU_CATALOG_ENROLLMENT_BASE_URL", enrollment.origin().toString(),
                "SDU_CATALOG_CLIENT_SECRET_FILE", apps.serviceSecret("catalog").toString()));
        var catalog = apps.launch("catalog", catalogEnv);
        gateway = apps.launchGateway(Map.of("SDU_GATEWAY_STUDENT_BASE_URL", student.origin().toString(),
                "SDU_GATEWAY_BILLING_BASE_URL", billing.origin().toString(),
                "SDU_GATEWAY_ENROLLMENT_BASE_URL", enrollment.origin().toString(),
                "SDU_GATEWAY_CATALOG_BASE_URL", catalog.origin().toString()));
        var warmup = openSection(1);
        try {
            request("POST", REGISTRATIONS, apps.foundation().studentToken(), sectionBody(warmup), 201, UUID.randomUUID());
        } catch (Exception | AssertionError failure) {
            try (var lines = Files.lines(enrollmentLog)) {
                lines.filter(line -> line.matches(".*Student dependency failure step=(token|identity|eligibility|preflight) "
                        + "correlationId=[0-9a-f-]{36} failureType=[A-Za-z0-9]+$")).forEach(System.out::println);
            } catch (java.io.IOException diagnosticFailure) {
                failure.addSuppressed(diagnosticFailure);
            }
            throw failure;
        }
        assertEffects(warmup, 1, 0, null);
        assertEquals(1, number("SELECT (current_setting('fsync')='on' AND current_setting('synchronous_commit')='on')::integer"));
        System.out.printf("CoreAcceptanceIT PostgreSQL max_connections=%d fsync=on synchronous_commit=on JVM fixture max heap=256MiB%n",
                number("SELECT current_setting('max_connections')::integer"));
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
    void lastSeat100RequestsExactlyOneCommit() throws Exception {
        var section = openSection(1);
        measure("last-seat", section, 100, 1, 99);
    }

    @Test
    void healthy50ConcurrentRegistrations() throws Exception {
        var section = openSection(100);
        var run = measure("healthy", section, 50, 50, 0);
        assertTrue(metric(run, "registration_round_trip", "p(95)") < 2_000, "Full HTTP round-trip p95 must be below 2s");
    }

    private static K6Run measure(String mode, Section section, int clients, int accepted, int rejected) throws Exception {
        var principals = tokens(clients);
        var before = httpMetrics();
        long rejectedBefore = apps.postgresConnectionRejections();
        long logOffset = Files.size(enrollmentLog);
        var run = runBenchmark(mode, section, principals);
        HttpMetrics observed;
        long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
        do {
            observed = httpMetrics().since(before);
            if (observed.count() >= clients) break;
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        System.out.printf(Locale.ROOT, "CoreAcceptanceIT mode=%s serverRequests=%d serverHttpErrors=%d serverTotalSeconds=%.6f%n",
                mode, observed.count(), observed.count() - observed.successes(), observed.totalSeconds());
        try (var input = Files.newInputStream(enrollmentLog)) {
            input.skipNBytes(logOffset);
            try (var log = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
                var states = log.lines().map(SQL_STATE::matcher).filter(Matcher::find).map(match -> match.group(1))
                        .collect(Collectors.groupingBy(state -> state, Collectors.counting()));
                System.out.printf("CoreAcceptanceIT mode=%s persistenceFailureSqlStates=%s postgresConnectionRejections=%d%n",
                        mode, states, apps.postgresConnectionRejections() - rejectedBefore);
            }
        }
        assertEffects(section, (int) metric(run, "accepted_registrations", "count"),
                (int) metric(run, "business_rejections", "count"), run.id());
        recordLatencyMetrics(mode);
        assertWorkload(run, clients, accepted, rejected);
        assertEquals(clients, observed.count(), "Enrollment's HTTP request count");
        assertEquals(accepted, observed.successes(), "Enrollment's HTTP 201 count");
        assertTrue(observed.totalSeconds() > 0, "Enrollment's combined handler duration");
        return run;
    }

    private static void recordLatencyMetrics(String mode) throws Exception {
        try (var connector = JMXConnectorFactory.connect(enrollmentMetrics)) {
            var server = connector.getMBeanServerConnection();
            var name = new ObjectName("org.springframework.boot:type=Endpoint,name=Metrics");
            var signature = new String[]{String.class.getName(), List.class.getName()};
            for (String metric : List.of("hikaricp.connections.acquire", "sdu.enrollment.registration.student.preflight",
                    "sdu.enrollment.registration.transaction.start", "sdu.enrollment.registration.seat.lock")) {
                var value = JSON.valueToTree(server.invoke(name, "metric",
                        new Object[]{metric, List.of()}, signature));
                System.out.printf("CoreAcceptanceIT mode=%s diagnostic=%s %s%n", mode, metric,
                        value.path("measurements"));
            }
        }
    }

    private static HttpMetrics httpMetrics() throws Exception {
        try (var connector = JMXConnectorFactory.connect(enrollmentMetrics)) {
            var server = connector.getMBeanServerConnection();
            var name = new ObjectName("org.springframework.boot:type=Endpoint,name=Metrics");
            var signature = new String[]{String.class.getName(), List.class.getName()};
            var tags = List.of("uri:" + REGISTRATIONS, "method:POST");
            var requests = JSON.valueToTree(server.invoke(name, "metric", new Object[]{"http.server.requests", tags}, signature));
            var created = JSON.valueToTree(server.invoke(name, "metric", new Object[]{"http.server.requests",
                    List.of("uri:" + REGISTRATIONS, "method:POST", "status:201")}, signature));
            return new HttpMetrics((long) measurement(requests, "COUNT"), (long) measurement(created, "COUNT"),
                    measurement(requests, "TOTAL_TIME"));
        }
    }

    private static double measurement(JsonNode metric, String statistic) {
        return metric.required("measurements").valueStream()
                .filter(sample -> statistic.equals(sample.required("statistic").asString()))
                .findFirst().orElseThrow().required("value").asDouble();
    }

    private static Map<String, String> messaging(String service) {
        var environment = broker.environment(service);
        environment.put("SDU_" + service.toUpperCase(Locale.ROOT) + "_OUTBOX_ENABLED", "true");
        return environment;
    }

    private static Section openSection(int capacity) throws Exception {
        String academic = apps.foundation().academicAdminToken();
        Instant now = Instant.ofEpochSecond(number("SELECT floor(extract(epoch FROM clock_timestamp()))"));
        UUID term = id(request("POST", TERMS, academic, Map.of("code", UUID.randomUUID(), "name", "Acceptance term",
                "registrationOpenAt", now.minusSeconds(30).toString(), "registrationCloseAt", now.plusSeconds(3600).toString(),
                "paymentDueAt", now.plusSeconds(7200).toString()), 201, null), "termId");
        UUID course = id(request("POST", "/api/v1/admin/courses", academic, Map.of("code", UUID.randomUUID(),
                "name", "Acceptance course", "defaultCredits", 3), 201, null), "courseId");
        UUID section = id(request("POST", SECTIONS, academic, Map.of("termId", term, "courseId", course,
                "sectionCode", "A", "capacity", capacity, "credits", 3,
                "scheduleSlots", List.of(Map.of("dayOfWeek", 1, "startTime", "08:00:00", "endTime", "10:00:00"))),
                201, null), "sectionId");
        request("POST", SECTIONS + "/" + section + "/publish", academic, Map.of(), 200, null);
        request("POST", TERMS + "/" + term + "/prepare", academic, Map.of(), 202, null);
        String path = TERMS + "/" + term + "/registration-status";
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (System.nanoTime() < deadline) {
            var status = request("GET", path, academic, null, 200, null);
            if ("READY".equals(status.path("registrationStatus").asString())) {
                var opened = request("POST", TERMS + "/" + term + "/open", academic, Map.of(), 200, null);
                assertEquals("OPEN", opened.required("status").asString());
                assertEquals(0, number("SELECT used_seats FROM seat_ledger WHERE section_id=?", section));
                return new Section(term, section);
            }
            Thread.sleep(200);
        }
        throw new AssertionError("Term did not receive its frozen fee policy, manifest and section snapshot");
    }

    private static List<String> tokens(int count) throws Exception {
        var realm = JSON.readTree(ROOT.resolve("infra/keycloak/sdu-realm.json").toFile());
        var usernames = realm.required("users").valueStream()
                .filter(user -> "ACTIVE".equals(user.path("attributes").path("sdu.fixture.status").path(0).asString()))
                .map(user -> user.required("username").asString()).sorted().limit(count).toList();
        assertEquals(count, usernames.size(), "The checked-in realm must contain enough ACTIVE students");
        try (var pool = Executors.newFixedThreadPool(8)) {
            var futures = new ArrayList<Future<String>>(count);
            for (String username : usernames) {
                futures.add(pool.submit(() -> apps.foundation().studentToken(username)));
            }
            var tokens = new ArrayList<String>(count);
            for (var future : futures) tokens.add(future.get(60, TimeUnit.SECONDS));
            return List.copyOf(tokens);
        }
    }

    private static K6Run runBenchmark(String mode, Section section, List<String> tokens) throws Exception {
        if (!"true".equals(System.getenv("SDU_CORE_BENCHMARK_ISOLATE_MOODLE"))) {
            return runK6(mode, section, tokens);
        }
        var original = runningMoodleServices();
        try {
            if (!original.isEmpty()) {
                moodleCompose("stop", original);
            }
            assertTrue(runningMoodleServices().isEmpty(), "Moodle fixture must be quiescent during the core-only benchmark");
            System.out.printf("CoreAcceptanceIT isolation mode=%s Moodle stopped original=%s%n", mode, original);
            return runK6(mode, section, tokens);
        } finally {
            if (!original.isEmpty()) {
                moodleCompose("start", original, "--wait", "--wait-timeout", "90");
            }
            var restored = runningMoodleServices();
            assertEquals(original, restored, "Restore the original Moodle services after k6");
            System.out.printf("CoreAcceptanceIT isolation mode=%s Moodle restored=%s%n", mode, restored);
        }
    }

    private static List<String> runningMoodleServices() throws Exception {
        return moodleCompose("ps", List.of(), "--status", "running", "--services").strip().lines().sorted().toList();
    }

    private static String moodleCompose(String action, List<String> services, String... options) throws Exception {
        var command = new ArrayList<>(List.of("docker", "compose", "-p", "sdu-s3-moodle", "-f",
                ROOT.resolve("infra/moodle/compose.yaml").toString(), action));
        command.addAll(List.of(options));
        command.addAll(services);
        var process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        if (!process.waitFor(110, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("Moodle Compose " + action + " timed out");
        }
        assertEquals(0, process.exitValue(), "Moodle Compose " + action);
        return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    }

    private static K6Run runK6(String mode, Section section, List<String> tokens) throws Exception {
        var output = Files.createDirectories(ROOT.resolve("tests/infrastructure/target/performance"));
        UUID id = UUID.randomUUID();
        var command = new ArrayList<>(List.of("docker", "run", "--rm", "-i"));
        if (System.getProperty("os.name").startsWith("Linux")) {
            command.add("--add-host=host.docker.internal:host-gateway");
        }
        command.addAll(List.of(K6_IMAGE, "run", "--quiet", "--no-color", "--no-usage-report", "-"));
        var log = output.resolve(mode + ".log");
        var process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            String fixture = JSON.writeValueAsString(Map.of("origin", "http://host.docker.internal:" + gateway.origin().getPort(),
                    "section", section.id(), "tokens", tokens, "mode", mode, "runId", id));
            try (var stdin = process.getOutputStream()) {
                stdin.write(("const fixture = " + fixture + ";\n").getBytes(StandardCharsets.UTF_8));
                Files.copy(ROOT.resolve("tests/performance/registrations.js"), stdin);
            }
            assertTrue(process.waitFor(100, TimeUnit.SECONDS), "k6 did not finish within 100 seconds");
            var result = Files.readString(log).lines().filter(line -> line.startsWith("SDU_K6_RESULT "))
                    .findFirst().orElseThrow(() -> new AssertionError("No k6 metrics. See " + log));
            var summary = JSON.readTree(result.substring("SDU_K6_RESULT ".length()));
            JSON.writerWithDefaultPrettyPrinter().writeValue(output.resolve(mode + ".json").toFile(), summary);
            System.out.printf("CoreAcceptanceIT k6 exit=%d %s%n", process.exitValue(), result);
            return new K6Run(id, process.exitValue(), summary);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                assertTrue(process.waitFor(10, TimeUnit.SECONDS));
            }
        }
    }

    private static void assertWorkload(K6Run run, int clients, int accepted, int rejected) {
        assertEquals(clients, run.summary().required("clients").asInt());
        assertEquals(clients, metric(run, "iterations", "count"));
        assertEquals(clients, metric(run, "http_reqs", "count"));
        assertEquals(accepted, metric(run, "accepted_registrations", "count"));
        assertEquals(rejected, metric(run, "business_rejections", "count"));
        assertEquals(0, metric(run, "unexpected_failures", "count"));
        assertTrue(metric(run, "registration_start_offset", "max") < metric(run, "registration_end_offset", "min"),
                "All requests must be in flight together");
        assertEquals(0, run.exitCode(), "k6 thresholds must pass");
    }

    private static double metric(K6Run run, String name, String value) {
        return run.summary().required("metrics").required(name).required(value).asDouble();
    }

    private static void assertEffects(Section section, int accepted, int rejected, UUID runId) throws Exception {
        assertEquals(accepted, number("SELECT used_seats FROM seat_ledger WHERE section_id=?", section.id()));
        assertEquals(accepted, number("SELECT count(*) FROM registrations WHERE term_id=?", section.term()));
        assertEquals(accepted, number("SELECT count(*) FROM student_term_state WHERE term_id=?", section.term()));
        assertEquals(accepted, number("SELECT count(*) FROM enrollment_pair_state WHERE section_id=?", section.id()));
        assertEquals(accepted, number("""
                SELECT count(DISTINCT r.registration_id) FROM registrations r
                JOIN student_term_state s USING (term_id, student_id)
                JOIN enrollment_pair_state p USING (section_id, student_id)
                JOIN idempotency_requests i ON i.resource_id=r.registration_id AND i.response_status=201
                JOIN outbox_events o ON o.aggregate_id=r.registration_id AND o.event_type='EnrollmentCreated.v1'
                    AND o.aggregate_version=1
                JOIN audit_records a ON a.resource_id=r.registration_id AND a.correlation_id=o.correlation_id
                    AND a.action='REGISTRATION_CREATE' AND a.outcome='SUCCESS'
                WHERE r.section_id=? AND r.status='ACTIVE' AND r.credits=3 AND s.credits=3
                    AND r.enrollment_pair_version=1 AND p.pair_version=1 AND p.desired_status='ENROLLED'
                    AND p.latest_registration_id=r.registration_id AND a.actor_subject=i.principal_subject
                    AND a.actor_issuer=i.principal_issuer AND i.response_body->>'registrationId'=r.registration_id::text
                """, section.id()));
        if (runId != null) {
            assertEquals(accepted, number("SELECT count(*) FROM idempotency_requests WHERE idempotency_key LIKE ?", runId + "-%"));
        }
        assertEquals(rejected, number("""
                SELECT count(*) FROM (SELECT actor_subject FROM audit_records WHERE resource_id=? AND action='REGISTRATION_CREATE'
                    AND outcome='REJECTED' AND reason='SECTION_FULL'
                    GROUP BY actor_subject HAVING count(*)=1) rejections
                """, section.id()));
    }

    private static long number(String sql, Object... parameters) throws Exception {
        try (var db = apps.connection("enrollment"); var query = db.prepareStatement(sql)) {
            for (int index = 0; index < parameters.length; index++) query.setObject(index + 1, parameters[index]);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                return rows.getLong(1);
            }
        }
    }

    private static JsonNode request(String method, String path, String token, Map<String, ?> body, int expected, UUID key)
            throws Exception {
        var request = HttpRequest.newBuilder(gateway.origin().resolve(path)).timeout(Duration.ofSeconds(9))
                .header("Authorization", "Bearer " + token);
        if (key != null) request.header("Idempotency-Key", key.toString());
        if (body != null) request.header("Content-Type", "application/json");
        var response = HTTP.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(), () -> method + " " + path + ": " + response.body());
        return JSON.readTree(response.body());
    }

    private static UUID id(JsonNode body, String field) {
        return UUID.fromString(body.required(field).asString());
    }

    private static Map<String, UUID> sectionBody(Section section) {
        return Map.of("sectionId", section.id());
    }

    private record Section(UUID term, UUID id) {}
    private record K6Run(UUID id, int exitCode, JsonNode summary) {}
    private record HttpMetrics(long count, long successes, double totalSeconds) {
        HttpMetrics since(HttpMetrics before) {
            return new HttpMetrics(count - before.count, successes - before.successes, totalSeconds - before.totalSeconds);
        }
    }
}
