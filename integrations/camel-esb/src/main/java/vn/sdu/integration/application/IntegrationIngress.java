package vn.sdu.integration.application;

import java.util.UUID;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import vn.sdu.integration.adapters.persistence.IngressRepository;
import vn.sdu.integration.adapters.persistence.IntegrationStatusOutbox;

@Service
public class IntegrationIngress {
    private final IngressRepository repository;
    private final IntegrationStatusOutbox outbox;
    private final TransactionTemplate transactions;

    public IntegrationIngress(IngressRepository repository, IntegrationStatusOutbox outbox, JdbcTransactionManager manager) {
        this.repository = repository;
        this.outbox = outbox;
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
            var now = repository.now();
            repository.receipt(event, "APPLIED");
            repository.apply(event, targetId, taskId, statusVersion, now);
            outbox.enqueue(new IntegrationStatusOutbox.Status(targetId, taskId, event.eventId(), event.correlationId(),
                    event.target(), event.resourceKey(), event.aggregateId(), event.studentId(), event.termId(),
                    event.desiredVersion(), statusVersion, "PENDING", null, now));
        });
    }

    public void quarantine(UUID eventId, String source, String route, String rawHash, String reason) {
        transactions.executeWithoutResult(transaction -> {
            repository.configureTransaction();
            repository.quarantine(eventId, source, route, rawHash, reason);
        });
    }
}
