package vn.sdu.infrastructure;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.erdtman.jcs.JsonCanonicalizer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static vn.sdu.infrastructure.RecoveryFixture.ANALYTICS_QUEUE;
import static vn.sdu.infrastructure.RecoveryFixture.waitFor;

final class RecoveryRehearsal implements AutoCloseable {
    private static final JsonMapper JSON = JsonMapper.shared();
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root")).toAbsolutePath().normalize();
    private static final String EXCHANGE = "sdu.domain.events.v1";
    private static final String BINDINGS = "/api/bindings/sdu/e/" + EXCHANGE + "/q/" + ANALYTICS_QUEUE;
    private static final String STUDENT_ROUTE = "university.student.status-changed.v1";
    private static final String RABBIT_OPERATOR = "sdu_recovery_operator";
    private final String rabbitPassword = UUID.randomUUID().toString();
    final RecoveryFixture fixture;
    final FoundationCompose target;
    final Path runtime;
    final Path audit;
    final RecoveryCheckpoint.Manifest checkpoint;
    final String javaImage;
    private final String postgresImage;
    Instant faultAt;
    Instant restoreAt;
    String operatorToken;

    RecoveryRehearsal(RecoveryFixture fixture, Path runtime, RecoveryCheckpoint.Manifest checkpoint) throws Exception {
        this(fixture, runtime, checkpoint, "restore");
    }

    RecoveryRehearsal(RecoveryFixture fixture, Path runtime, RecoveryCheckpoint.Manifest checkpoint, String auditDirectory)
            throws Exception {
        this.fixture = fixture;
        this.runtime = runtime;
        this.checkpoint = checkpoint;
        audit = Files.createDirectory(fixture.evidence.resolve(auditDirectory));
        javaImage = lockedImage("JAVA_RUNTIME_IMAGE");
        postgresImage = lockedImage("POSTGRES_IMAGE");
        target = new FoundationCompose(fixture.source, runtime);
        assertNotEquals(fixture.source.project(), target.project());
        assertNotEquals(fixture.source.origin(), target.origin());
    }

    void restoreAndReplay() throws Exception {
        faultAt = Instant.now();
        stage("01-fault", Map.of("faultAt", faultAt.toString(), "source", fixture.source.project(),
                "target", target.project(), "checkpointId", fixture.checkpointId));
        rejectCorruptCheckpoint();
        restoreAt = Instant.now();
        provision(fixture.evidence);
        for (String owner : RecoveryFixture.OWNERS) restoreDatabase(owner, owner + "_db");
        verifyOwners();
        target.validateRecoveredSchemas(javaImage);
        verifyIdentity();
        fenceAnalytics();
        restoreRabbitVolume();

        var durable = archivedStudentEvent();
        verifyQueuedEvent(durable);
        rebuildRabbitFromDefinitions();
        var bindings = broker("GET", BINDINGS, "", 200);
        verifyBindings(bindings);
        String key = bindings.valueStream().filter(row -> STUDENT_ROUTE.equals(row.required("routing_key").asString()))
                .findFirst().orElseThrow().required("properties_key").asString();
        assertTrue(key.matches("[a-zA-Z0-9_.~-]+"));
        broker("DELETE", BINDINGS + "/" + key, "", 204);
        assertEquals(8, broker("GET", BINDINGS, "", 200).size());
        assertTrue(queues().contains(ANALYTICS_QUEUE + "\t0\t0"));

        target.start("student-service");
        target.start("enrollment-service");
        target.start("analytics-service");
        assertTrue(target.privateGet("analytics-service", "/actuator/health/readiness").matches("(?s)HTTP/1\\.[01] 200 .*"));
        assertEquals(0, durableReceiptCount());
        assertIncomplete();
        assertTrue(ingressBlocked());
        stage("05-binding-gap", Map.of("route", STUDENT_ROUTE, "bindingCount", 8, "receiptCount", 0,
                "readyDepth", 0, "inflightDepth", 0, "readiness", "UP", "freshness", "INCOMPLETE"));

        String definitions = target.command("exec", "-T", "rabbitmq", "rabbitmqctl", "-q", "import_definitions",
                "/opt/sdu/rabbitmq/definitions.json");
        verifyBindings(broker("GET", BINDINGS, "", 200));
        stage("06-topology-repaired", Map.of("bindings", 9, "commandOutput", definitions.strip()));
        replayDurableEvent();
        waitFor("original Analytics receipt and acknowledgement", Duration.ofSeconds(45),
                () -> durableReceiptCount() == 1 && queues().contains(ANALYTICS_QUEUE + "\t0\t0"));
        String receipt = receipt(checkpoint.durableEvent());
        assertEquals(durable.required("hash").asString(), JSON.readTree(receipt).required("payload_hash").asString());
        stage("07-interrupt-before-certification", Map.of("originalEventId", checkpoint.durableEvent(),
                "receipt", JSON.readTree(receipt), "awaitingCertification", awaitingCertification()));
        assertTrue(awaitingCertification());
        target.stop("analytics-service");
        target.stop("rabbitmq");
        target.start("rabbitmq");
        target.start("analytics-service");
        assertTrue(ingressBlocked());
        assertTrue(awaitingCertification());
        assertIncomplete();
        replayDurableEvent();
        waitFor("repeat delivery acknowledged", Duration.ofSeconds(45), () ->
                queues().contains(ANALYTICS_QUEUE + "\t0\t0") && durableReceiptCount() == 1);
        assertEquals(receipt, receipt(checkpoint.durableEvent()));
        verifyPendingOutbox();
        stage("08-resumed-replay", Map.of("originalEventId", checkpoint.durableEvent(),
                "pendingEventId", checkpoint.pendingEvent(), "originalReceiptUnchanged", true, "ingressBlocked", true));
    }

    private void rejectCorruptCheckpoint() throws Exception {
        Path corrupt = Files.createDirectory(runtime.resolve("corrupt-checkpoint"));
        for (String name : checkpoint.files()) Files.copy(fixture.evidence.resolve(name), corrupt.resolve(name));
        Files.copy(fixture.evidence.resolve("manifest.json"), corrupt.resolve("manifest.json"));
        byte[] control = Files.readAllBytes(corrupt.resolve("analytics-cohort.csv"));
        assertTrue(control.length > 0);
        control[0] ^= 1;
        Files.write(corrupt.resolve("analytics-cohort.csv"), control);
        var rejection = assertThrows(AssertionError.class, () -> provision(corrupt));
        assertTrue(rejection.getMessage().contains("analytics-cohort.csv SHA-256"));
        assertTrue(target.command("ps", "--all", "--quiet").isBlank());
        assertTrue(target.run(List.of("docker", "volume", "ls", "-q", "--filter",
                "label=com.docker.compose.project=" + target.project())).isBlank());
        stage("02-checksum-rejection", Map.of("artifact", "analytics-cohort.csv", "targetCreated", false));
    }

    void provision(Path artifacts) throws Exception {
        RecoveryCheckpoint.verify(artifacts, checkpoint.manifestHash());
        target.command("config", "--quiet");
        target.start("postgres");
        target.assertPrivate("postgres", 5432);
    }

    void restoreDatabase(String owner, String artifact) throws Exception {
        assertTrue(RecoveryFixture.OWNERS.contains(owner));
        assertTrue(ingressBlocked());
        String project = volumeOwner(target.project() + "_postgres_data", "postgres_data");
        assertEquals(target.project(), project);
        String remote = "/tmp/sdu-restore-" + owner + ".dump";
        target.command("cp", fixture.evidence.resolve(artifact + ".dump").toString(), "postgres:" + remote);
        target.commandWithInput("""
                role="${1}_migration"
                export PGPASSWORD="$(cat "/run/secrets/sdu-db/$role")"
                exec pg_restore --no-password --exit-on-error --single-transaction --clean --if-exists \
                    -h localhost -U "$role" -d "${1}_db" "$2"
                """, "exec", "-T", "postgres", "/bin/bash", "-es", "--", owner, remote);
    }

    private void verifyOwners() throws Exception {
        for (String owner : RecoveryFixture.OWNERS) {
            var expected = JSON.readTree(fixture.evidence.resolve(owner + "-owner.json").toFile());
            String history = owner.equals("keycloak")
                    ? "SELECT jsonb_agg(to_jsonb(h) ORDER BY orderexecuted) FROM databasechangelog h"
                    : "SELECT jsonb_agg(to_jsonb(h) ORDER BY installed_rank) FROM flyway_schema_history h";
            var actual = JSON.readTree(target.ownerSql(owner, """
                    SELECT jsonb_build_object('owner', pg_get_userbyid(datdba), 'dbAcl', datacl,
                        'schemaAcl',(SELECT nspacl FROM pg_namespace WHERE nspname='public'),
                        'tableGrants',(SELECT jsonb_agg(to_jsonb(g) ORDER BY table_name,grantee,privilege_type)
                            FROM information_schema.role_table_grants g WHERE table_schema='public'),
                        'schemaHistory',(%s), 'runtimeConnect',has_database_privilege('%s_runtime',current_database(),'CONNECT'),
                        'runtimeDdl',has_schema_privilege('%s_runtime','public','CREATE'),
                        'foreignConnect',(SELECT count(*) FROM pg_database WHERE datname<>current_database()
                            AND has_database_privilege('%s_runtime',oid,'CONNECT')))
                    FROM pg_database WHERE datname=current_database()
                    """.formatted(history, owner, owner, owner)));
            for (String key : List.of("owner", "dbAcl", "schemaAcl", "tableGrants", "schemaHistory")) {
                assertEquals(expected.required(key), actual.required(key), owner + " " + key);
            }
            assertTrue(actual.required("runtimeConnect").asBoolean());
            assertTrue(!actual.required("runtimeDdl").asBoolean());
            assertEquals(0, actual.required("foreignConnect").asInt());
            save(owner + "-restored-owner.json", actual.toString());
        }
    }

    private void verifyIdentity() throws Exception {
        target.start("keycloak");
        target.start("gateway");
        var source = JSON.readTree(fixture.evidence.resolve("checkpoint.json").toFile());
        assertEquals(source.required("issuer").asString(), target.issuer());
        assertEquals(fixture.financeSubject, RecoveryFixture.principal(target.financeAdminToken()).required("sub").asString());
        operatorToken = target.systemAdminToken();
        JsonNode claims = RecoveryFixture.principal(operatorToken);
        assertEquals(source.required("operatorSubject").asString(), claims.required("sub").asString());
        assertEquals(target.issuer(), claims.required("iss").asString());
        target.stop("gateway");
        stage("03-databases-and-identity", Map.of("restored", RecoveryFixture.OWNERS, "issuer", claims.required("iss"),
                "operatorSubject", claims.required("sub"), "restoreAt", restoreAt.toString()));
    }

    private void fenceAnalytics() throws Exception {
        String actor = RecoveryFixture.principal(operatorToken).required("sub").asString();
        target.ownerScript("analytics", ROOT.resolve("docs/runbooks/analytics-restore-fence.sql"),
                Map.of("actor", actor, "audit_reference", fixture.checkpointId + "-restore-fence"));
        String actual = RecoveryFixture.cohort(target);
        save("analytics-restored-cohort.csv", actual);
        assertEquals(fixture.cohort, actual);
        var missingProof = assertThrows(AssertionError.class, () -> target.ownerScript("analytics",
                ROOT.resolve("docs/runbooks/analytics-restore-authorize.sql"), Map.of("actor", actor,
                        "checkpoint_audit", fixture.checkpointId + "-restore-authorize", "expected_cohort_sha256", "",
                        "actual_cohort_sha256", RecoveryCheckpoint.sha256(audit.resolve("analytics-restored-cohort.csv")))));
        assertTrue(missingProof.getMessage().contains("Original Analytics evidence has not been verified"));
        assertTrue(awaitingCertification());
        stage("04-analytics-fenced", Map.of("missingIndependentProofRejected", true, "captureFenced", true,
                "auditReference", fixture.checkpointId + "-restore-fence"));
    }

    private void restoreRabbitVolume() throws Exception {
        target.command("create", "rabbitmq");
        String volume = target.project() + "_rabbitmq_data";
        assertEquals(target.project(), volumeOwner(volume, "rabbitmq_data"));
        assertTrue(target.run(List.of("docker", "ps", "-q", "--filter", "volume=" + volume)).isBlank());
        target.run(List.of("docker", "run", "--rm", "-i", "--network", "none",
                "--mount", "type=volume,source=" + volume + ",target=/broker",
                "--mount", "type=bind,source=" + fixture.evidence + ",target=/backup,readonly",
                "--entrypoint", "/bin/bash", postgresImage, "-es"), """
                test -z "$(ls -A /broker)"
                tar --numeric-owner -xpf /backup/broker-volume.tar -C /broker
                """);
        target.start("rabbitmq");
        assertEquals(node(Files.readString(fixture.evidence.resolve("broker-node.txt"))),
                node(target.command("exec", "-T", "rabbitmq", "rabbitmq-diagnostics", "status")));
        installRabbitOperator();
    }

    private static String node(String output) {
        return output.lines().filter(line -> line.startsWith("Status of node ")).findFirst().orElseThrow();
    }

    private void verifyQueuedEvent(JsonNode expected) throws Exception {
        assertTrue(queues().contains(ANALYTICS_QUEUE + "\t1\t0"));
        var messages = broker("POST", "/api/queues/sdu/" + ANALYTICS_QUEUE + "/get",
                "{\"count\":1,\"ackmode\":\"ack_requeue_true\",\"encoding\":\"base64\"}", 200);
        assertEquals(1, messages.size());
        var message = messages.required(0);
        assertEquals(expected.required("eventId").asString(), message.at("/properties/message_id").asString());
        assertEquals(expected.required("route").asString(), message.required("routing_key").asString());
        assertEquals(2, message.at("/properties/delivery_mode").asInt());
        assertArrayEquals(new JsonCanonicalizer(expected.required("body").toString()).getEncodedUTF8(),
                Base64.getDecoder().decode(message.required("payload").asString()));
        save("broker-volume-control.json", message.toString());
    }

    private void rebuildRabbitFromDefinitions() throws Exception {
        target.stop("rabbitmq");
        String volume = target.project() + "_rabbitmq_data";
        assertEquals(target.project(), volumeOwner(volume, "rabbitmq_data"));
        target.command("rm", "--force", "rabbitmq");
        assertTrue(target.run(List.of("docker", "ps", "-aq", "--filter", "volume=" + volume)).isBlank());
        target.run(List.of("docker", "volume", "rm", volume));
        target.start("rabbitmq");
        installRabbitOperator();
        assertTrue(queues().contains(ANALYTICS_QUEUE + "\t0\t0"));
    }

    private String volumeOwner(String name, String volume) throws Exception {
        var labels = JSON.readTree(target.run(List.of("docker", "volume", "inspect", "--format", "{{json .Labels}}", name)));
        assertEquals(volume, labels.required("com.docker.compose.volume").asString());
        return labels.required("com.docker.compose.project").asString();
    }

    private void installRabbitOperator() throws Exception {
        target.command("exec", "-T", "rabbitmq", "rabbitmqctl", "-q", "add_user", RABBIT_OPERATOR, rabbitPassword);
        target.command("exec", "-T", "rabbitmq", "rabbitmqctl", "-q", "set_user_tags", RABBIT_OPERATOR, "management");
        target.command("exec", "-T", "rabbitmq", "rabbitmqctl", "-q", "set_permissions", "-p", "sdu", RABBIT_OPERATOR,
                "a^", "^sdu\\.analytics\\.events\\.v1$", "^sdu\\.(domain\\.events|analytics\\.events)\\.v1$");
    }

    JsonNode broker(String method, String path, String request, int status) throws Exception {
        String auth = Base64.getEncoder().encodeToString((RABBIT_OPERATOR + ":" + rabbitPassword)
                .getBytes(StandardCharsets.US_ASCII));
        String body = Base64.getEncoder().encodeToString(request.getBytes(StandardCharsets.UTF_8));
        String response = target.commandWithInput("""
                body="$(printf '%s' "$3" | base64 -d)"
                exec 3<>/dev/tcp/127.0.0.1/15672
                printf '%s %s HTTP/1.0\r\nHost: localhost\r\nAuthorization: Basic %s\r\nContent-Type: application/json\r\nContent-Length: %d\r\n\r\n%s' "$1" "$2" "$4" "${#body}" "$body" >&3
                cat <&3
                """, "exec", "-T", "rabbitmq", "/bin/bash", "-es", "--", method, path, body.isEmpty() ? "Cg==" : body, auth);
        String[] parts = response.split("\\r?\\n\\r?\\n", 2);
        assertTrue(parts[0].matches("(?s)HTTP/1\\.[01] " + status + " .*"), () -> method + " " + path + " " + response);
        return parts.length == 1 || parts[1].isBlank() ? JSON.nullNode() : JSON.readTree(parts[1]);
    }

    void verifyBindings() throws Exception {
        verifyBindings(broker("GET", BINDINGS, "", 200));
    }

    private void verifyBindings(JsonNode actual) throws Exception {
        var declared = JSON.readTree(ROOT.resolve("infra/rabbitmq/definitions.json").toFile()).required("bindings");
        var routes = declared.valueStream().filter(b -> ANALYTICS_QUEUE.equals(b.required("destination").asString()))
                .map(b -> b.required("routing_key").asString()).sorted().toList();
        assertEquals(9, routes.size());
        assertEquals(routes, actual.valueStream().map(b -> b.required("routing_key").asString()).sorted().toList());
    }

    private String queues() throws Exception {
        return target.command("exec", "-T", "rabbitmq", "rabbitmqctl", "-q", "list_queues", "-p", "sdu", "name",
                "messages_ready", "messages_unacknowledged");
    }

    private JsonNode archivedStudentEvent() throws Exception {
        for (String line : Files.readAllLines(fixture.evidence.resolve("student-archive.jsonl"))) {
            JsonNode event = JSON.readTree(line);
            if (checkpoint.durableEvent().equals(event.required("eventId").asString())) return event;
        }
        throw new AssertionError("Missing durable event in verified Student archive");
    }

    private void replayDurableEvent() throws Exception {
        Path selection = audit.resolve("approved-student-ids.txt");
        if (!Files.exists(selection)) RecoveryCheckpoint.writeDurably(selection, checkpoint.durableEvent() + "\n");
        assertEquals(List.of(checkpoint.durableEvent()), Files.readAllLines(selection));
        String confirms = target.run(List.of("docker", "run", "--rm", "--network", target.project() + "_internal",
                "-v", ROOT.resolve("services/analytics/target/analytics-service-0.1.0-SNAPSHOT.jar") + ":/analytics.jar:ro",
                "-v", fixture.evidence + ":/backup:ro", "-v", runtime.resolve("rabbit/student") + ":/run/owner-password:ro",
                "-e", "SDU_RABBIT_HOST=rabbitmq", "-e", "SDU_RABBIT_PORT=5672", "-e", "SDU_ARCHIVE_REPLAY_AMQP_USER=sdu_student",
                "-e", "SDU_ARCHIVE_REPLAY_AMQP_PASSWORD_FILE=/run/owner-password", javaImage, "java", "-jar", "/analytics.jar",
                "replay-archive", "student", "/backup/student-archive.jsonl", "/backup/restore/approved-student-ids.txt"));
        assertEquals(checkpoint.durableEvent(), confirms.strip());
    }

    private void verifyPendingOutbox() throws Exception {
        String event = checkpoint.pendingEvent();
        waitFor("pre-cut Student outbox recovery", Duration.ofSeconds(60), () -> "PUBLISHED".equals(target.ownerSql("student",
                "SELECT status FROM outbox_events WHERE event_id='" + event + "'")) && !receipt(event).isBlank());
        var expected = Files.readAllLines(fixture.evidence.resolve("student-outbox.jsonl")).stream().map(JSON::readTree)
                .filter(row -> event.equals(row.required("eventId").asString())).findFirst().orElseThrow();
        var actual = JSON.readTree(receipt(event));
        assertEquals(expected.required("hash").asString(), actual.required("payload_hash").asString());
    }

    boolean ingressBlocked() throws Exception {
        return target.command("ps", "--status", "running", "--services", "gateway").isBlank();
    }

    long durableReceiptCount() throws Exception {
        return Long.parseLong(target.ownerSql("analytics", "SELECT count(*) FROM inbox_events WHERE event_id='"
                + checkpoint.durableEvent() + "'"));
    }

    boolean awaitingCertification() throws Exception {
        return "t".equals(target.ownerSql("analytics", """
                SELECT NOT EXISTS (SELECT FROM analytics_baseline)
                    AND EXISTS (SELECT FROM analytics_recovery_gap WHERE repaired_by IS NULL)
                    AND (SELECT mode FROM analytics_capture_authorization ORDER BY authorization_id DESC LIMIT 1)='RESTORE_PENDING'
                """));
    }

    private void assertIncomplete() throws Exception {
        String response = target.privateGet("analytics-service", "/api/v1/dashboard?termId=" + fixture.closedTerm, operatorToken);
        String[] parts = response.split("\\r?\\n\\r?\\n", 2);
        assertTrue(parts[0].startsWith("HTTP/1.1 200") || parts[0].startsWith("HTTP/1.0 200"), response);
        assertEquals("INCOMPLETE", JSON.readTree(parts[1]).required("freshnessStatus").asString());
    }

    private String receipt(String event) throws Exception {
        return target.ownerSql("analytics", "SELECT to_jsonb(i) FROM inbox_events i WHERE event_id='" + event + "'");
    }

    private static String lockedImage(String name) throws Exception {
        return Files.readAllLines(ROOT.resolve("infra/images.lock.env")).stream().filter(line -> line.startsWith(name + "="))
                .findFirst().orElseThrow().substring(name.length() + 1);
    }

    void stage(String name, Map<String, ?> details) throws Exception {
        save(name + ".json", JSON.writeValueAsString(Map.of("at", Instant.now().toString(), "checkpoint", fixture.checkpointId,
                "stage", name, "details", details)));
    }

    private void save(String name, String value) throws Exception {
        RecoveryCheckpoint.writeDurably(audit.resolve(name), value);
    }

    @Override
    public void close() throws Exception {
        target.close();
    }
}
