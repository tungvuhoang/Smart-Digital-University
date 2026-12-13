package vn.sdu.infrastructure;

import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.AnalyticsInboxIT.*;

class OverduePaymentIT {
    private static final long AMOUNT = Math.multiplyExact(24L, 375_299_968_947_541L);
    @TempDir Path directory;

    @Test
    void evaluatesWithoutAnEventAndRetainsViolationAfterPaymentAndRestart() throws Exception {
        var fixture = new AnalyticsRuntimeFixture(directory);
        var database = new BillingSchemaDatabase(directory);
        try (var pg = database.postgres(); var broker = new CoreRecoveryBroker(directory.resolve("rabbit"))) {
            pg.start();
            String host = pg.getHost();
            int port = pg.getMappedPort(5432);
            fixture.migrate(host, port);
            UUID draft = UUID.randomUUID();
            UUID voided = UUID.randomUUID();
            var billingMigrations = Path.of(System.getProperty("sdu.repository.root"), "services/billing/src/main/resources/db/migration");
            database.flyway(pg, billingMigrations, "6").migrate();
            try (var billing = database.connect(pg,"billing_db","billing_migration")) {
                String past = "2026-12-06T00:00:00Z";
                BillingPaymentSchemaIT.seedInvoice(billing,draft,UUID.randomUUID(),UUID.randomUUID(),"DRAFT",past);
                BillingPaymentSchemaIT.seedInvoice(billing,voided,UUID.randomUUID(),UUID.randomUUID(),"VOID",past);
                assertEquals(0L,scalar(billing,"SELECT count(*) FROM outbox_events WHERE aggregate_id IN (?::uuid,?::uuid)",
                        draft.toString(),voided.toString()));
            }
            broker.start();
            var first = fixture.launch(host,port,broker);
            var second = fixture.launch(host,port,broker);
            try (var db = database.connect(pg,"analytics_db","analytics_runtime");
                 var session = broker.connect(); var channel = session.createChannel()) {
                var due = Instant.now().plusSeconds(35).truncatedTo(ChronoUnit.SECONDS);
                var issued = issue(due);
                var paid = payment(issued);
                String invoice = issued.required("aggregateId").asString();
                var outOfOrder = issue(Instant.now().minusSeconds(120));
                var paidFirst = payment(outOfOrder);
                send(broker,channel,paidFirst);
                // Two consumers can commit in a different order from the broker's publish confirms.
                BillingInboxFixture.await("PAID receipt committed before stale issuance", () ->
                        "APPLIED".equals(scalar(db, "SELECT outcome FROM inbox_events WHERE event_id=?::uuid",
                                paidFirst.required("eventId").asString())));
                send(broker,channel,outOfOrder);
                send(broker,channel,issued);
                awaitCount(db,"inbox_events",3);
                assertEquals(0L,scalar(db,"SELECT count(*) FROM alerts"));
                assertEquals("PAID", scalar(db,"SELECT status FROM invoice_projection WHERE invoice_id=?::uuid",outOfOrder.required("aggregateId").asString()));
                assertEquals(1L,scalar(db,"SELECT count(*) FROM inbox_events WHERE outcome='IGNORED_STALE'"));
                var deadline = System.nanoTime() + java.time.Duration.ofSeconds(100).toNanos();
                while (System.nanoTime() < deadline && scalar(db,"SELECT alert_id FROM alerts WHERE resource_key=?",invoice)==null) {
                    Thread.sleep(150);
                }
                assertEquals(1L,scalar(db,"SELECT count(*) FROM alerts WHERE resource_key=?",invoice));
                assertEquals(true,scalar(db,"SELECT detected_at>=(evidence->>'dueAt')::timestamptz FROM alerts WHERE resource_key=?",invoice));
                String evidence = (String)scalar(db,"SELECT evidence::text FROM alerts WHERE resource_key=?",invoice);
                assertEquals(AMOUNT,JSON.readTree(evidence).required("amountVnd").asLong());
                assertEquals(0L,scalar(db,"SELECT count(*) FROM invoice_projection WHERE invoice_id IN (?::uuid,?::uuid)",
                        draft.toString(),voided.toString()));
                assertEquals(0L,scalar(db,"SELECT count(*) FROM alerts WHERE resource_key IN (?,?)",
                        draft.toString(),voided.toString()));
                var conflict = issued.deepCopy().put("eventId",UUID.randomUUID().toString());
                conflict.withObject("/data").put("amountVnd",1L);
                send(broker,channel,paid);
                send(broker,channel,paid);
                send(broker,channel,conflict);
                awaitCount(db,"inbox_events",4);
                awaitCount(db,"dead_messages",1);
                assertEquals("RESOLVED",scalar(db,"SELECT status FROM alerts WHERE resource_key=?",invoice));
                assertEquals(evidence,scalar(db,"SELECT evidence::text FROM alerts WHERE resource_key=?",invoice));
                assertNotNull(scalar(db,"SELECT resolved_at FROM alerts WHERE resource_key=?",invoice));
                AnalyticsRuntimeFixture.stop(first);
                first = fixture.launch(host,port,broker);
                assertEquals(evidence,scalar(db,"SELECT evidence::text FROM alerts WHERE resource_key=?",invoice));
                var overdue = issue(Instant.now().minusSeconds(1));
                send(broker,channel,overdue);
                send(broker,channel,payment(overdue));
                awaitCount(db,"inbox_events",6);
                assertEquals(0L,scalar(db,"SELECT count(*) FROM alerts WHERE status='OPEN'"));
                var raceDue = Instant.now().plusSeconds(15);
                var racing = issue(raceDue);
                var witness = issue(raceDue);
                String racingId = racing.required("aggregateId").asString();
                String witnessId = witness.required("aggregateId").asString();
                send(broker,channel,racing);
                send(broker,channel,witness);
                awaitCount(db,"inbox_events",8);
                try (var lock = database.connect(pg,"analytics_db","analytics_runtime")) {
                    lock.setAutoCommit(false);
                    assertEquals("ISSUED",scalar(lock,"SELECT status FROM invoice_projection WHERE invoice_id=?::uuid FOR UPDATE",racingId));
                    send(broker,channel,payment(racing));
                    BillingInboxFixture.await("Payment waiting on invoice lock", () -> (boolean) scalar(lock,"""
                            SELECT EXISTS(SELECT 1 FROM pg_locks WHERE NOT granted
                                AND pg_backend_pid()=ANY(pg_blocking_pids(pid)))
                            """));
                    BillingInboxFixture.await("race invoice now due", () -> (boolean) scalar(db,"""
                            SELECT due_at<=clock_timestamp() FROM invoice_projection WHERE invoice_id=?::uuid
                            """,racingId));
                    var contender = fixture.launch(host,port,broker);
                    try {
                        BillingInboxFixture.await("scheduler passed locked invoice", () ->
                                "OPEN".equals(scalar(db,"SELECT status FROM alerts WHERE resource_key=?",witnessId)));
                        lock.commit();
                        awaitCount(db,"inbox_events",9);
                        assertEquals("PAID",scalar(db,"SELECT status FROM invoice_projection WHERE invoice_id=?::uuid",racingId));
                        assertEquals(0L,scalar(db,"SELECT count(*) FROM alerts WHERE resource_key=?",racingId));
                    } finally {
                        AnalyticsRuntimeFixture.stop(contender);
                    }
                }
            } finally {
                AnalyticsRuntimeFixture.stop(first);
                AnalyticsRuntimeFixture.stop(second);
            }
        }
    }

    private static ObjectNode issue(Instant due) throws Exception {
        due = due.truncatedTo(ChronoUnit.SECONDS);
        var event=event("invoice-issued-v1").put("eventId",UUID.randomUUID().toString())
                .put("aggregateId",UUID.randomUUID().toString()).put("occurredAt",due.minusSeconds(120).toString());
        var data=event.withObject("/data");
        data.put("invoiceId",event.required("aggregateId").asString()).put("studentId",UUID.randomUUID().toString())
                .put("termId",UUID.randomUUID().toString()).put("dueAt",due.toString())
                .put("issuedAt",due.minusSeconds(120).toString()).put("totalCredits",24).put("amountVnd",AMOUNT);
        return event;
    }

    private static ObjectNode payment(ObjectNode issued) throws Exception {
        var event=event("payment-recorded-v1").put("eventId",UUID.randomUUID().toString())
                .put("aggregateId",issued.required("aggregateId").asString());
        var data=issued.withObject("/data").deepCopy();
        String paidAt=Instant.parse(data.required("issuedAt").asString()).plusSeconds(60).toString();
        data.put("status","PAID").put("paidAt",paidAt).put("paymentId",UUID.randomUUID().toString())
                .put("invoiceVersion",3).put("paymentMethod","SIMULATED");
        event.set("data",data);
        return event.put("occurredAt",paidAt);
    }

    private static void send(CoreRecoveryBroker broker,com.rabbitmq.client.Channel channel,ObjectNode event) throws Exception {
        String route = event.required("eventType").asString().equals("InvoiceIssued.v1") ? "invoice-issued" : "payment-recorded";
        broker.replay(channel,"university.billing."+route+".v1",properties(event),JSON.writeValueAsBytes(event));
    }

    static Object scalar(Connection db,String query,String... ids) throws Exception {
        try (var statement=db.prepareStatement(query)) {
            for (int i=0;i<ids.length;i++) statement.setObject(i+1,ids[i]);
            try (var rows=statement.executeQuery()) { return rows.next()?rows.getObject(1):null; }
        }
    }
}
