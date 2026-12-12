CREATE TABLE student_projection (
    student_id uuid PRIMARY KEY,
    status varchar(20) NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    aggregate_version bigint NOT NULL CHECK (aggregate_version >= 1),
    payload_hash char(64) NOT NULL CHECK (payload_hash ~ '^[0-9a-f]{64}$'),
    updated_at timestamptz NOT NULL
);

CREATE TABLE term_projection (
    term_id uuid PRIMARY KEY,
    lifecycle_status varchar(20) NOT NULL CHECK (lifecycle_status IN ('OPEN', 'CLOSED')),
    aggregate_version bigint NOT NULL CHECK (aggregate_version >= 1),
    closure_id uuid UNIQUE,
    registration_close_at timestamptz NOT NULL,
    payment_due_at timestamptz NOT NULL,
    snapshot_status varchar(20) NOT NULL,
    cohort_as_of timestamptz,
    updated_at timestamptz NOT NULL,
    UNIQUE (term_id, closure_id),
    CHECK ((lifecycle_status = 'CLOSED') = (closure_id IS NOT NULL)),
    CHECK (registration_close_at < payment_due_at)
);

CREATE TABLE section_projection (
    section_id uuid PRIMARY KEY,
    term_id uuid NOT NULL,
    course_id uuid NOT NULL,
    credits integer NOT NULL CHECK (credits BETWEEN 1 AND 6),
    capacity integer NOT NULL CHECK (capacity BETWEEN 1 AND 1000),
    snapshot_hash char(64) NOT NULL CHECK (snapshot_hash ~ '^[0-9a-f]{64}$'),
    aggregate_version bigint NOT NULL CHECK (aggregate_version >= 1)
);
CREATE INDEX analytics_sections_term ON section_projection (term_id);

CREATE TABLE registration_projection (
    registration_id uuid PRIMARY KEY,
    student_id uuid NOT NULL,
    term_id uuid NOT NULL,
    section_id uuid NOT NULL,
    course_id uuid NOT NULL,
    course_code varchar(50) NOT NULL CHECK (length(course_code) > 0),
    credits integer NOT NULL CHECK (credits BETWEEN 1 AND 6),
    status varchar(20) NOT NULL CHECK (status IN ('ACTIVE', 'CANCELLED')),
    aggregate_version bigint NOT NULL CHECK (aggregate_version >= 1),
    payload_hash char(64) NOT NULL CHECK (payload_hash ~ '^[0-9a-f]{64}$'),
    updated_at timestamptz NOT NULL
);
CREATE INDEX analytics_active_registrations ON registration_projection (term_id, student_id) WHERE status = 'ACTIVE';

CREATE TABLE invoice_projection (
    invoice_id uuid PRIMARY KEY,
    student_id uuid NOT NULL,
    term_id uuid NOT NULL,
    status varchar(20) NOT NULL CHECK (status IN ('ISSUED', 'PAID')),
    amount_vnd bigint NOT NULL CHECK (amount_vnd BETWEEN 1 AND 9007199254740991),
    total_credits integer NOT NULL CHECK (total_credits BETWEEN 1 AND 24),
    due_at timestamptz NOT NULL,
    paid_at timestamptz,
    payment_id uuid UNIQUE,
    aggregate_version bigint NOT NULL CHECK (aggregate_version >= 1),
    payload_hash char(64) NOT NULL CHECK (payload_hash ~ '^[0-9a-f]{64}$'),
    updated_at timestamptz NOT NULL,
    UNIQUE (student_id, term_id),
    CHECK ((status = 'PAID') = (paid_at IS NOT NULL)),
    CHECK ((status = 'PAID') = (payment_id IS NOT NULL))
);
CREATE INDEX analytics_invoices_term ON invoice_projection (term_id, status, due_at);
CREATE INDEX analytics_due_invoices ON invoice_projection (due_at) WHERE status = 'ISSUED';

CREATE TABLE integration_projection (
    aggregate_id uuid PRIMARY KEY,
    target varchar(20) NOT NULL CHECK (target IN ('MOODLE', 'ACCOUNTING')),
    resource_key varchar(500) NOT NULL CHECK (length(resource_key) > 0),
    desired_version bigint NOT NULL CHECK (desired_version >= 1),
    status_version bigint NOT NULL CHECK (status_version >= 1),
    sync_status varchar(30) NOT NULL CHECK (sync_status IN
        ('PENDING', 'PROCESSING', 'RETRYING', 'SUCCESS', 'FAILED', 'FAILED_NONRETRYABLE', 'SUPERSEDED')),
    student_id uuid,
    term_id uuid,
    last_error_code varchar(100),
    task_id uuid NOT NULL,
    source_aggregate_id uuid NOT NULL,
    updated_at timestamptz NOT NULL,
    UNIQUE (target, resource_key)
);
CREATE INDEX analytics_integration_term ON integration_projection (term_id, sync_status);

CREATE TABLE term_closures (
    term_id uuid PRIMARY KEY,
    closure_id uuid UNIQUE NOT NULL,
    closed_at timestamptz NOT NULL,
    expected_registration_count bigint NOT NULL CHECK (expected_registration_count BETWEEN 0 AND 9007199254740991),
    expected_snapshot_hash char(64) NOT NULL CHECK (expected_snapshot_hash ~ '^[0-9a-f]{64}$'),
    UNIQUE (term_id, closure_id),
    FOREIGN KEY (term_id, closure_id) REFERENCES term_projection (term_id, closure_id)
);

CREATE TABLE snapshot_work (
    closure_id uuid PRIMARY KEY REFERENCES term_closures (closure_id),
    cursor text,
    claim_token uuid,
    lease_until timestamptz,
    next_attempt_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((claim_token IS NULL) = (lease_until IS NULL))
);
CREATE INDEX analytics_snapshot_work_due ON snapshot_work (next_attempt_at, closure_id);

CREATE TABLE snapshot_staging (
    closure_id uuid NOT NULL,
    registration_id uuid NOT NULL,
    student_id uuid NOT NULL,
    term_id uuid NOT NULL,
    section_id uuid NOT NULL,
    course_id uuid NOT NULL,
    credits integer NOT NULL CHECK (credits BETWEEN 1 AND 6),
    PRIMARY KEY (closure_id, registration_id),
    FOREIGN KEY (term_id, closure_id) REFERENCES term_closures (term_id, closure_id)
);

CREATE TABLE final_term_registrations (
    closure_id uuid NOT NULL,
    registration_id uuid NOT NULL,
    student_id uuid NOT NULL,
    term_id uuid NOT NULL,
    section_id uuid NOT NULL,
    course_id uuid NOT NULL,
    credits integer NOT NULL CHECK (credits BETWEEN 1 AND 6),
    PRIMARY KEY (closure_id, registration_id),
    FOREIGN KEY (term_id, closure_id) REFERENCES term_closures (term_id, closure_id)
);
CREATE INDEX analytics_final_student ON final_term_registrations (closure_id, student_id);

CREATE TABLE term_cohorts (
    term_id uuid PRIMARY KEY REFERENCES term_closures (term_id),
    cohort_id uuid UNIQUE NOT NULL,
    cohort_as_of timestamptz NOT NULL,
    expected_count integer NOT NULL CHECK (expected_count >= 0),
    cohort_hash char(64) NOT NULL CHECK (cohort_hash ~ '^[0-9a-f]{64}$'),
    status varchar(20) NOT NULL
);

CREATE TABLE term_cohort_students (
    cohort_id uuid NOT NULL REFERENCES term_cohorts (cohort_id),
    student_id uuid NOT NULL,
    PRIMARY KEY (cohort_id, student_id)
);

CREATE TABLE alert_rules (
    rule_code varchar(50) PRIMARY KEY,
    rule_version bigint NOT NULL CHECK (rule_version >= 1),
    enabled boolean NOT NULL,
    configuration jsonb NOT NULL CHECK (jsonb_typeof(configuration) = 'object')
);
INSERT INTO alert_rules (rule_code, rule_version, enabled, configuration) VALUES
    ('LOW_CREDITS', 1, true, '{"threshold":12}'),
    ('OVERDUE_PAYMENT', 1, true, '{}'),
    ('INTEGRATION_FAILURE', 1, true, '{}');

CREATE TABLE alerts (
    alert_id uuid PRIMARY KEY,
    rule_code varchar(50) NOT NULL REFERENCES alert_rules (rule_code),
    rule_version bigint NOT NULL CHECK (rule_version >= 1),
    resource_key varchar(500) NOT NULL,
    student_id uuid,
    term_id uuid,
    severity varchar(20) NOT NULL CHECK (severity IN ('WARNING', 'CRITICAL')),
    status varchar(20) NOT NULL CHECK (status IN ('OPEN', 'RESOLVED')),
    evidence jsonb NOT NULL CHECK (jsonb_typeof(evidence) = 'object'),
    detected_at timestamptz NOT NULL,
    resolved_at timestamptz,
    updated_at timestamptz NOT NULL,
    UNIQUE (rule_code, resource_key),
    CHECK ((status = 'RESOLVED') = (resolved_at IS NOT NULL))
);
CREATE INDEX analytics_alerts_term ON alerts (term_id, rule_code, status, detected_at DESC, alert_id DESC);

CREATE TABLE inbox_events (
    consumer_name varchar(100) NOT NULL,
    event_id uuid NOT NULL,
    event_type varchar(100) NOT NULL,
    payload_hash char(64) NOT NULL CHECK (payload_hash ~ '^[0-9a-f]{64}$'),
    processed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    outcome varchar(20) NOT NULL CHECK (outcome IN ('APPLIED', 'IGNORED_STALE', 'IGNORED_EQUAL')),
    PRIMARY KEY (consumer_name, event_id)
);

CREATE TABLE inbox_fingerprints (
    consumer_name varchar(100) NOT NULL,
    aggregate_type varchar(100) NOT NULL,
    aggregate_id uuid NOT NULL,
    aggregate_version bigint NOT NULL CHECK (aggregate_version >= 1),
    data_hash char(64) NOT NULL CHECK (data_hash ~ '^[0-9a-f]{64}$'),
    PRIMARY KEY (consumer_name, aggregate_type, aggregate_id, aggregate_version)
);

CREATE TABLE dead_messages (
    dead_message_id uuid PRIMARY KEY,
    consumer_name varchar(100) NOT NULL,
    routing_key varchar(255) NOT NULL,
    event_id uuid,
    payload_hash char(64) NOT NULL CHECK (payload_hash ~ '^[0-9a-f]{64}$'),
    reason_code varchar(100) NOT NULL,
    received_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX analytics_dead_messages_event ON dead_messages (consumer_name, event_id);

GRANT SELECT ON alert_rules TO analytics_runtime;
GRANT SELECT, INSERT ON inbox_events, inbox_fingerprints, dead_messages, term_closures,
    snapshot_staging, final_term_registrations, term_cohorts, term_cohort_students TO analytics_runtime;
GRANT SELECT, INSERT, UPDATE ON student_projection, term_projection, section_projection, registration_projection,
    invoice_projection, integration_projection, snapshot_work, alerts TO analytics_runtime;
