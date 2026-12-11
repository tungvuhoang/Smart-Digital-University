package vn.sdu.infrastructure;

import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenApiContractTest {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final Path OPENAPI = ROOT.resolve("contracts/openapi");
    private static final List<String> OWNERS = List.of("student", "catalog", "enrollment", "billing", "analytics", "integration");
    private static final JsonMapper JSON = new JsonMapper();
    private static final YAMLMapper YAML = new YAMLMapper();
    private static final SchemaRegistry SCHEMAS = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);

    @Test
    void allSixContractsParse() {
        for (String owner : OWNERS) {
            JsonNode document = document(owner);
            assertEquals("3.1.0", document.required("openapi").asString(), owner);
            assertTrue(document.required("info").required("title").isString(), owner);
            assertFalse(document.required("paths").isEmpty(), owner);
            walk(document, node -> {
                if (node.has("$ref")) {
                    String ref = node.required("$ref").asString();
                    assertTrue(ref.startsWith("#/") && !document.at(ref.substring(1)).isMissingNode(), owner + ": " + ref);
                }
                if (node.has("schema")) {
                    validateExamples(document, node);
                }
            });
        }
    }

    @Test
    void noInternalGatewayRoutes() throws Exception {
        String gateway = Files.readString(ROOT.resolve("apps/gateway/src/main/resources/application-foundation.yaml"));
        for (String line : gateway.lines().filter(line -> line.contains("Path=")).toList()) {
            assertFalse(line.contains("/internal"), line);
        }
        for (String owner : OWNERS) {
            JsonNode paths = document(owner).required("paths");
            paths.properties().stream().filter(entry -> entry.getKey().startsWith("/internal/"))
                    .forEach(entry -> entry.getValue().valueStream()
                            .filter(operation -> operation.isObject() && operation.has("responses"))
                            .forEach(operation -> {
                                assertTrue(operation.has("x-required-scope"), entry.getKey());
                                assertFalse(operation.has("x-required-roles"), entry.getKey());
                            }));
        }
    }

    @Test
    void publicPathOwnersUnique() {
        Set<String> paths = new HashSet<>();
        for (String owner : OWNERS) {
            document(owner).required("paths").propertyNames().stream().filter(path -> path.startsWith("/api/"))
                    .forEach(path -> assertTrue(paths.add(path.replaceAll("\\{[^}]+}", "{}")), path));
        }
    }

    @Test
    void registrationRejectsStudentId() {
        var doc = document("enrollment");
        var operation = doc.required("paths").required("/api/v1/registrations").required("post");
        var request = operation.required("requestBody").required("content").required("application/json").required("schema");
        String id = "10000000-0000-4000-8000-000000000001";
        ObjectNode body = JSON.createObjectNode().put("sectionId", id);
        assertValid(schema(doc, request), body);
        body.put("studentId", id);
        assertInvalid(schema(doc, request), body);
    }

    @Test
    void registrationValidationUsesExistingErrorContract() {
        JsonNode active = YAML.readTree(OPENAPI.resolve("enrollment-s0-s1-v1.yaml").toFile());
        for (var doc : List.of(document("enrollment"), active)) {
            var responses = doc.required("paths").required("/api/v1/registrations").required("post").required("responses");
            for (var error : List.of("404 RESOURCE_NOT_FOUND", "409 SECTION_NOT_READY", "422 STUDENT_INACTIVE",
                    "503 ELIGIBILITY_EXPIRED", "503 STUDENT_SERVICE_UNAVAILABLE")) {
                var response = responses.required(error.substring(0, 3));
                assertTrue(response.required("description").asString().contains(error.substring(4)), error);
                assertEquals("#/components/schemas/Error",
                        response.required("content").required("application/json").required("schema").required("$ref").asString());
            }
        }
    }

    @Test
    void studentSubjectsAreOpaqueAsciiInBothContracts() {
        JsonNode canonical = document("student");
        JsonNode active = YAML.readTree(OPENAPI.resolve("student-s0-s1-v1.yaml").toFile());
        for (var doc : List.of(canonical, active)) {
            var operation = doc.required("paths").required("/internal/v1/students/by-sub/{sub}").required("get");
            var parameter = operation.required("parameters").required(0);
            assertEquals("sub", parameter.required("name").asString());
            var subject = schema(doc, parameter.required("schema"));
            for (String valid : List.of("11000000-0000-4000-8000-000000000001", "oidc-subject-42",
                    "Case/ %", "x".repeat(255))) {
                assertValid(subject, JSON.getNodeFactory().stringNode(valid));
            }
            for (String invalid : List.of("", "é", "x".repeat(256))) {
                assertInvalid(subject, JSON.getNodeFactory().stringNode(invalid));
            }
        }
    }

    @Test
    void accountingStatusEnforcesStateShapeAndAuthoritativeTimestamps() {
        var doc = document("integration");
        var content = doc.required("paths").required("/api/v1/invoices/{id}/sync-status").required("get")
                .required("responses").required("200").required("content").required("application/json");
        Schema schema = schema(doc, content.required("schema"));
        var examples = content.required("examples");
        ObjectNode unpaid = example(examples, "unpaid");
        ObjectNode pending = example(examples, "paidEventPending");
        assertValid(schema, unpaid);
        assertValid(schema, pending);
        assertValid(schema, example(examples, "synchronized"));
        assertInvalid(schema, unpaid.deepCopy().put("desiredVersion", 1));
        assertInvalid(schema, pending.deepCopy().putNull("resourceKey"));
        assertInvalid(schema, pending.deepCopy().put("desiredVersion", 0));
        assertInvalid(schema, pending.deepCopy().put("target", "MOODLE"));
        assertInvalid(schema, pending.deepCopy().put("updatedAt", "2026-02-30T00:00:00Z"));
        assertInvalid(schema, pending.deepCopy().put("updatedAt", "2026-12-16T01:00:00+01:00"));
        for (String field : unpaid.propertyNames()) {
            ObjectNode missing = unpaid.deepCopy();
            missing.remove(field);
            assertInvalid(schema, missing);
        }
    }

    @Test
    void registrationOwnershipAndPendingStatusUseTheSameAuthoritativeVersionAndTime() {
        var enrollment = document("enrollment");
        var ownership = enrollment.required("paths").required("/internal/v1/registrations/{id}/ownership")
                .required("get").required("responses").required("200").required("content").required("application/json");
        var integration = document("integration");
        var status = integration.required("paths").required("/api/v1/registrations/{id}/sync-status")
                .required("get").required("responses").required("200").required("content").required("application/json");
        var ownershipSchema = schema(enrollment, ownership.required("schema"));
        var statusSchema = schema(integration, status.required("schema"));

        for (String lifecycle : List.of("active", "cancelled")) {
            var owner = example(ownership.required("examples"), lifecycle);
            var pending = example(status.required("examples"), lifecycle + "EventPending");
            assertValid(ownershipSchema, owner);
            assertValid(statusSchema, pending);
            assertEquals(owner.required("registrationId"), pending.required("resourceId"));
            assertEquals(owner.required("studentId").asString() + ":" + owner.required("sectionId").asString(),
                    pending.required("resourceKey").asString());
            assertEquals(owner.required("enrollmentPairVersion"), pending.required("desiredVersion"));
            assertEquals(lifecycle.equals("active") ? "ENROLLED" : "UNENROLLED", pending.required("desiredState").asString());
            assertEquals(owner.required("updatedAt"), pending.required("updatedAt"));
            assertEquals("PENDING", pending.required("syncStatus").asString());
            assertTrue(pending.required("lastErrorCode").isNull());
            assertInvalid(ownershipSchema, owner.deepCopy().putNull("updatedAt"));
            assertInvalid(ownershipSchema, owner.deepCopy().put("updatedAt", "2026-12-02T04:00:00+01:00"));
            var missingTimestamp = owner.deepCopy();
            missingTimestamp.remove("updatedAt");
            assertInvalid(ownershipSchema, missingTimestamp);
        }
    }

    @Test
    void studentInvoiceListDistinguishesEmptyPageMissingIdentityAndDependencyFailure() {
        var doc = document("billing");
        var get = doc.required("paths").required("/api/v1/invoices/me").required("get");
        assertEquals(JSON.readTree("[\"STUDENT\"]"), get.required("x-required-roles"));
        assertTrue(get.required("security").required(0).has("userToken"));
        var responses = get.required("responses");
        var errors = java.util.Map.of("401", "invalid access token", "403", "authorization",
                "404", "RESOURCE_NOT_FOUND", "503", "DEPENDENCY_UNAVAILABLE");
        errors.forEach((status, detail) -> {
            var response = responses.required(status);
            assertTrue(response.required("description").asString().contains(detail));
            assertEquals("#/components/schemas/Error", response.required("content").required("application/json")
                    .required("schema").required("$ref").asString());
        });
        var content = responses.required("200").required("content").required("application/json");
        var empty = example(content.required("examples"), "empty");
        assertEquals(JSON.readTree("""
                {"items":[],"page":0,"size":20,"totalElements":0,"totalPages":0}
                """), empty);
        assertValid(schema(doc, content.required("schema")), empty);
    }

    @Test
    void simulatedPaymentRequiresACaseSensitiveBoundedKeyAndAnEmptyObject() {
        var doc = document("billing");
        var post = doc.required("paths").required("/api/v1/invoices/{id}/simulate-payment").required("post");
        var key = post.required("parameters").valueStream()
                .filter(parameter -> "Idempotency-Key".equals(parameter.path("name").asString()))
                .findFirst().orElseThrow();
        assertEquals("header", key.required("in").asString());
        assertTrue(key.required("required").asBoolean());
        assertTrue(key.required("description").asString().contains("Case-sensitive"));
        var keySchema = schema(doc, key.required("schema"));
        for (String value : java.util.List.of("A", "a", "Ab_.:-0", "A".repeat(128))) {
            assertValid(keySchema, JSON.valueToTree(value));
        }
        for (String value : java.util.List.of("", " ", "a/b", "a b", "é", "A".repeat(129))) {
            assertInvalid(keySchema, JSON.valueToTree(value));
        }
        var request = post.required("requestBody");
        assertTrue(request.required("required").asBoolean());
        var body = schema(doc, request.required("content").required("application/json").required("schema"));
        assertValid(body, JSON.readTree("{}"));
        assertInvalid(body, JSON.readTree("{\"amountVnd\":1}"));
        assertInvalid(body, JSON.readTree("{\"studentId\":null}"));
    }

    @Test
    void integrationReplayRequiresACaseSensitiveBoundedKey() {
        var doc = document("integration");
        var post = doc.required("paths").required("/api/v1/integrations/tasks/{id}/replay").required("post");
        var key = post.required("parameters").valueStream()
                .filter(parameter -> "Idempotency-Key".equals(parameter.path("name").asString()))
                .findFirst().orElseThrow();
        assertEquals("header", key.required("in").asString());
        assertTrue(key.required("required").asBoolean());
        var keySchema = schema(doc, key.required("schema"));
        for (String value : java.util.List.of("A", "a", "Ab_.:-0", "A".repeat(128))) {
            assertValid(keySchema, JSON.valueToTree(value));
        }
        for (String value : java.util.List.of("", " ", "a/b", "a b", "é", "A".repeat(129))) {
            assertInvalid(keySchema, JSON.valueToTree(value));
        }
        assertTrue(key.required("description").asString().contains("Case-sensitive"));
    }

    @Test
    void mappingAndReconcileReasonsUseUnicodeCharacterBoundaries() {
        var doc = document("integration");
        var paths = doc.required("paths");
        var mapping = paths.required("/api/v1/integrations/mappings/{entityType}/{internalId}").required("put");
        var reconcile = paths.required("/api/v1/integrations/reconcile").required("post");
        for (var operation : java.util.List.of(mapping, reconcile)) {
            var body = operation.required("requestBody").required("content").required("application/json");
            var reason = schema(doc, body.required("schema").required("properties").required("reason"));
            for (String character : java.util.List.of("a", "\u1ebf", "\uD83D\uDE80")) {
                assertValid(reason, JSON.valueToTree(character.repeat(999)));
                assertValid(reason, JSON.valueToTree(character.repeat(1000)));
                assertInvalid(reason, JSON.valueToTree(character.repeat(1001)));
            }
            assertInvalid(reason, JSON.valueToTree(""));
        }
    }

    @Test
    void integrationAuditReasonsRejectNulAndPreserveMappingWhitespaceRules() {
        var doc = document("integration");
        var paths = doc.required("paths");
        var mapping = paths.required("/api/v1/integrations/mappings/{entityType}/{internalId}").required("put");
        var replay = paths.required("/api/v1/integrations/tasks/{id}/replay").required("post");
        var reconcile = paths.required("/api/v1/integrations/reconcile").required("post");
        for (var operation : java.util.List.of(mapping, replay, reconcile)) {
            var reason = schema(doc, operation.at("/requestBody/content/application~1json/schema/properties/reason"));
            for (String value : java.util.List.of("\0", "a\0b", "\u1ebf\0\uD83D\uDE80")) {
                assertInvalid(reason, JSON.valueToTree(value));
            }
            for (String value : java.util.List.of(" \t\n", "\u001c\u2003\u3000\n")) {
                if (operation == mapping) assertInvalid(reason, JSON.valueToTree(value));
                else assertValid(reason, JSON.valueToTree(value));
            }
            for (String value : java.util.List.of(" \u1ebf\n", "\u00a0", "\u2007", "\u202f", "\uD83D\uDE80")) {
                assertValid(reason, JSON.valueToTree(value));
            }
        }
    }

    @Test
    void internalInvoiceOwnershipDistinguishesPaidTimestamps() {
        var doc = document("billing");
        var content = doc.required("paths").required("/internal/v1/invoices/{id}/ownership").required("get")
                .required("responses").required("200").required("content").required("application/json");
        Schema schema = schema(doc, content.required("schema"));
        ObjectNode paid = example(content.required("examples"), "paid");
        ObjectNode unpaid = example(content.required("examples"), "unpaid");
        assertValid(schema, paid);
        assertValid(schema, unpaid);
        assertInvalid(schema, paid.deepCopy().putNull("paidAt"));
        assertInvalid(schema, unpaid.deepCopy().put("paidAt", "2026-12-16T02:00:00Z"));
        ObjectNode missingTimestamp = paid.deepCopy();
        missingTimestamp.remove("updatedAt");
        assertInvalid(schema, missingTimestamp);
    }

    @Test
    void alertEvidenceIsClosedAndSelectedByRule() {
        var doc = document("analytics");
        var content = doc.required("paths").required("/api/v1/alerts").required("get").required("responses")
                .required("200").required("content").required("application/json");
        var examples = content.required("examples");
        Schema alert = schema(doc, doc.required("components").required("schemas").required("Alert"));
        ObjectNode low = alertItem(examples, "lowCredits");
        ObjectNode overdue = alertItem(examples, "overduePayment");
        ObjectNode failed = alertItem(examples, "integrationFailure");
        for (ObjectNode item : List.of(low, overdue, failed)) {
            assertValid(alert, item);
            assertValid(alert, item.deepCopy().put("status", "RESOLVED").put("resolvedAt", "2026-12-17T00:00:00Z"));
            ObjectNode extra = item.deepCopy();
            ((ObjectNode) extra.required("evidence")).put("unknown", true);
            assertInvalid(alert, extra);
            for (String field : item.required("evidence").propertyNames()) {
                ObjectNode missing = item.deepCopy();
                ((ObjectNode) missing.required("evidence")).remove(field);
                assertInvalid(alert, missing);
            }
        }
        assertInvalid(alert, low.deepCopy().put("ruleCode", "OVERDUE_PAYMENT"));
        assertInvalid(alert, replaceEvidence(low, "threshold", JSON.readTree("11")));
        assertInvalid(alert, replaceEvidence(low, "activeCredits", JSON.readTree("25")));
        assertInvalid(alert, replaceEvidence(overdue, "amountVnd", JSON.readTree("9007199254740992")));
        assertInvalid(alert, replaceEvidence(overdue, "invoiceStatus", JSON.readTree("\"PAID\"")));
        assertInvalid(alert, replaceEvidence(failed, "syncStatus", JSON.readTree("\"SUCCESS\"")));
        assertInvalid(alert, replaceEvidence(failed, "resourceKey", JSON.readTree("\"\"")));
    }

    @Test
    void dashboardUsesExactDecimalStringsForBothAggregateAmounts() {
        var doc = document("analytics");
        var dashboard = doc.at("/components/schemas/Dashboard/properties/financial/properties");
        for (String field : List.of("issuedAmountVnd", "paidAmountVnd")) {
            var amount = schema(doc, dashboard.required(field));
            for (String valid : List.of("0", "9007199254740991", "9382499223688525")) {
                assertValid(amount, JSON.getNodeFactory().stringNode(valid));
            }
            for (String invalid : List.of("", "00", "01", "-1", "+1", "1.0", "1e3", "1,000", " 1", "1\n")) {
                assertInvalid(amount, JSON.getNodeFactory().stringNode(invalid));
            }
            assertInvalid(amount, JSON.readTree("9007199254740991"));
        }
    }

    @Test
    void s4ReadContractsDeclareRolesPaginationAndStrongFeePolicyEtag() {
        assertReadRoles("catalog", "/api/v1/admin/courses", "[\"ACADEMIC_ADMIN\"]", true);
        assertReadRoles("catalog", "/api/v1/admin/term-options", "[\"FINANCE_ADMIN\",\"SYSTEM_ADMIN\"]", true);
        assertReadRoles("integration", "/api/v1/integrations/audit", "[\"SYSTEM_ADMIN\"]", true);
        var fee = assertReadRoles("billing", "/api/v1/admin/terms/{id}/fee-policy", "[\"FINANCE_ADMIN\"]", false);
        var etag = fee.at("/responses/200/headers/ETag");
        assertTrue(etag.required("required").asBoolean());
        var versionTag = schema(document("billing"), etag.required("schema"));
        assertValid(versionTag, JSON.getNodeFactory().stringNode("\"2\""));
        assertInvalid(versionTag, JSON.getNodeFactory().stringNode("W/\"2\""));
        assertInvalid(versionTag, JSON.getNodeFactory().stringNode("\"0\""));
        assertTrue(fee.at("/responses/404/description").asString().contains("RESOURCE_NOT_FOUND"));
        assertTrue(fee.at("/responses/503/description").asString().contains("DEPENDENCY_UNAVAILABLE"));
    }

    @Test
    void integrationAuditReadRejectsProtectedAuditFields() {
        var doc = document("integration");
        var content = doc.required("paths").required("/api/v1/integrations/audit").required("get")
                .at("/responses/200/content/application~1json");
        var item = (ObjectNode) example(content.required("examples"), "result").required("items").required(0);
        var auditItem = schema(doc, doc.at("/components/schemas/IntegrationAuditItem"));
        assertValid(auditItem, item);
        for (String protectedField : List.of("actor", "reason", "metadata")) {
            assertInvalid(auditItem, item.deepCopy().put(protectedField, "restricted"));
        }
    }

    private static JsonNode assertReadRoles(String owner, String path, String roles, boolean paged) {
        var doc = document(owner);
        var operation = doc.required("paths").required(path).required("get");
        assertEquals(JSON.readTree(roles), operation.required("x-required-roles"), path);
        assertTrue(operation.required("security").required(0).has("userToken"), path);
        assertFalse(operation.has("requestBody"), path);
        if (paged) {
            var parameters = operation.required("parameters");
            var page = parameters.valueStream().filter(p -> "page".equals(p.path("name").asString()))
                    .findFirst().orElseThrow().required("schema");
            var size = parameters.valueStream().filter(p -> "size".equals(p.path("name").asString()))
                    .findFirst().orElseThrow().required("schema");
            assertEquals(0, page.required("default").asInt(), path);
            assertEquals(20, size.required("default").asInt(), path);
            assertEquals(100, size.required("maximum").asInt(), path);
        }
        return operation;
    }

    private static ObjectNode alertItem(JsonNode examples, String name) {
        return (ObjectNode) example(examples, name).required("items").required(0);
    }

    private static ObjectNode replaceEvidence(ObjectNode original, String field, JsonNode value) {
        ObjectNode changed = original.deepCopy();
        ((ObjectNode) changed.required("evidence")).set(field, value);
        return changed;
    }

    private static ObjectNode example(JsonNode examples, String name) {
        return (ObjectNode) examples.required(name).required("value");
    }

    private static JsonNode document(String owner) {
        Path path = OPENAPI.resolve(owner + "-v1.yaml");
        assertTrue(Files.isRegularFile(path), "Missing canonical contract " + path.getFileName());
        return YAML.readTree(path.toFile());
    }

    private static Schema schema(JsonNode document, JsonNode definition) {
        ObjectNode wrapper = ((ObjectNode) definition).deepCopy();
        wrapper.set("components", document.required("components"));
        return SCHEMAS.getSchema(wrapper.toString(), InputFormat.JSON);
    }

    private static void validateExamples(JsonNode document, JsonNode media) {
        if (media.has("example") || media.has("examples")) {
            Schema schema = schema(document, media.required("schema"));
            if (media.has("example")) {
                assertValid(schema, media.required("example"));
            }
            if (media.has("examples")) {
                for (JsonNode example : media.required("examples")) {
                    assertValid(schema, example.required("value"));
                }
            }
        }
    }

    private static void assertValid(Schema schema, JsonNode value) {
        var errors = schema.validate(value.toString(), InputFormat.JSON,
                context -> context.executionConfig(config -> config.formatAssertionsEnabled(true)));
        assertTrue(errors.isEmpty(), errors::toString);
    }

    private static void assertInvalid(Schema schema, JsonNode value) {
        var errors = schema.validate(value.toString(), InputFormat.JSON,
                context -> context.executionConfig(config -> config.formatAssertionsEnabled(true)));
        assertFalse(errors.isEmpty(), value::toString);
    }

    private static void walk(JsonNode node, java.util.function.Consumer<JsonNode> visit) {
        visit.accept(node);
        node.forEach(child -> walk(child, visit));
    }
}
