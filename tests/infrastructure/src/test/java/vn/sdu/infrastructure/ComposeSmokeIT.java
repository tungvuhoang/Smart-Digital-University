package vn.sdu.infrastructure;

import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ComposeSmokeIT {
    @TempDir
    Path directory;

    @Test
    void foundationHealthy() throws Exception {
        try (var foundation = new FoundationCompose(directory)) {
            foundation.up();
            assertEquals(foundation.origin() + "/realms/sdu", foundation.issuer());
            foundation.assertPrivate("postgres", 5432);
            foundation.assertPrivate("rabbitmq", 5672);
            foundation.assertPrivate("rabbitmq", 15672);
            foundation.assertPrivate("keycloak", 8443);
        }
    }

    @Test
    void s1ProfileStartsPrivateCoreServices() throws Exception {
        try (var foundation = new FoundationCompose(directory, null, true)) {
            foundation.upS1();
            var student = foundation.studentToken();
            assertEquals(200, foundation.status("GET", "/api/v1/me", student, null, null));
            assertEquals(200, foundation.status("GET", "/api/v1/terms", student, null, null));
            assertEquals(200, foundation.status("GET", "/api/v1/registrations/me", student, null, null));
            assertEquals(201, foundation.status("PUT", "/api/v1/admin/terms/" + UUID.randomUUID() + "/fee-policy",
                    foundation.financeAdminToken(), "{\"unitPriceVnd\":480000,\"currency\":\"VND\"}", null));
            for (String service : FoundationCompose.S1_SERVICES) foundation.assertPrivate(service, 8080);
            foundation.assertPrivate("postgres", 5432);
            foundation.assertPrivate("rabbitmq", 5672);
            foundation.assertPrivate("keycloak", 8443);
        }
    }

    @Test
    void systemProfilesStartTogetherWithBothPrivateRemotes() throws Exception {
        try (var stack = new FoundationCompose(directory, null, true, true, null, true)) {
            stack.upSystem();
            String system = stack.systemAdminToken();
            assertEquals(200, stack.status("GET", "/api/v1/dashboard?termId=" + UUID.randomUUID(), system, null, null));
            assertEquals(200, stack.status("GET", "/api/v1/integrations/tasks", system, null, null));
            assertEquals(200, stack.status("GET", "/api/v1/me", stack.studentToken(), null, null));
            assertTrue(stack.privateGet("legacy-accounting-soap", "/ws/accounting?wsdl")
                    .matches("(?s)HTTP/1\\.[01] 401 .*"));

            var moodle = stack.moodleFixture();
            stack.verifyMapping("STUDENT", UUID.randomUUID(), moodle.required("enrolled").asLong(), system);
            stack.verifyMapping("SECTION", UUID.randomUUID(), moodle.required("courses").required(0).asLong(), system);
            for (String service : FoundationCompose.S1_SERVICES) stack.assertPrivate(service, 8080);
            for (String service : java.util.List.of("analytics-service", "legacy-accounting-soap", "camel-esb")) {
                stack.assertPrivate(service, 8080);
            }
            stack.assertPrivate("postgres", 5432);
            stack.assertPrivate("rabbitmq", 5672);
            stack.assertPrivate("rabbitmq", 15672);
            stack.assertPrivate("keycloak", 8443);
        }
    }

    @Test
    void s3ProfileStartsPrivateIntegrationAndAccounting() throws Exception {
        try (var foundation = new FoundationCompose(directory, null, true, true)) {
            foundation.upS3();
            String admin = foundation.systemAdminToken();
            assertEquals(200, foundation.status("GET", "/api/v1/integrations/tasks", admin, null, null));
            assertEquals(200, foundation.status("GET", "/api/v1/integrations/mappings", admin, null, null));
            assertEquals(403, foundation.status("GET", "/api/v1/integrations/tasks", foundation.studentToken(), null, null));
            assertEquals(404, foundation.status("GET", "/ws/accounting", admin, null, null));
            assertEquals(403, foundation.status("GET", "/internal/v1/students", admin, null, null));
            assertTrue(foundation.privateGet("legacy-accounting-soap", "/ws/accounting?wsdl")
                    .matches("(?s)HTTP/1\\.[01] 401 .*"));
            var moodle = foundation.moodleFixture();
            var cancelled = IntegrationIngressFixture.event("enrollment-cancelled");
            UUID studentId = UUID.fromString(cancelled.at("/data/studentId").asString());
            UUID sectionId = UUID.fromString(cancelled.at("/data/sectionId").asString());
            foundation.verifyMapping("STUDENT", studentId, moodle.required("unenrolled").asLong(), admin);
            foundation.verifyMapping("SECTION", sectionId, moodle.required("courses").required(0).asLong(), admin);
            verifyPrivateMoodleRecovery(foundation, cancelled);
            for (String service : FoundationCompose.S1_SERVICES) foundation.assertPrivate(service, 8080);
            foundation.assertPrivate("camel-esb", 8080);
            foundation.assertPrivate("legacy-accounting-soap", 8080);
            foundation.assertPrivate("postgres", 5432);
            foundation.assertPrivate("rabbitmq", 5672);
            foundation.assertPrivate("rabbitmq", 15672);
            foundation.assertPrivate("keycloak", 8443);
        }
    }

    private static void verifyPrivateMoodleRecovery(FoundationCompose stack,
                                                    tools.jackson.databind.JsonNode cancelled) throws Exception {
        var json = JsonMapper.shared();
        var publication = json.createObjectNode().put("routing_key", IntegrationIngressFixture.CANCELLED)
                .put("payload", cancelled.toString()).put("payload_encoding", "string");
        publication.putObject("properties").put("delivery_mode", 2).put("content_type", "application/json")
                .put("content_encoding", "UTF-8").put("type", cancelled.required("eventType").asString())
                .put("message_id", cancelled.required("eventId").asString())
                .put("correlation_id", cancelled.required("correlationId").asString());
        stack.prepareBrokerProbe();
        stack.moodleNetwork(false);
        try {
            var result = stack.brokerPost("/api/exchanges/sdu/sdu.domain.events.v1/publish", publication.toString());
            assertTrue(json.readTree(result).required("routed").asBoolean());
            BillingInboxFixture.await("Moodle dependency health", () -> stack.privateGet("camel-esb",
                    "/actuator/health/remotes/moodleRemote").contains("DEGRADED"));
            assertTrue(stack.privateGet("camel-esb", "/actuator/health/readiness").matches("(?s)HTTP/1\\.[01] 200 .*"));
            assertEquals(200, stack.status("GET", "/api/v1/registrations/me", stack.studentToken(), null, null));
        } finally {
            stack.moodleNetwork(true);
        }
        BillingInboxFixture.await("verified Moodle absence after private path recovery", () -> "SUCCESS".equals(
                stack.ownerSql("integration", "SELECT status FROM integration_tasks WHERE target='MOODLE'")));
        stack.stop("camel-esb");
        String verifiedAt = stack.ownerSql("integration", "SELECT last_verified_at FROM target_state WHERE target='MOODLE'");
        assertTrue(!verifiedAt.isBlank());
        stack.start("camel-esb");
        var deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        while (System.nanoTime() < deadline) {
            if ("t".equals(stack.ownerSql("integration", """
                    SELECT last_verified_at > '%s'::timestamptz
                    FROM target_state WHERE target='MOODLE' AND sync_status='SUCCESS'
                    """.formatted(verifiedAt)))) return;
            Thread.sleep(500);
        }
        throw new AssertionError("Periodic Moodle reconciliation did not resume after the ESB restart");
    }
}
