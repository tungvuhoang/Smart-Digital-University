package vn.sdu.infrastructure;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class S5PerformanceFixture implements AutoCloseable {
    static final JsonMapper JSON = JsonMapper.shared();
    static final Path ROOT = Path.of(System.getProperty("sdu.repository.root")).toAbsolutePath().normalize();
    static final String TERMS = "/api/v1/admin/terms";
    static final String REGISTRATIONS = "/api/v1/registrations";
    static final String SECTIONS = "/api/v1/admin/sections";
    static final String PAYMENTS = "/api/v1/invoices/";
    private static final List<String> ADMIN_ROLES = List.of("ACADEMIC_ADMIN", "SYSTEM_ADMIN");
    private final Path runtime;
    final Path evidence;
    final FoundationCompose stack;
    final String tag = "s5p" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    private final MoodleTestTarget moodle = MoodleTestTarget.configured();
    private final URI webOrigin;
    private final Map<String, Term> terms = new LinkedHashMap<>();
    private final List<UUID> students;
    private final List<String> studentNames;
    private final List<List<UUID>> cancelRegistrations = new ArrayList<>();
    private List<String> studentTokens;
    private List<UUID> invoices;
    private JsonNode moodleSeed;
    private Process web;
    private HttpClient webClient;
    private String academic;
    private String finance;
    private String system;

    static Path evidenceDirectory() throws Exception {
        String base = System.getenv("SDU_BATCH_C_EVIDENCE");
        var parent = base == null ? ROOT.resolve("logs/s5-performance") : Path.of(base);
        Files.createDirectories(parent);
        return Files.createTempDirectory(parent, "full-system-");
    }

    S5PerformanceFixture(Path runtime, Path evidence) throws Exception {
        this.runtime = runtime;
        this.evidence = evidence;
        String network = moodle.network();
        assertTrue(network.startsWith("sdu-s5-c-") || network.startsWith("sdu-s5-d-"),
                "Select the dedicated Batch C or Batch D Moodle project");
        Path realm = runtime.resolve("performance-realm.json");
        JsonNode fixture = JSON.readTree(ROOT.resolve("infra/keycloak/sdu-realm.json").toFile());
        var users = (tools.jackson.databind.node.ArrayNode) fixture.required("users");
        var active = users.valueStream().filter(user -> "ACTIVE".equals(user.at("/attributes/sdu.fixture.status/0").asString()))
                .sorted(java.util.Comparator.comparing(user -> user.required("username").asString())).toList();
        assertEquals(100, active.size(), "Pinned Student seed has 100 distinct ACTIVE principals");
        studentNames = active.stream().map(user -> user.required("username").asString()).toList();
        students = active.stream().map(user -> UUID.fromString(user.at("/attributes/sdu.fixture.studentId/0").asString())).toList();
        for (String role : ADMIN_ROLES) {
            var template = (ObjectNode) users.valueStream()
                    .filter(user -> role.equals(user.at("/realmRoles/0").asString())).findFirst().orElseThrow();
            for (int i = 0; i < 6; i++) {
                String username = adminName(role, i);
                users.add(template.deepCopy().put("id", UUID.nameUUIDFromBytes(username.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString())
                        .put("username", username).put("email", username + "@example.invalid"));
            }
        }
        JSON.writeValue(realm.toFile(), fixture);
        try (var port = new ServerSocket(0)) {
            webOrigin = URI.create("https://localhost:" + port.getLocalPort());
        }
        stack = new FoundationCompose(runtime, realm, true, true, webOrigin.toString(), true, true);
    }

    void startAndWarmUp() throws Exception {
        stack.upSystem(tag);
        startWeb();
        refreshAdminTokens();
        assertEquals("on|on|on", stack.enrollmentSql("""
                SELECT concat_ws('|',current_setting('fsync'),current_setting('synchronous_commit'),
                    current_setting('track_commit_timestamp'))
                """));
        record("environment.txt", stack.command("ps", "--status", "running", "--services")
                + "\n" + stack.ownerSql("enrollment", """
                SELECT name || '=' || setting FROM pg_settings
                    WHERE name IN ('fsync','synchronous_commit','track_commit_timestamp','max_connections','server_version')
                    ORDER BY name
                """) + "\n" + stack.runtimeResources());
        var before = Instant.now();
        Instant database = Instant.parse(stack.enrollmentSql("""
                SELECT to_char(clock_timestamp() AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
                """));
        var after = Instant.now();
        record("clock.json", Map.of("hostBefore", before.toString(), "database", database.toString(),
                "hostAfter", after.toString()));
        assertTrue(!database.isBefore(before) && !database.isAfter(after), "Host and database UTC clocks must agree");

        moodleSeed = moodle("seed");
        record("moodle-seed.json", moodleSeed);
        assertEquals(100, moodleSeed.required("users").size());
        var mapping = new ArrayList<Callable<Void>>();
        for (int group = 0; group < 5; group++) {
            int actor = group;
            mapping.add(() -> {
                String admin = stack.userToken(adminName("SYSTEM_ADMIN", actor), "SYSTEM_ADMIN");
                for (int index = actor * 20; index < (actor + 1) * 20; index++) {
                    stack.verifyMapping("STUDENT", students.get(index),
                            moodleSeed.required("users").required(index).asLong(), admin);
                }
                return null;
            });
        }
        parallel(mapping, 5);
        freshStudentTokens();

        // Closed seed terms share a real clock boundary, but have separate registrations and snapshots.
        Instant closeAt = Instant.now().plusSeconds(120).truncatedTo(ChronoUnit.SECONDS);
        for (String label : List.of("pay", "h-final", "l-final", "warm-pay")) {
            Term term = createTerm(label, 25, closeAt, true);
            int from = label.equals("pay") ? 60 : 80;
            int count = switch (label) {
                case "pay" -> 20;
                case "warm-pay" -> 1;
                default -> 5;
            };
            seedRegistrations(term, from, count);
        }

        var later = Instant.now().plus(Duration.ofHours(2)).truncatedTo(ChronoUnit.SECONDS);
        createTerm("warm", 20, later, true);
        for (String prefix : List.of("h", "l")) {
            createTerm(prefix + "-main", prefix.equals("h") ? 50 : 1, later, true);
            createTerm(prefix + "-create", 10, later, true);
            createTerm(prefix + "-cancel", 10, later, true);
            createTerm(prefix + "-prepare", 10, later, false);
        }
        seedRegistrations(terms.get("warm"), 0, 8);
        cancelRegistrations.add(seedRegistrations(terms.get("h-cancel"), 55, 5));
        cancelRegistrations.add(seedRegistrations(terms.get("l-cancel"), 55, 5));
        waitFor("remote seed and warm-up effects", 150, () -> "49".equals(stack.ownerSql("integration",
                "SELECT count(*) FROM integration_tasks WHERE operation='ENROL' AND status='SUCCESS'")));
        for (String label : List.of("pay", "h-final", "l-final", "warm-pay")) {
            Term term = terms.get(label);
            waitFor("Billing observed closure for " + label, 120, () -> "CLOSED".equals(stack.billingSql(
                    "SELECT registration_status FROM billing_term_state WHERE term_id='" + term.id + "'")));
        }
        finalizeInvoices(terms.get("pay"), finance);
        waitFinalization(terms.get("pay"));
        var issued = stack.billingSql("""
                SELECT invoice_id FROM invoices WHERE term_id='%s' AND status='ISSUED' ORDER BY student_id
                """.formatted(terms.get("pay").id));
        invoices = issued.lines().map(UUID::fromString).toList();
        assertEquals(20, invoices.size());
        warmAccounting(terms.get("warm-pay"));
        record("seed.json", Map.of("namespace", tag, "terms", terms, "studentIds", students,
                "studentNames", studentNames, "paymentCandidates", invoices, "cancelRegistrations", cancelRegistrations));
        for (var probe : probes(terms.get("h-main"))) {
            assertEquals(200, webGet(probe.webPath));
            call("GET", probe.apiPath, probe.token, null, 200);
        }
    }

    private void warmAccounting(Term term) throws Exception {
        finalizeInvoices(term, finance);
        waitFinalization(term);
        UUID invoice = UUID.fromString(stack.billingSql(
                "SELECT invoice_id FROM invoices WHERE status='ISSUED' AND term_id='" + term.id + "'"));
        UUID payment = id(mutate("POST", PAYMENTS + invoice + "/simulate-payment", finance, Map.of(), 201,
                tag + "-warm-payment", UUID.randomUUID()), "paymentId");
        waitFor("Accounting warm-up SUCCESS", 60, () -> "SUCCESS".equals(stack.ownerSql("integration", """
                SELECT status FROM integration_tasks WHERE resource_key='%s' AND target='ACCOUNTING'
                """.formatted(payment))));
        Files.writeString(evidence.resolve("accounting-warm-up.xml"), RecoveryFixture.soapStatus(stack, payment, invoice));
    }

    S5PerformanceWindow.Measurement measure(int users, int seats) throws Exception {
        refreshAdminTokens();
        freshStudentTokens();
        int index = users == 50 ? 0 : 1;
        String prefix = index == 0 ? "h" : "l";
        return new S5PerformanceWindow(this, evidence.resolve(users == 50 ? "healthy-50" : "last-seat-100"),
                terms.get(prefix + "-main"), terms.get(prefix + "-create"), terms.get(prefix + "-cancel"),
                terms.get(prefix + "-prepare"), terms.get(prefix + "-final"), cancelRegistrations.get(index),
                invoices.subList(index * 10, index * 10 + 10), studentTokens, students, academic, finance).measure(users, seats);
    }

    void fault() throws Exception {
        var warm = terms.get("warm");
        String student = stack.studentToken(studentNames.get(8));
        var runtimeMoodle = new MoodleRuntimeAcceptance.Runtime();
        runtimeMoodle.web("pause");
        Instant stopped = Instant.now();
        UUID registration;
        try {
            registration = id(mutate("POST", REGISTRATIONS, student, Map.of("sectionId", warm.section), 201,
                    tag + "-fault", UUID.randomUUID()), "registrationId");
            assertEquals("ACTIVE", stack.enrollmentSql("SELECT status FROM registrations WHERE registration_id='" + registration + "'"));
            record("fault-trigger.json", Map.of("fault", "MOODLE_WEB_PAUSED", "pausedUtc", stopped.toString(),
                    "registrationId", registration));
            waitFor("a durable retry during the Moodle outage", 75, () -> {
                String row = stack.ownerSql("integration", """
                        SELECT json_build_object('status',status,'attempts',attempts,'lastError',last_error_code,
                            'lastAttempt',last_attempt_at,'observedAt',clock_timestamp())
                        FROM integration_tasks WHERE aggregate_id='%s' AND operation='ENROL'
                        """.formatted(registration));
                if (row.isBlank()) return false;
                Files.writeString(evidence.resolve("fault-task-observations.jsonl"), row + "\n",
                        java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
                String status = JSON.readTree(row).required("status").asString();
                assertTrue(!"SUCCESS".equals(status), "Moodle unavailable before recovery");
                return "RETRYING".equals(status);
            });
        } finally {
            runtimeMoodle.web("unpause");
        }
        waitFor("successful recovery from Moodle outage", 90, () -> "SUCCESS".equals(stack.ownerSql("integration",
                "SELECT status FROM integration_tasks WHERE aggregate_id='" + registration + "' AND operation='ENROL'")));
        assertTrue(moodle("readback").required("members").required("warm").valueStream().anyMatch(
                user -> user.asLong() == moodleSeed.required("users").required(8).asLong()));
        record("fault-window.json", Map.of("stoppedUtc", stopped.toString(), "observedSuccessUtc", Instant.now().toString(),
                "registrationId", registration, "task", stack.ownerSql("integration", """
                SELECT json_build_object('status',t.status,'updatedAt',t.updated_at,'attempts',t.attempts,
                    'successCommit',pg_xact_commit_timestamp(a.xmin),'auditId',a.audit_id)
                FROM integration_tasks t JOIN integration_audit a ON a.task_id=t.task_id AND a.event_id=t.event_id
                WHERE t.aggregate_id='%s' AND t.operation='ENROL' AND a.outcome='SUCCESS'
                    AND a.action='INTEGRATION_TASK_COMPLETED'
                """.formatted(registration)), "coreCommit", stack.enrollmentSql("""
                SELECT pg_xact_commit_timestamp(xmin)::text FROM registrations WHERE registration_id='%s'
                """.formatted(registration))));
    }

    private Term createTerm(String label, int capacity, Instant closeAt, boolean open) throws Exception {
        int actor = terms.size() / 3;
        String admin = stack.userToken(adminName("ACADEMIC_ADMIN", actor), "ACADEMIC_ADMIN");
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        UUID term = id(call("POST", TERMS, admin, Map.of("code", tag + "-" + label, "name", "T-097 " + label,
                "registrationOpenAt", now.minusSeconds(10).toString(), "registrationCloseAt", closeAt.toString(),
                "paymentDueAt", closeAt.plusSeconds(3600).toString()), 201), "termId");
        call("PUT", TERMS + "/" + term + "/fee-policy", finance, Map.of("unitPriceVnd", 450000, "currency", "VND"), 201);
        UUID course = id(call("POST", "/api/v1/admin/courses", admin, Map.of("code", tag + "-" + label,
                "name", "T-097 " + label, "defaultCredits", 3), 201), "courseId");
        UUID section = id(call("POST", SECTIONS, admin, Map.of("termId", term, "courseId", course,
                "sectionCode", "A", "capacity", capacity, "credits", 3,
                "scheduleSlots", List.of(Map.of("dayOfWeek", 1, "startTime", "08:00:00", "endTime", "10:00:00"))), 201), "sectionId");
        call("POST", SECTIONS + "/" + section + "/publish", admin, Map.of(), 200);
        if (open) {
            call("POST", TERMS + "/" + term + "/prepare", admin, Map.of(), 202);
            waitFor("prepared " + label, 65, () -> "READY".equals(call("GET", TERMS + "/" + term
                    + "/registration-status", admin, null, 200).path("registrationStatus").asString()));
            call("POST", TERMS + "/" + term + "/open", admin, Map.of(), 200);
            stack.verifyMapping("SECTION", section, moodleSeed.required("courses").required(label).asLong(), system);
        }
        var result = new Term(label, term, section);
        terms.put(label, result);
        return result;
    }

    private List<UUID> seedRegistrations(Term term, int first, int count) throws Exception {
        var calls = IntStream.range(first, first + count).mapToObj(index -> (Callable<UUID>) () ->
                id(mutate("POST", REGISTRATIONS, studentTokens.get(index), Map.of("sectionId", term.section), 201,
                        tag + "-seed-" + term.label + "-" + index, UUID.randomUUID()), "registrationId")).toList();
        return parallel(calls, 10);
    }

    void finalizeInvoices(Term term, String token) throws Exception {
        call("POST", TERMS + "/" + term.id + "/finalize-invoices", token, Map.of(), 202);
    }

    void waitFinalization(Term term) throws Exception {
        waitFor("Billing finalization " + term.label, 75, () -> "SUCCESS".equals(stack.billingSql(
                "SELECT status FROM billing_finalization_runs WHERE term_id='" + term.id + "'")));
    }

    JsonNode call(String method, String path, String token, Object payload, int expected) throws Exception {
        return mutate(method, path, token, payload, expected, null, null);
    }

    private JsonNode mutate(String method, String path, String token, Object payload, int expected, String key, UUID correlation)
            throws Exception {
        var response = request(method, path, token, payload, key, correlation);
        assertEquals(expected, response.statusCode(), () -> method + " " + path + ": " + response.body());
        return response.body().isBlank() ? JSON.nullNode() : JSON.readTree(response.body());
    }

    HttpResponse<String> request(String method, String path, String token, Object payload, String key, UUID correlation)
            throws Exception {
        var headers = new LinkedHashMap<String, String>();
        if (key != null) headers.put("Idempotency-Key", key);
        if (correlation != null) headers.put("X-Correlation-ID", correlation.toString());
        if ("GET".equals(method)) headers.put("Origin", webOrigin.toString());
        return stack.request(method, path, token, payload == null ? null : JSON.writeValueAsString(payload), headers);
    }

    List<Probe> probes(Term term) {
        return List.of(new Probe("STUDENT", "/student", "/api/v1/me", studentTokens.getFirst()),
                new Probe("ACADEMIC_ADMIN", "/academic", "/api/v1/dashboard?termId=" + term.id, academic),
                new Probe("FINANCE_ADMIN", "/finance", "/api/v1/dashboard?termId=" + term.id, finance),
                new Probe("SYSTEM_ADMIN", "/system", "/api/v1/integrations/tasks", system));
    }

    JsonNode moodle(String mode) throws Exception {
        var args = new ArrayList<>(moodle.compose(ROOT));
        args.addAll(List.of("exec", "-T", "--user", "www-data", "-e", "SDU_PERF_RUN=" + tag,
                "-e", "SDU_PERF_MODE=" + mode, "web", "php"));
        return JSON.readTree(stack.run(args, Files.readString(ROOT.resolve("tests/performance/s5-moodle-fixture.php"))));
    }

    long externalStudent(int index) {
        return moodleSeed.required("users").required(index).asLong();
    }

    private void refreshAdminTokens() throws Exception {
        academic = stack.academicAdminToken();
        finance = stack.financeAdminToken();
        system = stack.systemAdminToken();
    }

    private void freshStudentTokens() throws Exception {
        studentTokens = parallel(studentNames.stream().map(name -> (Callable<String>) () -> stack.studentToken(name)).toList(), 8);
    }

    private static String adminName(String role, int index) {
        return "sdu-perf-" + role.toLowerCase(Locale.ROOT).replace('_', '-') + "-" + index;
    }

    static <T> List<T> parallel(List<Callable<T>> calls, int concurrency) throws Exception {
        try (var executor = Executors.newFixedThreadPool(concurrency)) {
            var futures = executor.invokeAll(calls, 180, TimeUnit.SECONDS);
            var values = new ArrayList<T>();
            for (var future : futures) values.add(future.get());
            return values;
        }
    }

    int webGet(String path) throws Exception {
        var response = webClient.send(HttpRequest.newBuilder(webOrigin.resolve(path)).timeout(Duration.ofSeconds(5)).build(),
                HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 200) assertTrue(response.body().contains("id=\"root\""));
        return response.statusCode();
    }

    private void startWeb() throws Exception {
        char[] password = Files.readString(runtime.resolve("runtime/KC_HTTPS_KEY_STORE_PASSWORD")).toCharArray();
        var tls = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(runtime.resolve("tls/https.p12"))) {
            tls.load(input, password);
        }
        Path key = Files.writeString(runtime.resolve("web-key.pem"), pem("PRIVATE KEY", tls.getKey("sdu", password).getEncoded()));
        Path cert = Files.writeString(runtime.resolve("web-cert.pem"), pem("CERTIFICATE", tls.getCertificate("sdu").getEncoded()));
        var trustStore = KeyStore.getInstance("PKCS12");
        trustStore.load(null, null);
        trustStore.setCertificateEntry("sdu", tls.getCertificate("sdu"));
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(trustStore);
        var context = SSLContext.getInstance("TLS");
        context.init(null, trust.getTrustManagers(), null);
        webClient = HttpClient.newBuilder().sslContext(context).connectTimeout(Duration.ofSeconds(2)).build();
        var vite = new ProcessBuilder("node", "node_modules/vite/bin/vite.js", "--host", "127.0.0.1", "--port",
                Integer.toString(webOrigin.getPort()), "--strictPort").directory(ROOT.resolve("apps/web").toFile())
                .redirectErrorStream(true).redirectOutput(evidence.resolve("web.log").toFile());
        vite.environment().putAll(Map.of("VITE_OIDC_ISSUER", stack.issuer(), "VITE_API_BASE_URL", stack.origin(),
                "SDU_WEB_TLS_KEY", key.toString(), "SDU_WEB_TLS_CERT", cert.toString()));
        web = vite.start();
        var lastFailure = new java.util.concurrent.atomic.AtomicReference<java.io.IOException>();
        try {
            waitFor("Vite HTTPS", 30, () -> {
                assertTrue(web.isAlive(), "Vite exited, see web.log");
                try {
                    return webGet("/") == 200;
                } catch (java.io.IOException notReady) {
                    lastFailure.set(notReady);
                    return false;
                }
            });
        } catch (AssertionError failure) {
            if (lastFailure.get() != null) failure.addSuppressed(lastFailure.get());
            throw failure;
        }
    }

    private static String pem(String label, byte[] bytes) {
        return "-----BEGIN " + label + "-----\n" + Base64.getMimeEncoder(64, new byte[]{'\n'})
                .encodeToString(bytes) + "\n-----END " + label + "-----\n";
    }

    void record(String name, Object value) throws Exception {
        JSON.writeValue(evidence.resolve(name).toFile(), value);
    }

    static UUID id(JsonNode response, String field) {
        return UUID.fromString(response.required(field).asString());
    }

    static void waitFor(String name, int seconds, BillingInboxFixture.Condition condition) throws Exception {
        RecoveryFixture.waitFor(name, Duration.ofSeconds(seconds), condition);
    }

    @Override
    public void close() throws Exception {
        try {
            if (web != null) {
                web.destroy();
                if (!web.waitFor(5, TimeUnit.SECONDS)) web.destroyForcibly();
            }
            if (webClient != null) webClient.close();
        } finally {
            stack.close();
        }
    }

    record Term(String label, UUID id, UUID section) {}
    record Probe(String role, String webPath, String apiPath, String token) {}
}
