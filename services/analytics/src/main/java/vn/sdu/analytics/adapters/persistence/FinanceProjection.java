package vn.sdu.analytics.adapters.persistence;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.analytics.adapters.messaging.InboxEvent;
import vn.sdu.analytics.domain.OverduePaymentRule;

public final class FinanceProjection {
    private static final String RULE = "OVERDUE_PAYMENT";
    private static final JsonMapper JSON = new JsonMapper();
    private static final List<String> IDENTITY = List.of("studentId","termId","closureId","feePolicyId",
            "totalCredits","amountVnd","currency");
    private final JdbcTemplate jdbc;
    private final AlertRepository alerts;

    public FinanceProjection(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        alerts = new AlertRepository(jdbc);
    }

    public String conflict(InboxEvent event, InboxRepository.Head head) {
        if (head != null && event.version() != head.version()) {
            var older = event.version() < head.version() ? event.data() : head.data();
            var newer = event.version() < head.version() ? head.data() : event.data();
            if (!"ISSUED".equals(text(older,"status")) || !"PAID".equals(text(newer,"status"))
                    || IDENTITY.stream().anyMatch(field -> !older.required(field).equals(newer.required(field)))
                    || !at(older,"dueAt").isEqual(at(newer,"dueAt"))
                    || !at(older,"issuedAt").isEqual(at(newer,"issuedAt"))) {
                return "INVOICE_STATE_CONFLICT";
            }
        }
        var data = event.data();
        var student = id(data,"studentId");
        var term = id(data,"termId");
        lock("invoice:" + student + ":" + term);
        var payment = optionalId(data,"paymentId");
        if (payment != null) lock("payment:" + payment);
        boolean collision = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM invoice_projection WHERE invoice_id<>?
                    AND ((student_id=? AND term_id=?) OR payment_id=?))
                """, Boolean.class, event.aggregateId(), student, term, payment));
        return collision ? "INVOICE_IDENTITY_CONFLICT" : null;
    }

    private void lock(String key) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", row -> {}, key);
    }

    public void apply(InboxEvent event) {
        var data = event.data();
        var invoice = new Invoice(event.aggregateId(),id(data,"studentId"),id(data,"termId"),
                text(data,"status"),data.required("amountVnd").asLong(),at(data,"dueAt"));
        jdbc.update("""
                INSERT INTO invoice_projection(invoice_id,student_id,term_id,status,amount_vnd,total_credits,
                    due_at,paid_at,payment_id,aggregate_version,payload_hash,updated_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT (invoice_id) DO UPDATE SET status=excluded.status,paid_at=excluded.paid_at,
                    payment_id=excluded.payment_id,aggregate_version=excluded.aggregate_version,
                    payload_hash=excluded.payload_hash,updated_at=excluded.updated_at
                """, invoice.id(),invoice.student(),invoice.term(),invoice.status(),invoice.amount(),
                data.required("totalCredits").asInt(),invoice.dueAt(),data.required("paidAt").isNull() ? null : at(data,"paidAt"),
                optionalId(data,"paymentId"),event.version(),event.dataHash(),OffsetDateTime.parse(event.occurredAt()));
        evaluate(invoice, clock());
    }

    public int evaluateDue() {
        var invoices = jdbc.query("""
                SELECT invoice_id,student_id,term_id,i.status,amount_vnd,due_at FROM invoice_projection i
                WHERE i.status='ISSUED' AND due_at<=statement_timestamp()
                  AND EXISTS (SELECT 1 FROM alert_rules WHERE rule_code='OVERDUE_PAYMENT' AND enabled AND rule_version=1)
                  AND NOT EXISTS (SELECT 1 FROM alerts a WHERE a.rule_code='OVERDUE_PAYMENT' AND a.resource_key=i.invoice_id::text)
                ORDER BY due_at,invoice_id LIMIT 100 FOR UPDATE OF i SKIP LOCKED
                """, (row,index) -> new Invoice(row.getObject(1,UUID.class),row.getObject(2,UUID.class),
                row.getObject(3,UUID.class),row.getString(4),row.getLong(5),row.getObject(6,OffsetDateTime.class)));
        var now = clock();
        invoices.forEach(invoice -> evaluate(invoice,now));
        return invoices.size();
    }

    private OffsetDateTime clock() {
        return jdbc.queryForObject("SELECT clock_timestamp()",OffsetDateTime.class);
    }

    private void evaluate(Invoice invoice, OffsetDateTime now) {
        String key = invoice.id().toString();
        if ("PAID".equals(invoice.status())) {
            alerts.resolve(RULE,key,now);
        } else if (OverduePaymentRule.applies(invoice.status(),invoice.dueAt().toInstant(),now.toInstant())) {
            var evidence = JSON.createObjectNode().put("invoiceId",key).put("studentId",invoice.student().toString())
                    .put("termId",invoice.term().toString()).put("amountVnd",invoice.amount()).put("currency","VND")
                    .put("invoiceStatus","ISSUED").put("dueAt",invoice.dueAt().toInstant().toString())
                    .put("evaluatedAt",now.toInstant().toString());
            alerts.open(RULE,key,invoice.student(),invoice.term(),"WARNING",evidence,now);
        }
    }

    private static String text(JsonNode data,String field) { return data.required(field).asString(); }
    private static UUID id(JsonNode data,String field) { return UUID.fromString(text(data,field)); }
    private static UUID optionalId(JsonNode data,String field) { return data.required(field).isNull() ? null : id(data,field); }
    private static OffsetDateTime at(JsonNode data,String field) { return OffsetDateTime.parse(text(data,field)); }
    private record Invoice(UUID id,UUID student,UUID term,String status,long amount,OffsetDateTime dueAt) {}
}
