package vn.sdu.billing.adapters.messaging;

import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.billing.adapters.persistence.DraftRepository.Transition;
import vn.sdu.billing.domain.EnrollmentLifecycle;

public final class InvoiceIssuedOutbox {
    private static final String TYPE = "InvoiceIssued.v1";
    private static final String ROUTE = "university.billing.invoice-issued.v1";
    private static final JsonMapper JSON = new JsonMapper();
    private final JdbcTemplate jdbc;

    public InvoiceIssuedOutbox(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void enqueue(UUID invoice, UUID student, EnrollmentLifecycle term, Transition transition,
                        int credits, long amount, UUID correlation) {
        UUID event = UUID.randomUUID();
        String issuedAt = transition.at().toString();
        var envelope = JSON.createObjectNode().put("eventId", event.toString()).put("eventType", TYPE)
                .put("occurredAt", issuedAt).put("correlationId", correlation.toString()).putNull("causationId")
                .put("aggregateType", "Invoice").put("aggregateId", invoice.toString())
                .put("aggregateVersion", transition.version()).put("producer", "billing-service");
        envelope.putObject("data").put("invoiceId", invoice.toString()).put("studentId", student.toString())
                .put("termId", term.termId().toString()).put("closureId", term.closureId().toString())
                .put("feePolicyId", term.feePolicyId().toString()).put("status", "ISSUED")
                .put("totalCredits", credits).put("amountVnd", amount).put("currency", "VND")
                .put("dueAt", term.dueAt().toString()).put("issuedAt", issuedAt)
                .putNull("paidAt").putNull("paymentId");
        int inserted = jdbc.update("""
                INSERT INTO outbox_events(event_id,event_type,aggregate_type,aggregate_id,aggregate_version,
                    routing_key,correlation_id,payload,payload_hash,occurred_at,status,next_attempt_at)
                VALUES (?,?,'Invoice',?,?,?,?,?::jsonb,?,?,'PENDING',clock_timestamp())
                """, event, TYPE, invoice, transition.version(), ROUTE, correlation,
                envelope.toString(), InboxEventValidator.canonicalHash(envelope), transition.at().atOffset(ZoneOffset.UTC));
        if (inserted != 1) throw new IllegalStateException("InvoiceIssued outbox event was not recorded");
    }
}
