package vn.sdu.catalog.adapters.messaging;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import java.util.StringJoiner;
import java.util.UUID;
import org.springframework.amqp.core.Message;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

public final class InboxProcessor {
    private final JdbcOperations jdbc;
    private final TransactionTemplate transactions;
    private final InboxEventValidator validator;
    private final Map<String, InboxHandler> handlers;
    private final Counter duplicates;
    private final Counter quarantines;

    public InboxProcessor(JdbcOperations jdbc, PlatformTransactionManager manager, InboxEventValidator validator,
                          Map<String, InboxHandler> handlers, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.validator = validator;
        this.handlers = Map.copyOf(handlers);
        duplicates = metrics.counter("sdu.inbox.duplicates");
        quarantines = metrics.counter("sdu.inbox.quarantines");
        transactions = new TransactionTemplate(manager);
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // Returning from this method means that the delivery can be acknowledged.
    public void process(Message delivery) {
        InboxEvent event;
        try {
            event = validator.read(delivery);
        } catch (InboxEventValidator.Invalid invalid) {
            quarantine(delivery, invalid.id, InboxEventValidator.hash(delivery.getBody()), invalid.getMessage());
            return;
        }

        try {
            boolean duplicate = Boolean.TRUE.equals(transactions.execute(status -> apply(event)));
            if (duplicate) duplicates.increment();
        } catch (InboxHandler.Rejected conflict) {
            quarantine(delivery, event.eventId(), event.envelopeHash(), conflict.getMessage());
        }
    }

    private boolean apply(InboxEvent event) {
        setLimits();
        String consumer = InboxEventValidator.QUEUE;
        lock(key("event", consumer, event.eventId().toString()));
        var receipt = jdbc.queryForList("""
                SELECT payload_hash FROM inbox_events WHERE consumer_name=? AND event_id=?
                """, String.class, consumer, event.eventId());
        if (!receipt.isEmpty()) {
            if (!event.envelopeHash().equals(receipt.getFirst())) {
                throw new InboxHandler.Rejected("EVENT_ID_CONFLICT");
            }
            return true;
        }

        // The term lifecycle writer takes the same row lock. The advisory lock also covers a missing term.
        lock(event.termId().toString());
        jdbc.queryForList("SELECT term_id FROM terms WHERE term_id=? FOR UPDATE", UUID.class, event.termId());
        lock(key("aggregate", consumer, event.producer(), event.aggregateType(), event.aggregateId().toString()));

        var observed = jdbc.queryForList("""
                SELECT data_hash FROM inbox_events
                WHERE consumer_name=? AND producer=? AND aggregate_type=? AND aggregate_id=? AND aggregate_version=?
                LIMIT 1
                """, String.class, consumer, event.producer(), event.aggregateType(), event.aggregateId(),
                event.version());
        if (!observed.isEmpty() && !event.dataHash().equals(observed.getFirst())) {
            throw new InboxHandler.Rejected("AGGREGATE_VERSION_CONFLICT");
        }
        long applied = jdbc.queryForObject("""
                SELECT COALESCE(MAX(aggregate_version),0) FROM inbox_events
                WHERE consumer_name=? AND producer=? AND aggregate_type=? AND aggregate_id=? AND outcome='APPLIED'
                """, Long.class, consumer, event.producer(), event.aggregateType(), event.aggregateId());
        String outcome = event.version() > applied ? "APPLIED"
                : event.version() == applied ? "IGNORED_EQUAL" : "IGNORED_STALE";
        jdbc.update("""
                INSERT INTO inbox_events (consumer_name,event_id,event_type,payload_hash,processed_at,outcome,
                    producer,aggregate_type,aggregate_id,aggregate_version,data_hash)
                VALUES (?,?,?,?,clock_timestamp(),?,?,?,?,?,?)
                """, consumer, event.eventId(), event.type(), event.envelopeHash(), outcome, event.producer(),
                event.aggregateType(), event.aggregateId(), event.version(), event.dataHash());
        if ("APPLIED".equals(outcome)) {
            var handler = handlers.get(event.type());
            if (handler == null) throw new IllegalStateException("Inbox handler is not configured");
            handler.apply(event);
        }
        return false;
    }

    private void quarantine(Message delivery, UUID eventId, String hash, String reason) {
        String route = delivery.getMessageProperties().getReceivedRoutingKey();
        if (route != null && route.length() > 200) route = null;
        String routingKey = route;
        int stored = transactions.execute(status -> {
            setLimits();
            return jdbc.update("""
                    INSERT INTO dead_messages (dead_message_id,event_id,source_queue,routing_key,payload_hash,error_code)
                    VALUES (?,?,?,?,?,?)
                    ON CONFLICT (source_queue,payload_hash,error_code) DO NOTHING
                    """, UUID.randomUUID(), eventId, InboxEventValidator.QUEUE, routingKey, hash, reason);
        });
        if (stored == 1) quarantines.increment();
    }

    private void setLimits() {
        jdbc.execute("SET LOCAL lock_timeout = '1s'");
        jdbc.execute("SET LOCAL statement_timeout = '3s'");
    }

    private void lock(String key) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", result -> { }, key);
    }

    private static String key(String namespace, String... components) {
        var value = new StringJoiner(":", "sdu:inbox:" + namespace + ":", "");
        for (String part : components) {
            value.add(part.length() + ":" + part);
        }
        return value.toString();
    }
}
