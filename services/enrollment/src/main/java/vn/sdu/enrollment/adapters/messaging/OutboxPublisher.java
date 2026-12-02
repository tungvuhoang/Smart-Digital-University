package vn.sdu.enrollment.adapters.messaging;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.TransactionException;
import vn.sdu.enrollment.adapters.messaging.OutboxStore.Claim;

public final class OutboxPublisher implements HealthIndicator {
    private final OutboxStore store;
    private final OutboxSender sender;
    private final Topology topology;
    private final Counter confirmFailures;
    private final Counter mandatoryReturns;
    private final Counter expired;
    private volatile boolean degraded = true;

    public OutboxPublisher(OutboxStore store, OutboxSender sender, Topology topology, MeterRegistry metrics) {
        this.store = store;
        this.sender = sender;
        this.topology = topology;
        metrics.gauge("sdu.outbox.pending", store, OutboxStore::pending);
        metrics.gauge("sdu.outbox.oldest.unpublished.age", store, OutboxStore::oldestUnpublishedSeconds);
        confirmFailures = metrics.counter("sdu.outbox.confirm.failures");
        mandatoryReturns = metrics.counter("sdu.outbox.mandatory.returns");
        expired = metrics.counter("sdu.outbox.expired.leases");
    }

    @Scheduled(fixedDelay = 500, scheduler = "outboxScheduler")
    public void runOnce() {
        try {
            degraded = !topology.refresh();
            var batch = store.claim();
            expired.increment(batch.expired());
            var eligible = new ArrayList<Claim>();
            for (var claim : batch.claims()) {
                if (topology.permits(claim.routingKey())) {
                    eligible.add(claim);
                } else {
                    store.complete(claim, "TOPOLOGY_UNAVAILABLE");
                    degraded = true;
                }
            }
            var outcomes = sender.send(eligible);
            for (var claim : eligible) {
                String failure = outcomes.getOrDefault(claim.eventId(), "CONFIRM_MISSING");
                if ("MANDATORY_RETURN".equals(failure)) {
                    mandatoryReturns.increment();
                } else if (failure != null && !"EVENT_TOO_LARGE".equals(failure)
                        && !"PUBLISH_DEFERRED".equals(failure)) {
                    confirmFailures.increment();
                }
                degraded |= failure != null;
                store.complete(claim, failure);
            }
        } catch (DataAccessException | TransactionException failure) {
            degraded = true;
            System.getLogger(OutboxPublisher.class.getName()).log(System.Logger.Level.WARNING,
                    "outbox database operation failed");
        }
    }

    @Override
    public Health health() {
        return degraded ? Health.status("DEGRADED").build() : Health.up().build();
    }

    @FunctionalInterface
    public interface Topology {
        boolean permits(String routingKey);

        default boolean refresh() {
            return true;
        }
    }
}
