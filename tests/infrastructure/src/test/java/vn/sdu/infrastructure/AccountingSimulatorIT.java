package vn.sdu.infrastructure;

import java.io.IOException;
import java.io.StringReader;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.AccountingSimulatorFixture.*;

class AccountingSimulatorIT {
    private static final String PAID_AT = "2026-12-07T01:02:03.123456Z";
    @TempDir Path directory;

    @Test
    void concurrentDuplicateLossAndRestartPreserveOriginalAcceptance() throws Exception {
        try (var simulator = new AccountingSimulatorFixture(directory)) {
            simulator.startDatabase();
            simulator.launch(0);
            UUID payment = UUID.randomUUID();
            UUID invoice = UUID.randomUUID();
            int port = simulator.endpoint().getPort();
            String request = payment(payment, invoice, 450_000, PAID_AT);
            String reference;
            String acceptance;
            try (var client = HttpClient.newHttpClient()) {
                assertThrows(IOException.class, () -> client.send(simulator.request("SubmitPayment", request, true),
                        info -> {
                            assertEquals(200, info.statusCode());
                            throw new java.io.UncheckedIOException(new IOException("Response discarded by caller"));
                        }));
                try (var db = simulator.connect("legacy_accounting_runtime");
                     var query = db.prepareStatement("SELECT accepted_reference, accepted_at FROM ledger_records WHERE payment_id=?")) {
                    query.setObject(1, payment);
                    try (var row = query.executeQuery()) {
                        assertTrue(row.next());
                        reference = row.getString(1);
                        acceptance = row.getObject(2, java.time.OffsetDateTime.class).toInstant().toString();
                        assertFalse(row.next());
                    }
                }
            }
            simulator.stop();
            try (var client = HttpClient.newHttpClient()) {
                assertThrows(IOException.class, () -> client.send(simulator.request("GetPaymentStatus",
                        status(payment), true), HttpResponse.BodyHandlers.discarding()));
            }
            simulator.launch(port);
            var duplicate = simulator.send("SubmitPayment", request);
            assertEquals(200, duplicate.statusCode());
            assertEquals(reference, value(duplicate.body(), "acceptedReference"));
            assertEquals(java.time.Instant.parse(acceptance),
                    java.time.Instant.parse(value(duplicate.body(), "acceptedAt")));
            var posted = simulator.send("GetPaymentStatus", status(payment));
            assertEquals("POSTED", value(posted.body(), "status"));
            assertEquals(payment.toString(), value(posted.body(), "paymentId"));
            assertEquals(invoice.toString(), value(posted.body(), "invoiceId"));
            assertEquals("450000", value(posted.body(), "amountVnd"));
            assertEquals(PAID_AT, value(posted.body(), "paidAt"));
            assertEquals(reference, value(posted.body(), "acceptedReference"));

            String fresh = payment(UUID.randomUUID(), UUID.randomUUID(), 900_000, PAID_AT);
            var barrier = new CyclicBarrier(6);
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                var responses = new ArrayList<java.util.concurrent.Future<HttpResponse<String>>>();
                for (int i = 0; i < 6; i++) {
                    responses.add(pool.submit(() -> {
                        barrier.await(10, TimeUnit.SECONDS);
                        return simulator.send("SubmitPayment", fresh);
                    }));
                }
                String first = responses.getFirst().get(20, TimeUnit.SECONDS).body();
                for (var response : responses) {
                    var duplicateResponse = response.get(20, TimeUnit.SECONDS);
                    assertEquals(200, duplicateResponse.statusCode());
                    assertEquals(value(first, "acceptedReference"), value(duplicateResponse.body(), "acceptedReference"));
                    assertEquals(value(first, "acceptedAt"), value(duplicateResponse.body(), "acceptedAt"));
                }
            }
            try (var db = simulator.connect("legacy_accounting_runtime"); var sql = db.createStatement()) {
                try (var rows = sql.executeQuery("SELECT count(*) FROM ledger_records")) {
                    assertTrue(rows.next());
                    assertEquals(2, rows.getInt(1));
                }
                assertEquals("42501", assertThrows(SQLException.class,
                        () -> sql.executeUpdate("UPDATE ledger_records SET amount_vnd = 1")).getSQLState());
                assertEquals("42501", assertThrows(SQLException.class,
                        () -> sql.executeUpdate("DELETE FROM ledger_records")).getSQLState());
            }
        }
    }

    @Test
    void validatesContractAndReturnsTypedBusinessConflicts() throws Exception {
        try (var simulator = new AccountingSimulatorFixture(directory)) {
            simulator.startDatabase();
            simulator.launch(0);
            UUID payment = UUID.randomUUID();
            UUID invoice = UUID.randomUUID();
            String request = payment(payment, invoice, 450_000, PAID_AT);
            try (var client = HttpClient.newHttpClient()) {
                assertEquals(401, client.send(simulator.request("SubmitPayment", request, false),
                        HttpResponse.BodyHandlers.discarding()).statusCode());
            }
            assertEquals("NOT_FOUND", value(simulator.send("GetPaymentStatus", status(payment)).body(), "status"));
            assertFault(simulator.send("SubmitPayment", request.replace("<paidAt>" + PAID_AT + "</paidAt>", "")),
                    "SCHEMA_VALIDATION_FAILED");
            for (String invalid : new String[]{request.replace(NAMESPACE, "urn:unexpected"),
                    request.replace(SOAP, "http://www.w3.org/2003/05/soap-envelope"),
                    "<!DOCTYPE Envelope>" + request, request + "x".repeat(65536)}) {
                assertTrue(simulator.send("SubmitPayment", invalid).statusCode() >= 400);
            }
            assertEquals("NOT_FOUND", value(simulator.send("GetPaymentStatus", status(payment)).body(), "status"));
            assertEquals(200, simulator.send("SubmitPayment", request).statusCode());
            assertFault(simulator.send("SubmitPayment", payment(payment, invoice, 450_001, PAID_AT)),
                    "IDEMPOTENCY_CONFLICT");
            assertFault(simulator.send("SubmitPayment", payment(payment, invoice, 450_000,
                    "2026-12-07T01:02:03.123457Z")), "IDEMPOTENCY_CONFLICT");
            assertFault(simulator.send("SubmitPayment", payment(UUID.randomUUID(), invoice, 450_000, PAID_AT)),
                    "INVOICE_ALREADY_POSTED");
        }
    }

    private static void assertFault(HttpResponse<String> response, String code) throws Exception {
        assertEquals(500, response.statusCode());
        assertEquals(code, value(response.body(), "code"));
    }

    private static String value(String xml, String name) throws Exception {
        var factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        var reader = factory.createXMLStreamReader(new StringReader(xml));
        try {
            while (reader.hasNext()) {
                if (reader.next() == XMLStreamConstants.START_ELEMENT
                        && NAMESPACE.equals(reader.getNamespaceURI()) && name.equals(reader.getLocalName())) {
                    return reader.getElementText();
                }
            }
            throw new AssertionError("Missing SOAP field " + name);
        } finally {
            reader.close();
        }
    }
}
