package vn.sdu.infrastructure;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.erdtman.jcs.JsonCanonicalizer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class PrepareWorkerIT {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final JsonMapper JSON = new JsonMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private static final String TERMS = "/api/v1/admin/terms";
    private static final Pattern NETTY_PORT = Pattern.compile("Netty started on port ([1-9][0-9]*) \\(http\\)");
    private static PostgreSQLContainer<?> postgres;
    private static FoundationCompose foundation;
    private static Path passwords;
    private static Path identity;
    private static Application catalog;
    private static Application billing;
    private Application worker;

    @TempDir
    static Path directory;

    @BeforeAll
    static void start() throws Exception {
        passwords = Files.createDirectory(directory.resolve("db"));
        for (String owner : List.of("student", "catalog", "enrollment", "billing", "analytics", "integration",
                "legacy_accounting", "keycloak")) {
            for (String access : List.of("migration", "runtime")) {
                Files.writeString(passwords.resolve(owner + "_" + access), UUID.randomUUID().toString());
            }
        }
        postgres = new PostgreSQLContainer<>(LockedImages.postgres()).withDatabaseName("postgres")
                .withUsername("sdu_admin").withPassword(UUID.randomUUID().toString())
                .withCopyFileToContainer(MountableFile.forHostPath(ROOT.resolve("infra/sql/bootstrap.sh"), 0755),
                        "/docker-entrypoint-initdb.d/10-sdu-bootstrap.sh")
                .withCopyFileToContainer(MountableFile.forHostPath(passwords), "/run/secrets/sdu-db")
                .withEnv("SDU_DB_PASSWORD_DIR", "/run/secrets/sdu-db");
        postgres.start();
        for (String module : List.of("catalog", "billing")) {
            var migration = Flyway.configure().dataSource(jdbc(module), module + "_migration",
                    Files.readString(passwords.resolve(module + "_migration")))
                    .locations("filesystem:" + ROOT.resolve("services/" + module + "/src/main/resources/db/migration"))
                    .load();
            migration.migrate();
            migration.validate();
        }
        identity = Files.createDirectory(directory.resolve("foundation"));
        foundation = new FoundationCompose(identity);
        foundation.up();
        catalog = launch("catalog", null);
        billing = launch("billing", null);
    }

    @AfterEach
    void stopWorker() throws Exception {
        if (worker != null) {
            worker.close();
        }
    }

    @AfterAll
    static void stop() throws Exception {
        try {
            if (catalog != null) catalog.close();
        } finally {
            try {
                if (billing != null) billing.close();
            } finally {
                try {
                    if (postgres != null) postgres.stop();
                } finally {
                    if (foundation != null) foundation.close();
                }
            }
        }
    }

    @Test
    void crashAfterFreeze() throws Exception {
        var prepared = prepare();
        try (var gate = new BillingGate(prepared.termId(), 0)) {
            worker = launch("catalog", gate.origin());
            assertTrue(gate.called.await(10, TimeUnit.SECONDS), "Billing did not commit the freeze");
            var frozen = policy(prepared);
            assertEquals("FROZEN", frozen.required("status").asString());
            assertUnlocked(prepared);
            var claimed = job(prepared);
            assertEquals("PROCESSING", claimed.required("status").asString());
            assertEquals(0, events(prepared).size());
            worker.crash();
            gate.release.countDown();
            expire(prepared);
            worker = launch("catalog", gate.origin());

            var recovered = awaitJob(prepared, state("SUCCESS"));
            assertEquals(2, recovered.required("attempts").asInt());
            assertEquals(frozen, policy(prepared));
            var event = assertPrepared(prepared);
            assertEquals(frozen.required("fee_policy_id"), event.at("/data/feePolicy/feePolicyId"));
            var audits = rows("billing", """
                    SELECT COALESCE(jsonb_agg(to_jsonb(a)), '[]'::jsonb)::text FROM audit_records a
                    WHERE correlation_id = ?
                    """, prepared.trace());
            assertEquals(1, audits.size());
            assertEquals(foundation.issuer(), audits.get(0).required("actor_issuer").asString());
            var catalogToken = foundation.serviceToken("catalog", "billing.fee-policy.freeze");
            assertEquals(subject(catalogToken), audits.get(0).required("actor_subject").asString());
        }
    }

    @Test
    void expiredLeaseReclaimed() throws Exception {
        var prepared = prepare();
        update("""
                UPDATE preparation_jobs SET status = 'PROCESSING', claim_token = ?, attempts = 1,
                    lease_until = clock_timestamp() - interval '1 second' WHERE job_id = ?
                """, UUID.randomUUID(), prepared.jobId());
        worker = launch("catalog", billing.origin());
        assertEquals(2, awaitJob(prepared, state("SUCCESS")).required("attempts").asInt());
        assertPrepared(prepared);
    }

    @Test
    void staleClaimIgnored() throws Exception {
        var prepared = prepare();
        try (var gate = new BillingGate(prepared.termId(), 0)) {
            worker = launch("catalog", gate.origin());
            assertTrue(gate.called.await(10, TimeUnit.SECONDS), "No stale claimant reached Billing");
            expire(prepared);
            UUID newClaim = UUID.randomUUID();
            // Inject a second claim after the old lease expires and before the old call returns.
            update("""
                    UPDATE preparation_jobs SET claim_token = ?, attempts = attempts + 1,
                        lease_until = clock_timestamp() + interval '1 minute'
                    WHERE job_id = ? AND status = 'PROCESSING' AND lease_until <= clock_timestamp()
                    """, newClaim, prepared.jobId());
            gate.release.countDown();

            // The same scheduled worker must finish the stale iteration before processing the probe.
            var probe = prepare();
            awaitJob(probe, state("SUCCESS"));
            assertEquals(newClaim.toString(), job(prepared).required("claim_token").asString());
            assertEquals("PREPARING", term(prepared).required("preparation_status").asString());
            assertEquals(0, events(prepared).size());
            expire(prepared);
            assertEquals(3, awaitJob(prepared, state("SUCCESS")).required("attempts").asInt());
            assertPrepared(prepared);
        }
    }

    @Test
    void preparedEventAtomic() throws Exception {
        var prepared = prepare();
        execute("""
                ALTER TABLE outbox_events ADD CONSTRAINT reject_prepared_event CHECK (correlation_id <> '%s')
                """.formatted(prepared.trace()));
        execute("""
                ALTER TABLE audit_records ADD CONSTRAINT reject_prepared_audit
                    CHECK (correlation_id <> '%s' OR action <> 'TERM_PREPARE_WORKER' OR outcome <> 'SUCCESS')
                """.formatted(prepared.trace()));
        try {
            worker = launch("catalog", billing.origin());
            assertPendingAfterFailure(prepared, 1);
            execute("ALTER TABLE outbox_events DROP CONSTRAINT reject_prepared_event");
            assertPendingAfterFailure(prepared, 2);
        } finally {
            execute("ALTER TABLE IF EXISTS outbox_events DROP CONSTRAINT IF EXISTS reject_prepared_event");
            execute("ALTER TABLE audit_records DROP CONSTRAINT reject_prepared_audit");
        }
        awaitJob(prepared, state("SUCCESS"));
        assertPrepared(prepared);
    }

    @Test
    void explicitFailedRetryRetainsOrigin() throws Exception {
        var prepared = prepare();
        try (var gate = new BillingGate(prepared.termId(), 403)) {
            worker = launch("catalog", gate.origin());
            var failed = awaitJob(prepared, state("FAILED"));
            assertEquals("FORBIDDEN", failed.required("last_error_code").asString());
            var failure = audits(prepared).get(1);
            assertEquals("FORBIDDEN", failure.required("reason").asString());
            assertEquals("catalog-preparation-worker", failure.required("actor_subject").asString());
            var original = audits(prepared).get(0);
            assertEquals(prepared.actor(), original.required("actor_subject").asString());
            assertEquals(prepared.trace().toString(), original.required("correlation_id").asString());

            UUID retryTrace = UUID.randomUUID();
            var retry = call(catalog.origin(), "POST", TERMS + "/" + prepared.termId() + "/prepare",
                    foundation.academicAdminToken(), retryTrace, "{}");
            assertEquals(prepared.jobId().toString(), expect(retry, 202).required("jobId").asString());
            awaitJob(prepared, state("SUCCESS"));
            assertEquals(original, audits(prepared).get(0));
            var all = audits(prepared);
            assertEquals(4, all.size());
            var auditedRetry = all.get(2);
            assertEquals("TERM_PREPARE_RETRY", auditedRetry.required("action").asString());
            assertEquals(prepared.actor(), auditedRetry.required("actor_subject").asString());
            assertEquals(prepared.trace().toString(), auditedRetry.required("correlation_id").asString());
            assertEquals(retryTrace.toString(), auditedRetry.at("/metadata/requestCorrelationId").asString());
            assertEquals(prepared.actor(), auditedRetry.at("/metadata/originalActorSubject").asString());
            assertPrepared(prepared);
        }
    }

    @Test
    void transientFreezeFailureRetriesSameJob() throws Exception {
        var prepared = prepare();
        try (var gate = new BillingGate(prepared.termId(), 503)) {
            worker = launch("catalog", gate.origin());
            var retrying = awaitJob(prepared, state("RETRYING"));
            assertEquals("DEPENDENCY_UNAVAILABLE", retrying.required("last_error_code").asString());
            assertEquals(prepared.jobId().toString(), retrying.required("job_id").asString());
            assertEquals("DEPENDENCY_UNAVAILABLE", audits(prepared).get(1).required("reason").asString());
            assertEquals(2, awaitJob(prepared, state("SUCCESS")).required("attempts").asInt());
            assertPrepared(prepared);
        }
    }

    private void assertPendingAfterFailure(Prepared prepared, int minimumAttempts) throws Exception {
        var retry = awaitJob(prepared, row -> state("RETRYING").test(row)
                && row.required("attempts").asInt() >= minimumAttempts);
        assertEquals("INTERNAL_ERROR", retry.required("last_error_code").asString());
        assertEquals("PREPARING", term(prepared).required("preparation_status").asString());
        assertTrue(term(prepared).required("fee_policy_id").isNull());
        assertTrue(events(prepared).isEmpty());
        assertEquals("FROZEN", policy(prepared).required("status").asString());
    }

    private JsonNode assertPrepared(Prepared prepared) throws Exception {
        var term = term(prepared);
        assertEquals("PREPARED", term.required("preparation_status").asString());
        var outbox = events(prepared);
        assertEquals(1, outbox.size());
        var row = outbox.get(0);
        assertEquals("PENDING", row.required("status").asString());
        assertEquals("university.catalog.term-prepared.v1", row.required("routing_key").asString());
        var event = row.required("payload");
        String body = event.toString();
        var schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                .getSchema(Files.readString(ROOT.resolve("contracts/json-schema/term-registration-prepared-v1.json")),
                        InputFormat.JSON);
        var issues = schema.validate(body, InputFormat.JSON, context -> context.executionConfig(
                config -> config.formatAssertionsEnabled(true)));
        assertTrue(issues.isEmpty(), issues::toString);
        assertEquals(term.required("version"), event.required("aggregateVersion"));
        assertEquals(prepared.trace().toString(), event.required("correlationId").asString());
        assertEquals(term.required("manifest_hash"), event.at("/data/manifestHash"));
        assertEquals(term.at("/manifest_payload/expectedSections"), event.at("/data/expectedSections"));
        assertEquals(term.required("fee_policy_id"), event.at("/data/feePolicy/feePolicyId"));
        var canonical = new JsonCanonicalizer(body).getEncodedUTF8();
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical)),
                row.required("payload_hash").asString());
        var audit = audits(prepared);
        var success = audit.get(audit.size() - 1);
        assertEquals("TERM_PREPARE_WORKER", success.required("action").asString());
        assertEquals("SUCCESS", success.required("outcome").asString());
        assertEquals("urn:sdu:catalog", success.required("actor_issuer").asString());
        assertEquals("catalog-preparation-worker", success.required("actor_subject").asString());
        assertEquals(prepared.jobId().toString(), success.at("/metadata/jobId").asString());
        return event;
    }

    private static Prepared prepare() throws Exception {
        String admin = foundation.academicAdminToken();
        URI origin = catalog.origin();
        UUID term = id(expect(call(origin, "POST", TERMS, admin, null, """
                {"code":"%s","name":"Term","registrationOpenAt":"2027-01-01T00:00:00Z",
                  "registrationCloseAt":"2027-01-02T00:00:00Z","paymentDueAt":"2027-01-03T00:00:00Z"}
                """.formatted(UUID.randomUUID())), 201), "termId");
        UUID course = id(expect(call(origin, "POST", "/api/v1/admin/courses", admin, null, """
                {"code":"%s","name":"Course","defaultCredits":3}
                """.formatted(UUID.randomUUID())), 201), "courseId");
        String sections = "/api/v1/admin/sections";
        UUID section = id(expect(call(origin, "POST", sections, admin, null, """
                {"termId":"%s","courseId":"%s","sectionCode":"A","capacity":30,"credits":3,
                 "scheduleSlots":[{"dayOfWeek":1,"startTime":"08:00:00","endTime":"10:00:00"}]}
                """.formatted(term, course)), 201), "sectionId");
        expect(call(origin, "POST", sections + "/" + section + "/publish", admin, null, "{}"), 200);
        UUID trace = UUID.randomUUID();
        UUID job = id(expect(call(origin, "POST", TERMS + "/" + term + "/prepare", admin, trace, "{}"), 202), "jobId");
        return new Prepared(term, job, trace, subject(admin));
    }

    private static void assertUnlocked(Prepared prepared) throws Exception {
        try (var db = db("catalog")) {
            db.setAutoCommit(false);
            for (String sql : List.of("SELECT 1 FROM terms WHERE term_id = ? FOR UPDATE NOWAIT",
                    "SELECT 1 FROM preparation_jobs WHERE term_id = ? FOR UPDATE NOWAIT")) {
                try (var lock = db.prepareStatement(sql)) {
                    lock.setObject(1, prepared.termId());
                    try (var rows = lock.executeQuery()) {
                        assertTrue(rows.next());
                    }
                }
            }
            db.rollback();
        }
    }

    private static void expire(Prepared prepared) throws Exception {
        update("""
                UPDATE preparation_jobs SET lease_until = clock_timestamp() - interval '1 second'
                WHERE job_id = ? AND status = 'PROCESSING'
                """, prepared.jobId());
    }

    private static JsonNode awaitJob(Prepared prepared, Predicate<JsonNode> condition) throws Exception {
        var deadline = Instant.now().plusSeconds(12);
        JsonNode row;
        do {
            row = job(prepared);
            if (condition.test(row)) return row;
            Thread.sleep(50);
        } while (Instant.now().isBefore(deadline));
        throw new AssertionError("Job did not reach expected state: " + row);
    }

    private static Predicate<JsonNode> state(String status) {
        return row -> status.equals(row.required("status").asString());
    }

    private static JsonNode job(Prepared prepared) throws Exception {
        return rows("catalog", "SELECT to_jsonb(j)::text FROM preparation_jobs j WHERE job_id = ?", prepared.jobId());
    }

    private static JsonNode term(Prepared prepared) throws Exception {
        return rows("catalog", "SELECT to_jsonb(t)::text FROM terms t WHERE term_id = ?", prepared.termId());
    }

    private static JsonNode policy(Prepared prepared) throws Exception {
        return rows("billing", "SELECT to_jsonb(p)::text FROM term_fee_policies p WHERE term_id = ?", prepared.termId());
    }

    private static JsonNode audits(Prepared prepared) throws Exception {
        return rows("catalog", """
                SELECT COALESCE(jsonb_agg(to_jsonb(a) ORDER BY created_at), '[]'::jsonb)::text
                FROM audit_records a WHERE correlation_id = ?
                """, prepared.trace());
    }

    private static JsonNode events(Prepared prepared) throws Exception {
        return rows("catalog", """
                SELECT COALESCE(jsonb_agg(to_jsonb(e)), '[]'::jsonb)::text FROM outbox_events e WHERE aggregate_id = ?
                """, prepared.termId());
    }

    private static JsonNode rows(String owner, String query, UUID id) throws Exception {
        try (var connection = db(owner); var statement = connection.prepareStatement(query)) {
            statement.setObject(1, id);
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                return JSON.readTree(rows.getString(1));
            }
        }
    }

    private static void update(String sql, Object... args) throws Exception {
        try (var connection = db("catalog"); var update = connection.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) update.setObject(i + 1, args[i]);
            assertEquals(1, update.executeUpdate());
        }
    }

    private static void execute(String sql) throws Exception {
        try (var connection = db("catalog"); var ddl = connection.createStatement()) {
            ddl.execute(sql);
        }
    }

    private static Connection db(String owner) throws Exception {
        return DriverManager.getConnection(jdbc(owner), owner + "_migration",
                Files.readString(passwords.resolve(owner + "_migration")));
    }

    private static String jdbc(String owner) {
        return "jdbc:postgresql://%s:%d/%s_db".formatted(postgres.getHost(), postgres.getMappedPort(5432), owner);
    }

    private static Application launch(String module, URI billingEndpoint) throws Exception {
        var jar = ROOT.resolve("services/" + module + "/target/" + module + "-service-0.1.0-SNAPSHOT.jar");
        var log = Files.createTempFile(directory, module + "-", ".log");
        // Let the child bind its own ephemeral port and report it after the bind succeeds.
        var command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", jar.toString(), "--server.port=0",
                "--logging.level.org.springframework.boot.reactor.netty.NettyWebServer=INFO")
                .redirectErrorStream(true).redirectOutput(log.toFile());
        var env = command.environment();
        String prefix = "SDU_" + module.toUpperCase(java.util.Locale.ROOT) + "_";
        String issuer = foundation.issuer();
        env.put(prefix + "JDBC_URL", jdbc(module));
        env.put(prefix + "DB_PASSWORD_FILE", passwords.resolve(module + "_runtime").toString());
        env.put(prefix + "ISSUER", issuer);
        env.put(prefix + "JWKS_URI", issuer + "/protocol/openid-connect/certs");
        env.put(prefix + "ISSUER_CA", identity.resolve("tls/issuer-ca.pem").toUri().toString());
        if ("catalog".equals(module)) {
            env.put("SDU_CATALOG_PREPARATION_WORKER_ENABLED", Boolean.toString(billingEndpoint != null));
            if (billingEndpoint != null) {
                env.put("SDU_CATALOG_BILLING_BASE_URL", billingEndpoint.toString());
                env.put("SDU_CATALOG_CLIENT_SECRET_FILE", identity.resolve("migration/SDU_CATALOG_CLIENT_SECRET").toString());
            }
        }
        var process = command.start();
        try {
            var deadline = Instant.now().plusSeconds(20);
            URI origin = null;
            while (process.isAlive() && Instant.now().isBefore(deadline)) {
                if (origin == null) {
                    var boundPort = NETTY_PORT.matcher(Files.readString(log));
                    if (boundPort.find()) origin = URI.create("http://localhost:" + boundPort.group(1));
                }
                if (origin != null) {
                    try {
                        if (call(origin, "GET", "/actuator/health/liveness", null, null, null).statusCode() == 200) {
                            return new Application(origin, process);
                        }
                    } catch (java.io.IOException notListening) {
                        // Wait for the real service to answer on its bound port.
                    }
                }
                Thread.sleep(100);
            }
            throw new AssertionError("Application did not start: " + Files.readString(log));
        } catch (Exception | Error failure) {
            try {
                stopProcess(process);
            } catch (Exception | Error cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    private static void stopProcess(Process process) throws InterruptedException {
        process.destroy();
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            assertTrue(process.waitFor(5, TimeUnit.SECONDS));
        }
    }

    private static HttpResponse<String> call(URI base, String method, String path, String token, UUID trace, String body)
            throws Exception {
        var request = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(8));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (trace != null) request.header("X-Correlation-Id", trace.toString());
        if (body != null) request.header("Content-Type", "application/json");
        return HTTP.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode expect(HttpResponse<String> response, int code) {
        assertEquals(code, response.statusCode(), response.body());
        return JSON.readTree(response.body());
    }

    private static UUID id(JsonNode node, String field) {
        return UUID.fromString(node.required(field).asString());
    }

    private static String subject(String token) {
        return JSON.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1])).required("sub").asString();
    }

    private record Prepared(UUID termId, UUID jobId, UUID trace, String actor) {}

    private record Application(URI origin, Process process) implements AutoCloseable {
        void crash() throws Exception {
            process.destroyForcibly();
            assertTrue(process.waitFor(5, TimeUnit.SECONDS));
        }

        @Override
        public void close() throws Exception {
            stopProcess(process);
        }
    }

    private static final class BillingGate implements AutoCloseable {
        private final HttpServer server;
        private final java.util.concurrent.ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        private final AtomicBoolean first = new AtomicBoolean(true);
        final CountDownLatch called = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        BillingGate(UUID term, int forcedStatus) throws Exception {
            server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.setExecutor(executor);
            server.createContext("/", request -> {
                try (request) {
                    String path = request.getRequestURI().getPath();
                    boolean intercept = path.contains(term.toString()) && first.compareAndSet(true, false);
                    if (intercept && forcedStatus != 0) {
                        request.sendResponseHeaders(forcedStatus, -1);
                        return;
                    }
                    var headers = request.getRequestHeaders();
                    var authorization = headers.getFirst("Authorization");
                    var result = call(billing.origin(), "POST", path, authorization.substring("Bearer ".length()),
                            UUID.fromString(headers.getFirst("X-Correlation-Id")),
                            new String(request.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                    if (intercept) {
                        called.countDown();
                        if (!release.await(10, TimeUnit.SECONDS)) return;
                    }
                    var body = result.body().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    request.getResponseHeaders().set("Content-Type", "application/json");
                    request.sendResponseHeaders(result.statusCode(), body.length);
                    request.getResponseBody().write(body);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (Exception failed) {
                    throw new java.io.IOException("Billing test proxy failed", failed);
                }
            });
            server.start();
        }

        URI origin() {
            return URI.create("http://localhost:" + server.getAddress().getPort());
        }

        @Override
        public void close() {
            release.countDown();
            server.stop(0);
            executor.close();
        }
    }
}
