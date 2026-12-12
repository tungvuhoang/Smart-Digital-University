package vn.sdu.analytics.adapters.persistence;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.analytics.adapters.messaging.InboxEvent;

public final class InboxRepository {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_LONG_FOR_INTS).build();
    private final JdbcTemplate jdbc;
    private final String consumer;

    public InboxRepository(JdbcTemplate jdbc, String consumer) {
        this.jdbc = jdbc;
        this.consumer = consumer;
    }

    public void limitWaits() {
        jdbc.execute("SET LOCAL lock_timeout = '2s'");
        jdbc.execute("SET LOCAL statement_timeout = '5s'");
    }

    public void lockEvent(UUID eventId) {
        lock("event:" + eventId);
    }

    public void lockAggregate(InboxEvent event) {
        lock("aggregate:" + event.aggregateType() + ":" + event.aggregateId());
    }

    private void lock(String key) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
                rows -> {}, consumer + ":" + key);
    }

    public String receipt(UUID id) {
        return jdbc.queryForList("""
                SELECT payload_hash FROM inbox_events WHERE consumer_name=? AND event_id=?
                """, String.class, consumer, id).stream().findFirst().orElse(null);
    }

    public String fingerprint(InboxEvent event) {
        return jdbc.queryForList("""
                SELECT data_hash FROM inbox_fingerprints
                WHERE consumer_name=? AND aggregate_type=? AND aggregate_id=? AND aggregate_version=?
                """, String.class, consumer, event.aggregateType(), event.aggregateId(), event.version())
                .stream().findFirst().orElse(null);
    }

    public Head head(InboxEvent event) {
        return jdbc.query("""
                SELECT aggregate_version,event_data::text FROM event_projection_heads
                WHERE consumer_name=? AND aggregate_type=? AND aggregate_id=?
                """, rows -> rows.next() ? new Head(rows.getLong(1), JSON.readTree(rows.getString(2))) : null,
                consumer, event.aggregateType(), event.aggregateId());
    }

    public void insertFingerprint(InboxEvent event) {
        jdbc.update("""
                INSERT INTO inbox_fingerprints (consumer_name,aggregate_type,aggregate_id,aggregate_version,data_hash)
                VALUES (?,?,?,?,?)
                """, consumer, event.aggregateType(), event.aggregateId(), event.version(), event.dataHash());
    }

    public void insertReceipt(InboxEvent event, String outcome) {
        jdbc.update("""
                INSERT INTO inbox_events (consumer_name,event_id,event_type,payload_hash,outcome) VALUES (?,?,?,?,?)
                """, consumer, event.id(), event.type(), event.envelopeHash(), outcome);
    }

    public void replaceHead(InboxEvent event) {
        jdbc.update("""
                INSERT INTO event_projection_heads
                    (consumer_name,aggregate_type,aggregate_id,aggregate_version,event_id,event_data)
                VALUES (?,?,?,?,?,CAST(? AS jsonb))
                ON CONFLICT (consumer_name,aggregate_type,aggregate_id) DO UPDATE SET
                    aggregate_version=EXCLUDED.aggregate_version,event_id=EXCLUDED.event_id,
                    event_data=EXCLUDED.event_data
                """, consumer, event.aggregateType(), event.aggregateId(), event.version(), event.id(),
                event.data().toString());
    }

    public int quarantine(UUID id, String route, String hash, String reason) {
        return jdbc.update("""
                INSERT INTO dead_messages(dead_message_id,consumer_name,routing_key,event_id,payload_hash,reason_code)
                VALUES (?,?,?,?,?,?)
                ON CONFLICT (consumer_name,routing_key,payload_hash,reason_code) DO NOTHING
                """, UUID.randomUUID(), consumer, route == null ? "" : route, id, hash, reason);
    }

    public record Head(long version, JsonNode data) {}
}
