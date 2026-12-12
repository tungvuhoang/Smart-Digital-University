CREATE TABLE event_projection_heads (
    consumer_name varchar(100) NOT NULL,
    aggregate_type varchar(100) NOT NULL,
    aggregate_id uuid NOT NULL,
    aggregate_version bigint NOT NULL,
    event_id uuid NOT NULL,
    event_data jsonb NOT NULL CHECK (jsonb_typeof(event_data) = 'object'),
    PRIMARY KEY (consumer_name, aggregate_type, aggregate_id),
    FOREIGN KEY (consumer_name, aggregate_type, aggregate_id, aggregate_version)
        REFERENCES inbox_fingerprints (consumer_name, aggregate_type, aggregate_id, aggregate_version),
    FOREIGN KEY (consumer_name, event_id) REFERENCES inbox_events (consumer_name, event_id)
);
CREATE UNIQUE INDEX analytics_dead_message_delivery
    ON dead_messages (consumer_name, routing_key, payload_hash, reason_code);
GRANT SELECT, INSERT, UPDATE ON event_projection_heads TO analytics_runtime;
