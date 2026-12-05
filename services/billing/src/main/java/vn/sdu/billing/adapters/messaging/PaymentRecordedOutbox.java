package vn.sdu.billing.adapters.messaging;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.billing.adapters.persistence.PaymentRepository.Invoice;

public final class PaymentRecordedOutbox {
    private static final String TYPE = "PaymentRecorded.v1";
    private static final String ROUTE = "university.billing.payment-recorded.v1";
    private static final JsonMapper JSON = new JsonMapper();
    private final JdbcTemplate jdbc;

    public PaymentRecordedOutbox(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void enqueue(UUID payment, Invoice invoice, long version, OffsetDateTime paidAt, UUID correlation) {
        UUID event = UUID.randomUUID();
        String timestamp = paidAt.toInstant().toString();
        var envelope = JSON.createObjectNode().put("eventId", event.toString()).put("eventType", TYPE)
                .put("occurredAt", timestamp).put("correlationId", correlation.toString()).putNull("causationId")
                .put("aggregateType", "Invoice").put("aggregateId", invoice.id().toString())
                .put("aggregateVersion", version).put("producer", "billing-service");
        envelope.putObject("data").put("invoiceId", invoice.id().toString()).put("paymentId", payment.toString())
                .put("studentId", invoice.studentId().toString()).put("termId", invoice.termId().toString())
                .put("closureId", invoice.closureId().toString()).put("feePolicyId", invoice.feePolicyId().toString())
                .put("status", "PAID").put("invoiceVersion", version).put("totalCredits", invoice.credits())
                .put("amountVnd", invoice.amountVnd()).put("currency", invoice.currency())
                .put("paymentMethod", "SIMULATED").put("dueAt", invoice.dueAt().toInstant().toString())
                .put("issuedAt", invoice.issuedAt().toInstant().toString()).put("paidAt", timestamp);
        int inserted = jdbc.update("""
                INSERT INTO outbox_events(event_id,event_type,aggregate_type,aggregate_id,aggregate_version,
                    routing_key,correlation_id,payload,payload_hash,occurred_at,status,next_attempt_at)
                VALUES (?,?,'Invoice',?,?,?,?,?::jsonb,?,?,'PENDING',clock_timestamp())
                """, event, TYPE, invoice.id(), version, ROUTE, correlation, envelope.toString(),
                InboxEventValidator.canonicalHash(envelope), paidAt);
        if (inserted != 1) throw new IllegalStateException("PaymentRecorded outbox event was not recorded");
    }
}
