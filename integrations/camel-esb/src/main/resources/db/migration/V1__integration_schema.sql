CREATE TABLE external_mappings (
    mapping_id uuid PRIMARY KEY,
    target_instance_id varchar(100) NOT NULL,
    entity_type varchar(20) NOT NULL CHECK (entity_type IN ('STUDENT', 'SECTION')),
    internal_id uuid NOT NULL,
    external_id bigint NOT NULL CHECK (external_id > 0),
    mapping_version bigint NOT NULL CHECK (mapping_version >= 1),
    status varchar(20) NOT NULL CHECK (status IN ('VERIFIED', 'INVALID')),
    verified_at timestamptz,
    first_remote_attempt_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (target_instance_id, entity_type, internal_id),
    UNIQUE (target_instance_id, entity_type, external_id)
);

CREATE FUNCTION protect_frozen_mapping() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.first_remote_attempt_at IS NOT NULL AND
        ROW(NEW.external_id, NEW.first_remote_attempt_at)
        IS DISTINCT FROM ROW(OLD.external_id, OLD.first_remote_attempt_at) THEN
        RAISE EXCEPTION 'frozen mapping' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER tr_mapping_frozen BEFORE UPDATE ON external_mappings
    FOR EACH ROW EXECUTE FUNCTION protect_frozen_mapping();

CREATE TABLE target_state (
    target_state_id uuid PRIMARY KEY,
    target varchar(20) NOT NULL CHECK (target IN ('MOODLE', 'ACCOUNTING')),
    resource_key varchar(500) NOT NULL,
    student_id uuid,
    term_id uuid,
    source_aggregate_id uuid NOT NULL,
    desired_version bigint NOT NULL CHECK (desired_version >= 1),
    desired_state varchar(20) NOT NULL,
    desired_payload jsonb NOT NULL,
    desired_payload_hash char(64) NOT NULL CHECK (desired_payload_hash ~ '^[0-9a-f]{64}$'),
    sync_status varchar(30) NOT NULL CHECK (sync_status IN
        ('PENDING', 'PROCESSING', 'RETRYING', 'SUCCESS', 'FAILED', 'FAILED_NONRETRYABLE', 'SUPERSEDED')),
    status_version bigint NOT NULL CHECK (status_version >= 1),
    remote_serialization_key varchar(500),
    active_task_id uuid,
    lease_owner varchar(100),
    lease_until timestamptz,
    claim_token uuid,
    last_verified_at timestamptz,
    next_reconcile_at timestamptz,
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (target, resource_key),
    CHECK ((target = 'MOODLE' AND desired_state IN ('ENROLLED', 'UNENROLLED'))
        OR (target = 'ACCOUNTING' AND desired_state = 'POSTED' AND desired_version = 1))
);

CREATE TABLE integration_tasks (
    task_id uuid PRIMARY KEY,
    event_id uuid NOT NULL,
    correlation_id uuid NOT NULL,
    target varchar(20) NOT NULL,
    operation varchar(20) NOT NULL,
    aggregate_id uuid NOT NULL,
    resource_key varchar(500) NOT NULL,
    desired_version bigint NOT NULL CHECK (desired_version >= 1),
    status varchar(30) NOT NULL CHECK (status IN
        ('PENDING', 'PROCESSING', 'RETRYING', 'SUCCESS', 'FAILED', 'FAILED_NONRETRYABLE', 'SUPERSEDED')),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    total_attempts bigint NOT NULL DEFAULT 0 CHECK (total_attempts >= attempts),
    retry_cycle integer NOT NULL DEFAULT 0 CHECK (retry_cycle >= 0),
    next_attempt_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    request_payload jsonb NOT NULL,
    request_hash char(64) NOT NULL CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    remote_reference varchar(255),
    mapping_version jsonb,
    lease_owner varchar(100),
    lease_until timestamptz,
    claim_token uuid,
    status_version bigint NOT NULL CHECK (status_version >= 1),
    error_category varchar(50),
    last_error_code varchar(100),
    last_attempt_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    completed_at timestamptz,
    UNIQUE (target, resource_key, desired_version, operation),
    FOREIGN KEY (target, resource_key) REFERENCES target_state (target, resource_key),
    CHECK ((target = 'MOODLE' AND operation IN ('ENROL', 'UNENROL'))
        OR (target = 'ACCOUNTING' AND operation = 'SUBMIT_PAYMENT' AND desired_version = 1))
);

ALTER TABLE target_state ADD FOREIGN KEY (active_task_id) REFERENCES integration_tasks(task_id);
CREATE INDEX ix_integration_tasks_due ON integration_tasks(target, status, next_attempt_at);
CREATE INDEX ix_target_state_reconcile ON target_state(target, next_reconcile_at);

CREATE TABLE integration_audit (
    audit_id uuid PRIMARY KEY,
    task_id uuid REFERENCES integration_tasks(task_id),
    event_id uuid,
    actor varchar(500) NOT NULL,
    action varchar(100) NOT NULL,
    reason varchar(1000),
    correlation_id uuid NOT NULL,
    outcome varchar(30) NOT NULL,
    metadata jsonb NOT NULL CHECK (jsonb_typeof(metadata) = 'object'),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE dead_messages (
    dead_message_id uuid PRIMARY KEY,
    event_id uuid,
    source_queue varchar(200) NOT NULL,
    routing_key varchar(200),
    payload_hash char(64) NOT NULL CHECK (payload_hash ~ '^[0-9a-f]{64}$'),
    protected_payload bytea,
    error_code varchar(100) NOT NULL,
    status varchar(20) NOT NULL CHECK (status IN ('OPEN', 'RESOLVED')),
    received_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    resolved_at timestamptz,
    resolved_by varchar(500)
);

CREATE TABLE inbox_events (
    consumer_name varchar(100) NOT NULL,
    event_id uuid NOT NULL,
    event_type varchar(100) NOT NULL,
    payload_hash char(64) NOT NULL CHECK (payload_hash ~ '^[0-9a-f]{64}$'),
    processed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    outcome varchar(20) NOT NULL CHECK (outcome IN ('APPLIED', 'IGNORED_STALE', 'IGNORED_EQUAL')),
    aggregate_type varchar(100) NOT NULL,
    aggregate_id uuid NOT NULL,
    aggregate_version bigint NOT NULL CHECK (aggregate_version >= 1),
    target varchar(20) NOT NULL,
    resource_key varchar(500) NOT NULL,
    desired_version bigint NOT NULL CHECK (desired_version >= 1),
    data_hash char(64) NOT NULL CHECK (data_hash ~ '^[0-9a-f]{64}$'),
    PRIMARY KEY (consumer_name, event_id)
);

CREATE INDEX ix_inbox_desired_version ON inbox_events (consumer_name, target, resource_key, desired_version);
CREATE INDEX ix_inbox_aggregate_version ON inbox_events (consumer_name, aggregate_type, aggregate_id, aggregate_version);

GRANT SELECT, INSERT ON external_mappings TO integration_runtime;
GRANT UPDATE (external_id, mapping_version, status, verified_at, first_remote_attempt_at, updated_at)
    ON external_mappings TO integration_runtime;
GRANT SELECT, INSERT ON target_state, integration_tasks, integration_audit, dead_messages, inbox_events
    TO integration_runtime;
GRANT UPDATE (student_id, term_id, source_aggregate_id, desired_version, desired_state, desired_payload,
    desired_payload_hash, sync_status, status_version, remote_serialization_key, active_task_id, lease_owner,
    lease_until, claim_token, last_verified_at, next_reconcile_at, updated_at)
    ON target_state TO integration_runtime;
GRANT UPDATE (status, attempts, total_attempts, retry_cycle, next_attempt_at, remote_reference,
    mapping_version, lease_owner, lease_until, claim_token, status_version, error_category, last_error_code,
    last_attempt_at, updated_at, completed_at) ON integration_tasks TO integration_runtime;

CREATE TABLE outbox_events (
 event_id uuid PRIMARY KEY, event_type varchar(100) NOT NULL, aggregate_type varchar(100) NOT NULL,
 aggregate_id uuid NOT NULL, aggregate_version bigint NOT NULL CHECK (aggregate_version>=1),
 routing_key varchar(200) NOT NULL, correlation_id uuid NOT NULL, payload jsonb NOT NULL,
 payload_hash char(64) NOT NULL CHECK (payload_hash ~ '^[0-9a-f]{64}$'), occurred_at timestamptz NOT NULL,
 status varchar(20) NOT NULL CHECK (status IN ('PENDING','PUBLISHING','PUBLISHED')),
 attempts bigint NOT NULL DEFAULT 0 CHECK (attempts>=0), next_attempt_at timestamptz NOT NULL,
 lease_until timestamptz, claim_token uuid, last_error_code varchar(100), published_at timestamptz,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 CHECK ((status='PUBLISHING')=(lease_until IS NOT NULL AND claim_token IS NOT NULL)),
 CHECK ((lease_until IS NULL)=(claim_token IS NULL)),
 CHECK ((status='PUBLISHED')=(published_at IS NOT NULL)),
 UNIQUE(aggregate_type,aggregate_id,aggregate_version,event_type)
);
CREATE INDEX ix_outbox_due ON outbox_events(status,next_attempt_at);
CREATE INDEX ix_outbox_lease ON outbox_events(status,lease_until);
CREATE INDEX ix_outbox_aggregate ON outbox_events(aggregate_type,aggregate_id,aggregate_version);
CREATE FUNCTION protect_outbox_payload() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF ROW(NEW.event_id,NEW.event_type,NEW.aggregate_type,NEW.aggregate_id,NEW.aggregate_version,NEW.routing_key,NEW.correlation_id,NEW.payload,NEW.payload_hash,NEW.occurred_at,NEW.created_at)
 IS DISTINCT FROM ROW(OLD.event_id,OLD.event_type,OLD.aggregate_type,OLD.aggregate_id,OLD.aggregate_version,OLD.routing_key,OLD.correlation_id,OLD.payload,OLD.payload_hash,OLD.occurred_at,OLD.created_at) THEN
  RAISE EXCEPTION 'immutable outbox payload' USING ERRCODE='23514';
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_outbox_immutable BEFORE UPDATE ON outbox_events FOR EACH ROW EXECUTE FUNCTION protect_outbox_payload();

GRANT SELECT, INSERT ON TABLE outbox_events TO integration_runtime;
GRANT UPDATE (status, attempts, next_attempt_at, lease_until, claim_token, last_error_code, published_at)
    ON TABLE outbox_events TO integration_runtime;

CREATE TABLE idempotency_requests (
    request_id uuid PRIMARY KEY,
    principal_issuer varchar(500) NOT NULL,
    principal_subject varchar(255) NOT NULL,
    http_method varchar(10) NOT NULL,
    resource_path varchar(500) NOT NULL,
    idempotency_key varchar(128) COLLATE "C" NOT NULL CHECK (idempotency_key ~ '^[A-Za-z0-9_.:-]{1,128}$'),
    request_hash char(64) NOT NULL CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    resource_id uuid REFERENCES integration_tasks (task_id),
    response_status integer CHECK (response_status BETWEEN 200 AND 299),
    response_body jsonb,
    response_headers jsonb NOT NULL DEFAULT '{}'::jsonb CHECK (jsonb_typeof(response_headers) = 'object'),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    expires_at timestamptz,
    UNIQUE (principal_issuer, principal_subject, http_method, resource_path, idempotency_key),
    CHECK (response_status IS NULL OR response_status = 204 OR (response_body IS NOT NULL AND response_body <> 'null'::jsonb)),
    CHECK (response_status IS DISTINCT FROM 204 OR response_body IS NULL)
);

CREATE FUNCTION require_completed_integration_idempotency() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM idempotency_requests WHERE request_id = NEW.request_id
        AND (resource_id IS NULL OR response_status IS NULL)) THEN
        RAISE EXCEPTION 'incomplete integration idempotency claim cannot commit' USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END
$$;

CREATE CONSTRAINT TRIGGER tr_integration_idempotency_complete
    AFTER INSERT OR UPDATE ON idempotency_requests
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION require_completed_integration_idempotency();

GRANT SELECT, INSERT ON idempotency_requests TO integration_runtime;
GRANT UPDATE (resource_id, response_status, response_body, response_headers)
    ON idempotency_requests TO integration_runtime;
