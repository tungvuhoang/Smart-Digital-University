package vn.sdu.infrastructure;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class PaymentIncidentRehearsal implements AutoCloseable {
    private static final JsonMapper JSON = JsonMapper.shared();
    private static final String ACCOUNTING = AccountingSimulatorFixture.NAMESPACE;
    private final RecoveryFixture fixture;
    private final RecoveryCheckpoint.Manifest checkpoint;
    private final RecoveryRehearsal recovery;
    private final FoundationCompose target;

    PaymentIncidentRehearsal(RecoveryFixture fixture, Path runtime, RecoveryCheckpoint.Manifest checkpoint) throws Exception {
        this.fixture = fixture;
        this.checkpoint = checkpoint;
        recovery = new RecoveryRehearsal(fixture, runtime, checkpoint, "payment-incident");
        target = recovery.target;
    }

    Resolution detectAndResolve() throws Exception {
        recovery.provision(fixture.evidence);
        for (String owner : RecoveryFixture.OWNERS) {
            recovery.restoreDatabase(owner, owner.equals("billing") ? "billing-before-payment" : owner + "_db");
        }
        var beforePayment = read("billing-before-payment.json");
        var posted = read("payment-posted.json");
        var original = read("billing-payment-owner.json");
        var ledger = posted.required("acceptance");
        assertLocalPaymentMissing(beforePayment.required("invoice"));
        assertEquals("PAID", original.at("/invoice/status").asString());
        for (String field : new String[]{"invoice_id", "closure_id", "fee_policy_id", "amount_vnd", "total_credits", "issued_at"}) {
            assertEquals(beforePayment.at("/invoice/" + field), original.at("/invoice/" + field), field);
        }

        target.start("keycloak");
        target.start("gateway");
        assertMutationWorkersStopped();
        var claims = RecoveryFixture.principal(target.systemAdminToken());
        var source = read("checkpoint.json");
        assertEquals(source.required("operatorSubject"), claims.required("sub"));
        assertEquals(source.required("issuer"), claims.required("iss"));
        assertTrue(claims.at("/realm_access/roles").valueStream().anyMatch(role -> "SYSTEM_ADMIN".equals(role.asString())));
        target.stop("gateway");
        target.start("legacy-accounting-soap");
        String readBack = fixture.soapStatus(target);
        var incomplete = response(readBack);
        incomplete.removeChild(incomplete.getElementsByTagNameNS(ACCOUNTING, "acceptedReference").item(0));
        assertThrows(AssertionError.class, () -> verifyPosted(incomplete, ledger));
        assertEquals(ledger, JSON.readTree(fixture.ledger(target)));
        verifyPosted(response(readBack), ledger);
        assertLedger(ledger);

        UUID incidentId = UUID.randomUUID();
        Path audit = recovery.audit.resolve("incident.json");
        var incident = JSON.valueToTree(Map.ofEntries(
                Map.entry("at", Instant.now().toString()), Map.entry("incidentId", incidentId.toString()),
                Map.entry("correlationId", fixture.checkpointId.toString()), Map.entry("actor", claims.required("sub")),
                Map.entry("issuer", claims.required("iss")), Map.entry("mismatch", "LOCAL_PAYMENT_MISSING_REMOTE_POSTED"),
                Map.entry("checkpointA", fixture.checkpointId + "-before-payment"), Map.entry("checkpointACut", beforePayment.required("cut")),
                Map.entry("checkpointB", fixture.checkpointId.toString()), Map.entry("checkpointBCut", checkpoint.cut().toString()),
                Map.entry("manifestSha256", checkpoint.manifestHash()), Map.entry("invoiceAtA", beforePayment.required("invoice")),
                Map.entry("invoiceAtB", original.required("invoice")), Map.entry("ledger", ledger),
                Map.entry("incompleteReadBackRejected", true)));
        assertThrows(IOException.class, () -> RecoveryCheckpoint.writeDurably(recovery.audit, incident.toString()));
        assertThrows(IOException.class, () -> requireAudit(audit, incident));
        assertLocalPaymentMissing(beforePayment.required("invoice"));
        RecoveryCheckpoint.writeDurably(audit, incident.toString());
        RecoveryCheckpoint.writeDurably(recovery.audit.resolve("before-remediation-read-back.xml"), readBack);
        String incidentHash = RecoveryCheckpoint.sha256(audit);
        target.stop("legacy-accounting-soap");
        target.start("legacy-accounting-soap");
        requireAudit(audit, incident);
        assertLedger(ledger);

        assertTrue(recovery.ingressBlocked());
        assertMutationWorkersStopped();
        RecoveryCheckpoint.verify(fixture.evidence, checkpoint.manifestHash());
        // All other owners already hold set B, including the untouched POSTED ledger.
        recovery.restoreDatabase("billing", "billing_db");
        assertEquals(original, JSON.readTree(fixture.billingPaymentEvidence(target)));
        assertLedger(ledger);

        target.start("rabbitmq");
        target.start("billing-service");
        target.start("gateway");
        assertTrue(target.command("ps", "--status", "running", "--services", "camel-esb").isBlank());
        String finance = target.financeAdminToken();
        assertEquals(posted.required("financeSubject"), RecoveryFixture.principal(finance).required("sub"));
        var retry = target.request("POST", fixture.paymentPath(), finance, "{}", Map.of("Idempotency-Key", fixture.paymentKey));
        RecoveryReconciliation.assertSameResponse(fixture.originalPayment, retry);
        target.stop("gateway");
        assertEquals(original, JSON.readTree(fixture.billingPaymentEvidence(target)));
        assertEquals("1", target.billingSql("SELECT count(*) FROM payments"));
        assertEquals("1", target.billingSql("SELECT count(*) FROM outbox_events WHERE event_type='PaymentRecorded.v1'"));
        assertLedger(ledger);
        String after = fixture.soapStatus(target);
        verifyPosted(response(after), ledger);
        RecoveryCheckpoint.writeDurably(recovery.audit.resolve("after-remediation-read-back.xml"), after);
        assertEquals(incidentHash, RecoveryCheckpoint.sha256(audit));
        String reference = ledger.required("accepted_reference").asString();
        recovery.stage("resolution", Map.of("incidentId", incidentId, "incidentSha256", incidentHash,
                "actor", claims.required("sub"), "remediation", "VERIFIED_COORDINATED_SET_B", "paymentId", fixture.payment,
                "originalEventId", original.at("/event/event_id"), "acceptedReference", reference, "ledgerRows", 1,
                "sameKeyResponse", true));
        return new Resolution(fixture.payment, reference, 1, audit);
    }

    private void assertLocalPaymentMissing(JsonNode invoiceAtA) throws Exception {
        assertTrue(recovery.ingressBlocked());
        assertMutationWorkersStopped();
        assertEquals("ISSUED", invoiceAtA.required("status").asString());
        assertEquals(invoiceAtA, JSON.readTree(target.billingSql("SELECT to_jsonb(i) FROM invoices i WHERE invoice_id='"
                + fixture.invoice + "'")));
        assertEquals("0", target.billingSql("SELECT count(*) FROM payments"));
        assertEquals("0", target.billingSql("SELECT count(*) FROM idempotency_requests"));
        assertEquals("0", target.billingSql("SELECT count(*) FROM outbox_events WHERE event_type='PaymentRecorded.v1'"));
    }

    private void assertMutationWorkersStopped() throws Exception {
        assertTrue(target.command("ps", "--status", "running", "--services", "billing-service", "camel-esb").isBlank());
    }

    private void assertLedger(JsonNode expected) throws Exception {
        assertEquals("1", target.ownerSql("legacy_accounting", "SELECT count(*) FROM ledger_records"));
        assertEquals(expected, JSON.readTree(fixture.ledger(target)));
    }

    private static void requireAudit(Path audit, JsonNode expected) throws IOException {
        assertEquals(expected, JSON.readTree(Files.readString(audit)));
    }

    private static Element response(String xml) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        var document = factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
        var responses = document.getElementsByTagNameNS(ACCOUNTING, "GetPaymentStatusResponse");
        assertEquals(1, responses.getLength());
        return (Element) responses.item(0);
    }

    private static void verifyPosted(Element response, JsonNode ledger) {
        assertEquals("POSTED", field(response, "status"));
        assertEquals(ledger.required("payment_id").asString(), field(response, "paymentId"));
        assertEquals(ledger.required("invoice_id").asString(), field(response, "invoiceId"));
        assertEquals(ledger.required("amount_vnd").asLong(), Long.parseLong(field(response, "amountVnd")));
        assertEquals(time(ledger.required("paid_at").asString()), time(field(response, "paidAt")));
        assertEquals(ledger.required("accepted_reference").asString(), field(response, "acceptedReference"));
        assertEquals(time(ledger.required("accepted_at").asString()), time(field(response, "acceptedAt")));
    }

    private static Instant time(String value) {
        return OffsetDateTime.parse(value).toInstant();
    }

    private static String field(Element response, String name) {
        var fields = response.getElementsByTagNameNS(ACCOUNTING, name);
        assertEquals(1, fields.getLength(), name);
        String value = fields.item(0).getTextContent();
        assertFalse(value.isBlank(), name);
        return value;
    }

    private JsonNode read(String name) throws IOException {
        return JSON.readTree(Files.readString(fixture.evidence.resolve(name)));
    }

    @Override
    public void close() throws Exception {
        recovery.close();
    }

    record Resolution(UUID paymentId, String acceptedReference, int ledgerRows, Path incidentAudit) {}
}
