package vn.sdu.infrastructure;

import java.net.URI;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingInboxFixture.*;
import static vn.sdu.infrastructure.BillingPaymentIT.principal;
import static vn.sdu.infrastructure.BillingReadIT.expect;
import static vn.sdu.infrastructure.BillingReadIT.get;

class BillingOwnershipIT {
    private static final String SCOPE = "billing.ownership.read";
    private static final String OTHER_BILLING_SCOPE = "billing.fee-policy.read";
    private static final Set<String> FIELDS = Set.of("invoiceId", "studentId", "termId", "status",
            "paymentId", "updatedAt", "paidAt");

    @TempDir static Path temp;
    private static BillingInboxFixture fixture;
    private static URI billing;
    private static String integration;

    @BeforeAll
    static void start() throws Exception {
        fixture = new BillingInboxFixture(temp);
        var realm = JSON.readTree(Path.of(System.getProperty("sdu.repository.root"), "infra/keycloak/sdu-realm.json").toFile());
        // Obtain signed tokens that isolate the Billing scope and authorized client checks.
        addScope(realm, "integration", OTHER_BILLING_SCOPE);
        addScope(realm, "catalog", SCOPE);
        var realmPath = temp.resolve("billing-ownership-realm.json");
        JSON.writeValue(realmPath.toFile(), realm);
        fixture.start(realmPath);
        billing = fixture.apps.launch("billing", Map.of()).origin();
        integration = fixture.apps.foundation().serviceToken("integration", SCOPE);
    }

    @AfterAll
    static void stop() throws Exception {
        if (fixture != null) fixture.close();
    }

    @Test
    void returnsAuthoritativeIdentityStateAndTimestampsBeforeAndAfterPayment() throws Exception {
        assertBillingAudience(integration, true);
        for (String state : List.of("DRAFT", "VOID", "ISSUED")) {
            var invoice = invoice(state);
            var before = ownership(invoice.id());
            assertInvoice(invoice, before, state);
            assertTrue(before.required("paymentId").isNull());
            assertTrue(before.required("paidAt").isNull());
            if ("ISSUED".equals(state)) {
                var payment = expect(BillingPaymentIT.pay(billing, invoice.id(), fixture.apps.foundation().financeAdminToken(),
                        UUID.randomUUID().toString(), "{}"), 201);
                var after = ownership(invoice.id());
                assertInvoice(invoice, after, "PAID");
                assertEquals(payment.required("paymentId"), after.required("paymentId"));
                assertEquals(payment.required("paidAt"), after.required("paidAt"));
                assertEquals(timestamp(invoice.id(), "paid_at"), after.required("paidAt").asString());
            }
        }
    }

    @Test
    void deniesForgedWrongAudienceWrongScopeUserAndWrongClientTokens() throws Exception {
        UUID invoice = invoice("ISSUED").id();
        String[] parts = integration.split("\\.");
        parts[2] = (parts[2].startsWith("A") ? "B" : "A") + parts[2].substring(1);
        error(invoice.toString(), String.join(".", parts), 401, "INVALID_TOKEN");
        error(invoice.toString(), null, 401, "UNAUTHENTICATED");

        var foundation = fixture.apps.foundation();
        String wrongAudience = foundation.serviceToken("integration", "student.identity.read");
        assertBillingAudience(wrongAudience, false);
        error(invoice.toString(), wrongAudience, 401, "INVALID_TOKEN");

        String wrongScope = foundation.serviceToken("integration", OTHER_BILLING_SCOPE);
        assertBillingAudience(wrongScope, true);
        assertEquals("integration", principal(wrongScope).required("azp").asString());
        assertFalse(scopes(wrongScope).contains(SCOPE));
        error(invoice.toString(), wrongScope, 403, "FORBIDDEN");

        String wrongClient = foundation.serviceToken("catalog", SCOPE);
        assertBillingAudience(wrongClient, true);
        assertEquals("catalog", principal(wrongClient).required("azp").asString());
        assertTrue(scopes(wrongClient).contains(SCOPE));
        error(invoice.toString(), wrongClient, 403, "FORBIDDEN");

        String student = foundation.studentToken();
        assertBillingAudience(student, true);
        error(invoice.toString(), student, 403, "FORBIDDEN");
    }

    @Test
    void mapsInvalidIdMissingInvoiceAndLocalStorageFailure() throws Exception {
        error("invalid-id", integration, 400, "INVALID_REQUEST");
        error(UUID.randomUUID().toString(), integration, 404, "RESOURCE_NOT_FOUND");
        UUID id = invoice("ISSUED").id();
        fixture.execute("REVOKE SELECT ON payments FROM billing_runtime");
        try {
            error(id.toString(), integration, 503, "DEPENDENCY_UNAVAILABLE");
        } finally {
            fixture.execute("GRANT SELECT ON payments TO billing_runtime");
        }
        assertEquals(id, id(ownership(id), "invoiceId"));
    }

    private static void addScope(JsonNode realm, String client, String scope) {
        var entry = realm.required("clients").valueStream().filter(node -> client.equals(node.path("clientId").asString()))
                .findFirst().orElseThrow();
        ((ArrayNode) entry.required("optionalClientScopes")).add(scope);
    }

    private static void assertBillingAudience(String token, boolean included) {
        var audience = principal(token).required("aud");
        assertEquals(included, audience.isArray()
                ? audience.valueStream().anyMatch(value -> "billing".equals(value.asString()))
                : "billing".equals(audience.asString()));
    }

    private static List<String> scopes(String token) {
        return List.of(principal(token).required("scope").asString().split(" "));
    }

    private static Invoice invoice(String state) throws Exception {
        var invoice = new Invoice(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        try (var db = fixture.apps.connection("billing")) {
            BillingPaymentSchemaIT.seedInvoice(db, invoice.id(), invoice.term(), invoice.student(), state, DUE_AT);
        }
        return invoice;
    }

    private static JsonNode ownership(UUID invoice) throws Exception {
        return expect(get(billing, path(invoice.toString()), integration), 200);
    }

    private static void assertInvoice(Invoice invoice, JsonNode value, String state) throws Exception {
        assertEquals(FIELDS, Set.copyOf(value.propertyNames()));
        assertEquals(invoice.id(), id(value, "invoiceId"));
        assertEquals(invoice.student(), id(value, "studentId"));
        assertEquals(invoice.term(), id(value, "termId"));
        assertEquals(state, value.required("status").asString());
        assertEquals(timestamp(invoice.id(), "updated_at"), value.required("updatedAt").asString());
    }

    private static String timestamp(UUID invoice, String column) throws Exception {
        try (var db = fixture.apps.connection("billing"); var query = db.prepareStatement(
                "SELECT " + column + " FROM invoices WHERE invoice_id=?")) {
            query.setObject(1, invoice);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                return rows.getObject(1, OffsetDateTime.class).toInstant().toString();
            }
        }
    }

    private static String path(String invoice) {
        return "/internal/v1/invoices/" + invoice + "/ownership";
    }

    private static void error(String invoice, String token, int status, String code) throws Exception {
        var body = expect(get(billing, path(invoice), token), status);
        assertEquals(code, body.required("code").asString());
        assertEquals(Set.of("code", "message", "traceId"), Set.copyOf(body.propertyNames()));
    }

    private record Invoice(UUID id, UUID term, UUID student) {}
}
