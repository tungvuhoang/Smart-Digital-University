package vn.sdu.integration.application;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import vn.sdu.integration.adapters.persistence.IngressRepository;
import vn.sdu.integration.domain.EventJson;

@Service
public class IntegrationIngress {
    private final IngressRepository repository;
    private final TransactionTemplate transactions;

    public IntegrationIngress(IngressRepository repository, JdbcTransactionManager manager) {
        this.repository = repository;
        transactions = new TransactionTemplate(manager);
    }

    public void accept(IntegrationEvent event, String source, String rawHash) {
        transactions.executeWithoutResult(transaction -> {
            repository.configureTransaction();
            repository.lock("event", event.eventId().toString());
            String existing = repository.envelopeHash(event.eventId());
            if (existing != null) {
                if (!existing.equals(event.envelopeHash())) {
                    repository.quarantine(event.eventId(), source, event.routingKey(), rawHash, "EVENT_ID_CONFLICT");
                }
                return;
            }
            repository.lock("aggregate", event.aggregateType() + ":" + event.aggregateId());
            repository.lock("resource", event.target() + ":" + event.resourceKey());
            var head = repository.head(event);
            if (repository.hasVersionConflict(event)) {
                repository.quarantine(event.eventId(), source, event.routingKey(), rawHash,
                        "AGGREGATE_VERSION_CONFLICT");
                return;
            }
            if (head != null && head.desiredVersion() >= event.desiredVersion()) {
                repository.receipt(event, head.desiredVersion() == event.desiredVersion()
                        ? "IGNORED_EQUAL" : "IGNORED_STALE");
                return;
            }
            UUID targetId = head == null ? UUID.randomUUID() : head.id();
            long statusVersion = head == null ? 1 : Math.incrementExact(head.statusVersion());
            UUID taskId = UUID.randomUUID();
            OffsetDateTime now = repository.now();
            repository.receipt(event, "APPLIED");
            repository.apply(event, targetId, taskId, statusVersion, now);
            enqueueStatus(event, targetId, taskId, statusVersion, now);
        });
    }

    public void quarantine(UUID eventId, String source, String route, String rawHash, String reason) {
        transactions.executeWithoutResult(transaction -> {
            repository.configureTransaction();
            repository.quarantine(eventId, source, route, rawHash, reason);
        });
    }

    private void enqueueStatus(IntegrationEvent event, UUID targetId, UUID taskId, long statusVersion,
                               OffsetDateTime now) {
        UUID eventId = UUID.randomUUID();
        String timestamp = now.toInstant().toString();
        var envelope = EventJson.JSON.createObjectNode()
                .put("eventId", eventId.toString()).put("eventType", "IntegrationStatusChanged.v1")
                .put("occurredAt", timestamp).put("correlationId", event.correlationId().toString())
                .put("causationId", event.eventId().toString()).put("aggregateType", "IntegrationTargetState")
                .put("aggregateId", targetId.toString()).put("aggregateVersion", statusVersion)
                .put("producer", "integration-service");
        envelope.putObject("data").put("taskId", taskId.toString()).put("target", event.target())
                .put("resourceKey", event.resourceKey()).put("sourceAggregateId", event.aggregateId().toString())
                .put("studentId", event.studentId().toString()).put("termId", event.termId().toString())
                .put("desiredVersion", event.desiredVersion()).put("statusVersion", statusVersion)
                .put("syncStatus", "PENDING").putNull("lastErrorCode").put("updatedAt", timestamp);
        byte[] bytes = EventJson.JSON.writeValueAsBytes(EventJson.canonical(envelope));
        repository.enqueueStatus(eventId, targetId, event.correlationId(), statusVersion,
                new String(bytes, StandardCharsets.UTF_8), EventJson.hash(bytes), now);
    }
}
