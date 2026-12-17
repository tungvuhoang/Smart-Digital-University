package vn.sdu.infrastructure;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class RecoveryFixture implements AutoCloseable {
    static final List<String> OWNERS = List.of("student", "catalog", "enrollment", "billing", "integration",
            "analytics", "legacy_accounting", "keycloak");
    static final List<String> PRODUCERS = List.of("student", "catalog", "enrollment", "billing", "integration");
    static final String ANALYTICS_QUEUE = "sdu.analytics.events.v1";
    private static final String TERMS = "/api/v1/admin/terms";
    private static final String SECTIONS = "/api/v1/admin/sections";
    private static final String REGISTRATIONS = "/api/v1/registrations";
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root")).toAbsolutePath().normalize();
    private static final JsonMapper JSON = JsonMapper.shared();
    private final Path runtime;
    final Path evidence;
    final FoundationCompose source;
    final UUID checkpointId = UUID.randomUUID();
    private final List<String> files = new ArrayList<>();
    private final MoodleRuntimeAcceptance.Runtime moodle;
    private String academic;
    private String finance;
    private String system;
    private String student;
    private String issuer;
    private String operator;
    UUID closedTerm;
    UUID openTerm;
    UUID invoice;
    UUID payment;
    String paymentKey;
    String financeSubject;
    String cohort;
    HttpResponse<String> originalPayment;
    HttpResponse<String> originalRegistration;
    String registrationKey;
    String registrationBody;

    RecoveryFixture(Path runtime, Path evidence) throws Exception {
        this.runtime = Files.createDirectory(runtime);
        this.evidence = evidence;
        var target = MoodleTestTarget.configured();
        assertTrue(target.network().startsWith("sdu-s5-") && !target.network().startsWith("sdu-s5-a-"),
                "Select a dedicated recovery Moodle fixture outside the accepted S3 and Batch A projects");
        var labels = JSON.readTree(runDocker(List.of("network", "inspect", "--format", "{{json .Labels}}", target.network())));
        assertEquals(target.network().replaceFirst("_frontend$", ""), labels.required("com.docker.compose.project").asString());
        moodle = new MoodleRuntimeAcceptance.Runtime();
        source = new FoundationCompose(runtime, null, true, true, null, true);
        String scope = "label=com.docker.compose.project=" + source.project();
        assertTrue(source.run(List.of("docker", "ps", "-aq", "--filter", scope)).isBlank());
        assertTrue(source.run(List.of("docker", "volume", "ls", "-q", "--filter", scope)).isBlank());
        assertTrue(source.run(List.of("docker", "network", "ls", "-q", "--filter", scope)).isBlank());
    }

    RecoveryCheckpoint.Manifest checkpoint() throws Exception {
        source.upSystem(checkpointId.toString());
        source.assertPrivate("postgres", 5432);
        source.assertPrivate("rabbitmq", 5672);
        source.assertPrivate("rabbitmq", 15672);
        source.assertPrivate("legacy-accounting-soap", 8080);
        academic = source.academicAdminToken();
        finance = source.financeAdminToken();
        system = source.systemAdminToken();
        student = source.studentToken();
        issuer = source.issuer();
        operator = principal(system).required("sub").asString();
        financeSubject = principal(finance).required("sub").asString();

        UUID studentId = id(call("GET", "/api/v1/me", student, null, 200), "studentId");
        source.verifyMapping("STUDENT", studentId, moodle.fixtureUser(), system);
        var first = openSection(Duration.ofHours(1));
        openTerm = first.term();
        source.verifyMapping("SECTION", first.section(), moodle.fixtureCourse(), system);
        UUID cancelled = register(first);
        call("DELETE", REGISTRATIONS + "/" + cancelled, student, null, 204);
        registrationKey = "recovery-registration-" + checkpointId;
        registrationBody = JSON.writeValueAsString(Map.of("sectionId", first.section()));
        originalRegistration = register(registrationKey, registrationBody);
        UUID active = id(JSON.readTree(originalRegistration.body()), "registrationId");
        waitFor("the latest Moodle membership", Duration.ofSeconds(70), () -> "t".equals(source.ownerSql("integration", """
                SELECT EXISTS (SELECT FROM integration_tasks WHERE aggregate_id='%s' AND status='SUCCESS')
                """.formatted(active))) && moodle.enrolled(moodle.fixtureCourse()));
        waitFor("open-term draft invoice", Duration.ofSeconds(45), () -> "DRAFT".equals(source.billingSql(
                "SELECT status FROM invoices WHERE term_id='" + openTerm + "'")));

        var second = openSection(Duration.ofSeconds(45));
        closedTerm = second.term();
        source.verifyMapping("SECTION", second.section(), source.moodleFixture().required("courses").required(1).asLong(), system);
        register(second);
        waitFor("actual closed Enrollment term", Duration.ofSeconds(75), () -> "CLOSED".equals(source.enrollmentSql(
                "SELECT lifecycle_status FROM enrollment_terms WHERE term_id='" + closedTerm + "'")));
        waitFor("Billing saw the closing event", Duration.ofSeconds(45), () -> "CLOSED".equals(source.billingSql(
                "SELECT registration_status FROM billing_term_state WHERE term_id='" + closedTerm + "'")));
        call("POST", TERMS + "/" + closedTerm + "/finalize-invoices", finance, Map.of(), 202);
        waitFor("issued invoice and linked original LOW_CREDITS effects", Duration.ofSeconds(75),
                () -> "ISSUED".equals(source.billingSql("SELECT status FROM invoices WHERE term_id='" + closedTerm + "'"))
                        && "t".equals(source.ownerSql("analytics", """
                            SELECT EXISTS (SELECT FROM alerts WHERE term_id='%s' AND rule_code='LOW_CREDITS')
                            """.formatted(closedTerm))));
        invoice = UUID.fromString(source.billingSql("SELECT invoice_id FROM invoices WHERE term_id='" + closedTerm + "'"));
        cohort = cohort(source);
        assertTrue(cohort.contains(closedTerm.toString()), "Checkpoint includes the original committed cohort");
        record("analytics-cohort-original.csv", cohort);

        blockGateway();
        source.stop("billing-service");
        assertIdle("billing");
        assertEquals("0", source.billingSql("SELECT count(*) FROM payments"));
        record("billing-before-payment.json", source.billingSql("""
                SELECT jsonb_build_object('cut',clock_timestamp(),'invoice',to_jsonb(i))
                FROM invoices i WHERE invoice_id='%s' AND status='ISSUED'
                """.formatted(invoice)));
        dump("billing", "billing-before-payment");
        source.start("billing-service");
        source.start("gateway");
        recordPayment();

        waitFor("confirmed producer archives", Duration.ofSeconds(60), this::published);
        waitFor("no deliveries before creating the durable control", Duration.ofSeconds(45), () ->
                queueLine().equals(ANALYTICS_QUEUE + "\t0\t0"));
        source.stop("analytics-service");
        source.stop("camel-esb");
        assertEquals("0", source.ownerSql("integration", "SELECT count(*) FROM integration_tasks WHERE status='PROCESSING'"));

        String durable = seedStatus("sdu-test-student-002", "INACTIVE");
        waitFor("confirmed Student event pending Analytics delivery", Duration.ofSeconds(45), () ->
                "PUBLISHED".equals(studentEventState(durable)) && queueLine().equals(ANALYTICS_QUEUE + "\t1\t0"));
        assertEquals("0", source.ownerSql("analytics", "SELECT count(*) FROM inbox_events WHERE event_id='" + durable + "'"));
        Instant archiveBoundary = databaseClock();
        blockGateway();
        source.stop("rabbitmq");
        String pending = seedStatus("sdu-test-student-003", "INACTIVE");
        source.command("stop", "student-service", "catalog-service", "enrollment-service", "billing-service",
                "keycloak", "legacy-accounting-soap");
        assertEquals("postgres", source.command("ps", "--status", "running", "--services").strip());
        assertTrue(List.of("PENDING", "PUBLISHING").contains(studentEventState(pending)));
        for (String owner : OWNERS) assertIdle(owner);

        Instant cut = databaseClock();
        record("analytics-cohort.csv", cohort(source));
        assertEquals(cohort, Files.readString(evidence.resolve("analytics-cohort.csv")));
        captureArchives(archiveBoundary);
        for (String owner : OWNERS) {
            captureOwner(owner);
            dump(owner, owner + "_db");
        }
        record("moodle-read-back.json", JSON.writeValueAsString(Map.of("site", moodle.origin().toString(),
                "firstCourse", moodle.fixtureCourse(), "firstCourseEnrolled", moodle.enrolled(moodle.fixtureCourse()),
                "fixture", source.moodleFixture())));
        assertTrue(moodle.enrolled(moodle.fixtureCourse()));
        captureBroker();
        record("checkpoint.json", JSON.writeValueAsString(Map.of("checkpointId", checkpointId, "project", source.project(),
                "issuer", issuer, "operatorSubject", operator, "operatorRole", "SYSTEM_ADMIN", "closedTerm", closedTerm,
                "openTerm", openTerm, "fixture", "synthetic", "gateway", source.origin(), "archiveCut", archiveBoundary.toString())));
        record("image-lock.env", Files.readString(ROOT.resolve("infra/images.lock.env")));
        return RecoveryCheckpoint.seal(evidence, cut, archiveBoundary, durable, pending, OWNERS, files);
    }

    private void recordPayment() throws Exception {
        paymentKey = "recovery-" + checkpointId;
        originalPayment = source.request("POST", paymentPath(), finance, "{}", Map.of("Idempotency-Key", paymentKey));
        assertEquals(201, originalPayment.statusCode(), originalPayment::body);
        payment = id(JSON.readTree(originalPayment.body()), "paymentId");
        waitFor("ledger posting and Integration acknowledgement", Duration.ofSeconds(75), () -> "t".equals(
                source.ownerSql("integration", """
                        SELECT EXISTS (SELECT FROM integration_tasks WHERE target='ACCOUNTING'
                            AND aggregate_id='%s' AND resource_key='%s' AND status='SUCCESS')
                        """.formatted(invoice, payment))));
        assertEquals("PAID", source.billingSql("SELECT status FROM invoices WHERE invoice_id='" + invoice + "'"));
        var posted = JSON.readTree(ledger(source));
        var response = JSON.readTree(originalPayment.body());
        assertEquals(invoice.toString(), posted.required("invoice_id").asString());
        assertEquals(payment.toString(), posted.required("payment_id").asString());
        assertEquals(response.required("amountVnd").asLong(), posted.required("amount_vnd").asLong());
        assertFalse(posted.required("accepted_reference").asString().isBlank());
        record("payment-posted.json", JSON.writeValueAsString(Map.of("originalResponse", response,
                "originalStatus", originalPayment.statusCode(), "acceptance", posted,
                "idempotencyKey", paymentKey, "financeSubject", financeSubject)));
        String ownerEvidence = billingPaymentEvidence(source);
        var bundle = JSON.readTree(ownerEvidence);
        assertEquals(payment.toString(), bundle.at("/event/payload/data/paymentId").asString());
        assertEquals(payment.toString(), bundle.at("/idempotency/resource_id").asString());
        assertTrue(bundle.required("audit").valueStream().anyMatch(row ->
                "SIMULATE_PAYMENT".equals(row.required("action").asString()) &&
                        "SUCCESS".equals(row.required("outcome").asString())));
        record("billing-payment-owner.json", ownerEvidence);
        record("payment-read-back.xml", soapStatus(source));
    }

    String billingPaymentEvidence(FoundationCompose stack) throws Exception {
        return stack.billingSql("""
                SELECT jsonb_build_object('payment', to_jsonb(p), 'invoice', to_jsonb(i),
                    'idempotency', (SELECT to_jsonb(r) FROM idempotency_requests r WHERE resource_id=p.payment_id),
                    'event', (SELECT to_jsonb(o) FROM outbox_events o WHERE aggregate_id=i.invoice_id
                        AND event_type='PaymentRecorded.v1'),
                    'audit', (SELECT jsonb_agg(to_jsonb(a) ORDER BY audit_id) FROM audit_records a
                        WHERE resource_id IN (p.payment_id, i.invoice_id)))
                FROM payments p JOIN invoices i USING (invoice_id) WHERE payment_id='%s'
                """.formatted(payment));
    }

    String ledger(FoundationCompose stack) throws Exception {
        return stack.ownerSql("legacy_accounting", "SELECT to_jsonb(l) FROM ledger_records l WHERE payment_id='" + payment + "'");
    }

    String soapStatus(FoundationCompose stack) throws Exception {
        return soapStatus(stack, payment, invoice);
    }

    static String soapStatus(FoundationCompose stack, UUID payment, UUID invoice) throws Exception {
        String body = Base64.getEncoder().encodeToString(AccountingSimulatorFixture.status(payment)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String result = stack.commandWithInput("""
                body="$(printf '%s' "$1" | base64 -d)"
                auth="$(printf 'integration:%s' "$(cat /run/secrets/soap-password)" | base64 -w0)"
                exec 3<>/dev/tcp/127.0.0.1/8080
                printf 'POST /ws/accounting HTTP/1.0\r\nHost: localhost\r\nAuthorization: Basic %s\r\nContent-Type: text/xml; charset=UTF-8\r\nSOAPAction: "urn:sdu:legacy:accounting:v1/GetPaymentStatus"\r\nContent-Length: %d\r\n\r\n%s' "$auth" "${#body}" "$body" >&3
                cat <&3
                """, "exec", "-T", "legacy-accounting-soap", "/bin/bash", "-es", "--", body);
        String[] response = result.split("\\r?\\n\\r?\\n", 2);
        assertTrue(response[0].matches("(?s)HTTP/1\\.[01] 200 .*"), "Accounting status request did not return HTTP 200");
        assertTrue(response[1].contains(payment.toString()) && response[1].contains(invoice.toString())
                && response[1].contains("POSTED"), "Accounting returned the original POSTED payment");
        return response[1];
    }

    String paymentPath() {
        return "/api/v1/invoices/" + invoice + "/simulate-payment";
    }

    private Term openSection(Duration openFor) throws Exception {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        UUID term = id(call("POST", TERMS, academic, Map.of("code", UUID.randomUUID(), "name", "Recovery term",
                "registrationOpenAt", now.minusSeconds(30).toString(), "registrationCloseAt", now.plus(openFor).toString(),
                "paymentDueAt", now.plus(openFor).plusSeconds(3600).toString()), 201), "termId");
        call("PUT", TERMS + "/" + term + "/fee-policy", finance, Map.of("unitPriceVnd", 480000, "currency", "VND"), 201);
        UUID course = id(call("POST", "/api/v1/admin/courses", academic, Map.of("code", UUID.randomUUID(),
                "name", "Recovery course", "defaultCredits", 3), 201), "courseId");
        UUID section = id(call("POST", SECTIONS, academic, Map.of("termId", term, "courseId", course,
                "sectionCode", "A", "capacity", 10, "credits", 3,
                "scheduleSlots", List.of(Map.of("dayOfWeek", 1, "startTime", "08:00:00", "endTime", "10:00:00"))),
                201), "sectionId");
        call("POST", SECTIONS + "/" + section + "/publish", academic, Map.of(), 200);
        call("POST", TERMS + "/" + term + "/prepare", academic, Map.of(), 202);
        waitFor("prepared term " + term, Duration.ofSeconds(65), () -> "READY".equals(call("GET",
                TERMS + "/" + term + "/registration-status", academic, null, 200).path("registrationStatus").asString()));
        call("POST", TERMS + "/" + term + "/open", academic, Map.of(), 200);
        return new Term(term, section);
    }

    private UUID register(Term term) throws Exception {
        var response = register(UUID.randomUUID().toString(), JSON.writeValueAsString(Map.of("sectionId", term.section())));
        return id(JSON.readTree(response.body()), "registrationId");
    }

    private HttpResponse<String> register(String key, String body) throws Exception {
        var response = source.request("POST", REGISTRATIONS, student, body, Map.of("Idempotency-Key", key));
        assertEquals(201, response.statusCode(), response::body);
        return response;
    }

    private JsonNode call(String method, String path, String token, Object payload, int expected) throws Exception {
        var response = source.request(method, path, token, payload == null ? null : JSON.writeValueAsString(payload), Map.of());
        assertEquals(expected, response.statusCode(), () -> method + " " + path + ": " + response.body());
        return response.body().isBlank() ? JSON.nullNode() : JSON.readTree(response.body());
    }

    private void blockGateway() throws Exception {
        source.stop("gateway");
        assertThrows(IOException.class, () -> source.request("POST", REGISTRATIONS, student, "{}", Map.of()));
    }

    private void assertIdle(String owner) throws Exception {
        assertEquals("0", source.ownerSql(owner, """
                SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND pid<>pg_backend_pid()
                """), "Active sessions in " + owner);
    }

    private String seedStatus(String username, String status) throws Exception {
        var realm = JSON.readTree(ROOT.resolve("infra/keycloak/sdu-realm.json").toFile());
        var user = (ObjectNode) realm.required("users").valueStream()
                .filter(entry -> username.equals(entry.required("username").asString())).findFirst().orElseThrow();
        ((ObjectNode) user.required("attributes")).putArray("sdu.fixture.status").add(status);
        UUID studentId = UUID.fromString(user.at("/attributes/sdu.fixture.studentId/0").asString());
        Path manifest = runtime.resolve("seed-" + studentId + ".json");
        JSON.writeValue(manifest.toFile(), Map.of("realm", "sdu", "users", List.of(user)));
        source.command("run", "--rm", "--no-deps", "-T", "-v", manifest.toString().replace('\\', '/') + ":/seed.json:ro",
                "-e", "SDU_STUDENT_SEED_ACTOR_ISSUER=" + issuer, "-e", "SDU_STUDENT_SEED_ACTOR_SUBJECT=" + operator,
                "student-service", "java", "-jar", "/opt/sdu/service.jar", "seed", "/seed.json");
        return UUID.fromString(source.ownerSql("student", """
                SELECT event_id FROM outbox_events WHERE aggregate_id='%s' AND aggregate_version=2
                """.formatted(studentId))).toString();
    }

    private boolean published() throws Exception {
        for (String producer : PRODUCERS) {
            if (!"0".equals(source.ownerSql(producer, "SELECT count(*) FROM outbox_events WHERE status<>'PUBLISHED'"))) {
                return false;
            }
        }
        return true;
    }

    private String studentEventState(String event) throws Exception {
        return source.ownerSql("student", "SELECT status FROM outbox_events WHERE event_id='" + event + "'");
    }

    private Instant databaseClock() throws Exception {
        return Instant.parse(source.ownerSql("student", """
                SELECT to_char(clock_timestamp() AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
                """));
    }

    private String queueLine() throws Exception {
        return source.command("exec", "-T", "rabbitmq", "rabbitmqctl", "-q", "list_queues", "-p", "sdu", "name",
                "messages_ready", "messages_unacknowledged").lines().filter(line -> line.startsWith(ANALYTICS_QUEUE + "\t"))
                .findFirst().orElseThrow();
    }

    private void captureOwner(String owner) throws Exception {
        String history = owner.equals("keycloak")
                ? "SELECT jsonb_agg(to_jsonb(h) ORDER BY orderexecuted) FROM databasechangelog h"
                : "SELECT jsonb_agg(to_jsonb(h) ORDER BY installed_rank) FROM flyway_schema_history h";
        String inventory = source.ownerSql(owner, """
                SELECT jsonb_build_object('database', current_database(), 'migrationRole', current_user,
                    'clock', clock_timestamp(), 'postgresVersion', current_setting('server_version'),
                    'owner', pg_get_userbyid(datdba), 'dbAcl', datacl,
                    'schemaAcl', (SELECT nspacl FROM pg_namespace WHERE nspname='public'),
                    'tableGrants', (SELECT jsonb_agg(to_jsonb(g) ORDER BY table_name,grantee,privilege_type)
                        FROM information_schema.role_table_grants g WHERE table_schema='public'),
                    'schemaHistory', (%s))
                FROM pg_database WHERE datname=current_database()
                """.formatted(history));
        var result = JSON.readTree(inventory);
        assertEquals(owner + "_db", result.required("database").asString());
        assertEquals(owner + "_migration", result.required("owner").asString());
        assertFalse(result.required("schemaHistory").isNull());
        record(owner + "-owner.json", inventory);
        if (List.of("catalog", "enrollment", "billing", "integration", "analytics").contains(owner)) {
            record(owner + "-inbox.jsonl", source.ownerSql(owner, "SELECT to_jsonb(i) FROM inbox_events i ORDER BY event_id"));
        }
        if (owner.equals("keycloak")) {
            record("realm-identity.json", source.ownerSql(owner, """
                    SELECT jsonb_build_object('id', r.id, 'realm', r.name,
                        'clients', (SELECT jsonb_agg(client_id ORDER BY client_id) FROM client WHERE realm_id=r.id),
                        'subjects', (SELECT jsonb_agg(id ORDER BY id) FROM user_entity WHERE realm_id=r.id))
                    FROM realm r WHERE r.name='sdu'
                    """));
        }
    }

    private void captureArchives(Instant archiveBoundary) throws Exception {
        for (String producer : PRODUCERS) {
            record(producer + "-archive.jsonl", source.ownerScript(producer,
                    ROOT.resolve("docs/runbooks/analytics-archive-export.sql"), Map.of("boundary", archiveBoundary.toString())));
            record(producer + "-outbox.jsonl", source.ownerSql(producer, """
                    SELECT jsonb_build_object('eventId',event_id,'status',status,'hash',payload_hash,'routingKey',routing_key,
                        'createdAt',created_at,'publishedAt',published_at) FROM outbox_events ORDER BY event_id
                    """));
        }
    }

    private void dump(String owner, String artifact) throws Exception {
        String remote = "/tmp/" + artifact + ".dump";
        source.commandWithInput("""
                umask 077
                export PGPASSWORD="$(cat "/run/secrets/sdu-db/${1}_migration")"
                pg_dump --no-password -h localhost -U "${1}_migration" -d "${1}_db" --format=custom --file="$2"
                """, "exec", "-T", "postgres", "/bin/bash", "-es", "--", owner, remote);
        record(artifact + ".toc", source.command("exec", "-T", "postgres", "pg_restore", "--list", remote));
        source.command("cp", "postgres:" + remote, evidence.resolve(artifact + ".dump").toString());
        files.add(artifact + ".dump");
    }

    private void captureBroker() throws Exception {
        source.start("rabbitmq");
        record("broker-queues.tsv", source.command("exec", "-T", "rabbitmq", "rabbitmqctl", "-q", "list_queues", "-p", "sdu",
                "name", "type", "messages_ready", "messages_unacknowledged"));
        assertEquals(ANALYTICS_QUEUE + "\t1\t0", queueLine());
        record("broker-node.txt", source.command("exec", "-T", "rabbitmq", "rabbitmq-diagnostics", "status"));
        source.command("exec", "-T", "rabbitmq", "rabbitmqctl", "export_definitions", "/tmp/sdu-recovery-topology.json");
        source.command("cp", "rabbitmq:/tmp/sdu-recovery-topology.json", evidence.resolve("broker-definitions.json").toString());
        files.add("broker-definitions.json");
        source.stop("rabbitmq");
        String volume = source.project() + "_rabbitmq_data";
        String labels = source.run(List.of("docker", "volume", "inspect", "--format", "{{json .Labels}}", volume));
        assertEquals(source.project(), JSON.readTree(labels).required("com.docker.compose.project").asString());
        assertEquals("rabbitmq_data", JSON.readTree(labels).required("com.docker.compose.volume").asString());
        assertEquals("", source.run(List.of("docker", "ps", "-q", "--filter", "volume=" + volume)).strip());
        String postgres = Files.readAllLines(ROOT.resolve("infra/images.lock.env")).stream()
                .filter(line -> line.startsWith("POSTGRES_IMAGE=")).findFirst().orElseThrow().substring("POSTGRES_IMAGE=".length());
        record("broker-volume.toc", source.run(List.of("docker", "run", "--rm", "--network", "none",
                "--mount", "type=volume,source=" + volume + ",target=/broker,readonly",
                "--mount", "type=bind,source=" + evidence + ",target=/backup", "--entrypoint", "/bin/bash", postgres, "-ec",
                "umask 077; tar -C /broker -cpf /backup/broker-volume.tar .; tar -tf /backup/broker-volume.tar")));
        files.add("broker-volume.tar");
    }

    static String cohort(FoundationCompose stack) throws Exception {
        return stack.ownerScript("analytics", ROOT.resolve("docs/runbooks/analytics-cohort-checkpoint.sql"), Map.of());
    }

    void verifyRestoredMoodle() throws Exception {
        assertTrue(moodle.enrolled(moodle.fixtureCourse()));
        assertTrue(moodle.enrolled(source.moodleFixture().required("courses").required(1).asLong()));
    }

    private void record(String name, String content) throws Exception {
        RecoveryCheckpoint.writeDurably(evidence.resolve(name), content);
        files.add(name);
    }

    static void waitFor(String description, Duration timeout, BillingInboxFixture.Condition ready) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        do {
            if (ready.ready()) return;
            Thread.sleep(500);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Timed out waiting for " + description);
    }

    private String runDocker(List<String> command) throws Exception {
        var args = new ArrayList<>(List.of("docker"));
        args.addAll(command);
        var output = Files.createTempFile(runtime, "recovery-preflight-", ".log");
        var process = new ProcessBuilder(args).redirectErrorStream(true).redirectOutput(output.toFile()).start();
        assertTrue(process.waitFor(15, java.util.concurrent.TimeUnit.SECONDS), "Docker recovery preflight timed out");
        assertEquals(0, process.exitValue(), () -> "Docker recovery preflight failed for " + command.getFirst());
        return Files.readString(output);
    }

    private static UUID id(JsonNode node, String field) {
        return UUID.fromString(node.required(field).asString());
    }

    static JsonNode principal(String token) {
        return JSON.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1]));
    }

    @Override
    public void close() throws Exception {
        try {
            source.close();
        } finally {
            moodle.restore(moodle.fixtureCourse());
            moodle.restore(source.moodleFixture().required("courses").required(1).asLong());
        }
    }

    private record Term(UUID term, UUID section) {}
}
