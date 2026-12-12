package vn.sdu.analytics.adapters.messaging;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.amqp.core.Message;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import vn.sdu.analytics.adapters.persistence.InboxRepository;
import vn.sdu.analytics.adapters.persistence.AcademicProjection;
import vn.sdu.analytics.adapters.persistence.FinanceProjection;
import vn.sdu.analytics.adapters.persistence.IntegrationProjection;

final class InboxProcessor {
    private final InboxRepository repository;
    private final InboxEventValidator validator;
    private final AcademicProjection academic;
    private final FinanceProjection finance;
    private final IntegrationProjection integration;
    private final TransactionTemplate transactions;
    private final Counter duplicates;
    private final Counter quarantines;

    InboxProcessor(InboxRepository repository, InboxEventValidator validator, AcademicProjection academic, FinanceProjection finance,
                   IntegrationProjection integration,
                   PlatformTransactionManager manager, MeterRegistry metrics) {
        this.repository = repository;
        this.validator = validator;
        this.academic = academic;
        this.finance = finance;
        this.integration = integration;
        transactions = new TransactionTemplate(manager);
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        duplicates = metrics.counter("sdu.inbox.duplicates");
        quarantines = metrics.counter("sdu.inbox.quarantines");
    }

    void process(Message delivery) {
        String route = delivery.getMessageProperties().getReceivedRoutingKey();
        InboxEvent event;
        try {
            event = validator.read(delivery);
        } catch (InboxEventValidator.Invalid invalid) {
            Integer inserted = transactions.execute(transaction -> {
                repository.limitWaits();
                return repository.quarantine(invalid.id, route, InboxEventValidator.hash(delivery.getBody()),
                        invalid.getMessage());
            });
            if (inserted == 1) {
                quarantines.increment();
            }
            return;
        }
        var result = transactions.execute(transaction -> apply(event, route));
        if (result == Result.DUPLICATE) {
            duplicates.increment();
        } else if (result == Result.QUARANTINED) {
            quarantines.increment();
        }
    }

    private Result apply(InboxEvent event, String route) {
        repository.limitWaits();
        repository.lockEvent(event.id());
        String receipt = repository.receipt(event.id());
        if (receipt != null) {
            if (receipt.equals(event.envelopeHash())) {
                return Result.DUPLICATE;
            }
            return quarantine(event, route, "EVENT_ID_CONFLICT");
        }
        repository.lockAggregate(event);
        String known = repository.fingerprint(event);
        if (known != null && !known.equals(event.dataHash())) {
            return quarantine(event, route, "AGGREGATE_VERSION_CONFLICT");
        }
        var head = repository.head(event);
        String conflict = switch (event.aggregateType()) {
            case "Invoice" -> finance.conflict(event, head);
            case "IntegrationTargetState" -> integration.conflict(event, head);
            default -> academic.conflict(event, head);
        };
        if (conflict != null) {
            return quarantine(event, route, conflict);
        }
        long previousVersion = head == null ? 0 : head.version();
        if (known == null) {
            repository.insertFingerprint(event);
        }
        if (event.version() > previousVersion) {
            repository.insertReceipt(event, "APPLIED");
            repository.replaceHead(event);
            switch (event.aggregateType()) {
                case "Invoice" -> finance.apply(event);
                case "IntegrationTargetState" -> integration.apply(event);
                default -> academic.apply(event);
            }
        } else {
            repository.insertReceipt(event, event.version() == previousVersion ? "IGNORED_EQUAL" : "IGNORED_STALE");
        }
        return Result.PROCESSED;
    }

    private Result quarantine(InboxEvent event, String route, String reason) {
        return repository.quarantine(event.id(), route, event.envelopeHash(), reason) == 1
                ? Result.QUARANTINED : Result.PROCESSED;
    }

    private enum Result { PROCESSED, DUPLICATE, QUARANTINED }
}
