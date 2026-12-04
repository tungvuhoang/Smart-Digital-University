CREATE TABLE inbox_events (
    consumer_name varchar(100) NOT NULL,
    event_id uuid NOT NULL,
    event_type varchar(100) NOT NULL,
    payload_hash char(64) NOT NULL CHECK (payload_hash ~ '^[0-9a-f]{64}$'),
    processed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    outcome varchar(20) NOT NULL CHECK (outcome IN ('APPLIED', 'IGNORED_STALE', 'IGNORED_EQUAL')),
    producer varchar(100) NOT NULL,
    aggregate_type varchar(100) NOT NULL,
    aggregate_id uuid NOT NULL,
    aggregate_version bigint NOT NULL CHECK (aggregate_version BETWEEN 1 AND 9007199254740991),
    data_hash char(64) NOT NULL CHECK (data_hash ~ '^[0-9a-f]{64}$'),
    PRIMARY KEY (consumer_name, event_id)
);
CREATE INDEX ix_inbox_aggregate_version ON inbox_events
    (consumer_name, producer, aggregate_type, aggregate_id, aggregate_version DESC);

CREATE TABLE dead_messages (
    dead_message_id uuid PRIMARY KEY,
    event_id uuid,
    source_queue varchar(200) NOT NULL,
    routing_key varchar(200),
    payload_hash char(64) NOT NULL CHECK (payload_hash ~ '^[0-9a-f]{64}$'),
    protected_payload bytea,
    error_code varchar(100) NOT NULL,
    status varchar(20) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'RESOLVED')),
    received_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    resolved_at timestamptz,
    resolved_by varchar(500),
    CHECK ((status = 'RESOLVED') = (resolved_at IS NOT NULL AND resolved_by IS NOT NULL)),
    UNIQUE (source_queue, payload_hash, error_code)
);

CREATE TABLE billing_term_state (
    term_id uuid PRIMARY KEY,
    registration_status varchar(20) NOT NULL CHECK (registration_status IN ('PREPARING', 'READY', 'OPEN', 'CLOSED')),
    registration_version bigint NOT NULL CHECK (registration_version BETWEEN 1 AND 9007199254740991),
    closure_id uuid,
    payment_due_at timestamptz NOT NULL,
    lifecycle_data jsonb NOT NULL CHECK (jsonb_typeof(lifecycle_data) = 'object'),
    snapshot_status varchar(20) NOT NULL DEFAULT 'NOT_LOADED' CHECK (snapshot_status IN ('NOT_LOADED', 'LOADING', 'VERIFIED')),
    finalization_status varchar(30),
    CHECK ((registration_status = 'CLOSED') = (closure_id IS NOT NULL))
);

CREATE TABLE enrollment_projection (
    registration_id uuid PRIMARY KEY,
    student_id uuid NOT NULL,
    term_id uuid NOT NULL REFERENCES billing_term_state(term_id),
    section_id uuid NOT NULL,
    course_id uuid NOT NULL,
    course_code varchar(50) NOT NULL,
    credits integer NOT NULL CHECK (credits BETWEEN 1 AND 6),
    status varchar(20) NOT NULL CHECK (status IN ('ACTIVE', 'CANCELLED')),
    aggregate_version bigint NOT NULL CHECK (aggregate_version BETWEEN 1 AND 9007199254740991),
    payload_hash char(64) NOT NULL CHECK (payload_hash ~ '^[0-9a-f]{64}$'),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX ix_billing_projection_active ON enrollment_projection (term_id, student_id, registration_id)
    WHERE status = 'ACTIVE';

CREATE TABLE invoices (
    invoice_id uuid PRIMARY KEY,
    student_id uuid NOT NULL,
    term_id uuid NOT NULL REFERENCES billing_term_state(term_id),
    fee_policy_id uuid NOT NULL REFERENCES term_fee_policies(fee_policy_id),
    closure_id uuid,
    status varchar(20) NOT NULL CHECK (status IN ('DRAFT', 'ISSUED', 'PAID', 'VOID')),
    total_credits integer NOT NULL CHECK (total_credits BETWEEN 0 AND 24),
    amount_vnd bigint NOT NULL CHECK (amount_vnd BETWEEN 0 AND 9007199254740991),
    currency char(3) NOT NULL CHECK (currency = 'VND'),
    due_at timestamptz NOT NULL,
    version bigint NOT NULL CHECK (version BETWEEN 1 AND 9007199254740991),
    issued_at timestamptz,
    paid_at timestamptz,
    voided_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (student_id, term_id)
);
CREATE INDEX ix_billing_invoices_term ON invoices (term_id, invoice_id);

CREATE TABLE invoice_lines (
    invoice_line_id uuid PRIMARY KEY,
    invoice_id uuid NOT NULL REFERENCES invoices(invoice_id),
    registration_id uuid NOT NULL,
    section_id uuid NOT NULL,
    course_id uuid NOT NULL,
    course_code varchar(50) NOT NULL,
    credits integer NOT NULL CHECK (credits BETWEEN 1 AND 6),
    fee_policy_id uuid NOT NULL REFERENCES term_fee_policies(fee_policy_id),
    unit_price_vnd bigint NOT NULL CHECK (unit_price_vnd BETWEEN 1 AND 375299968947541),
    line_amount_vnd bigint NOT NULL CHECK (line_amount_vnd BETWEEN 1 AND 9007199254740991),
    UNIQUE (invoice_id, registration_id),
    CHECK (line_amount_vnd = credits * unit_price_vnd::numeric)
);

CREATE TABLE draft_reconciliation_pending (
    term_id uuid NOT NULL REFERENCES billing_term_state(term_id),
    student_id uuid NOT NULL,
    pending_since timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (term_id, student_id)
);
CREATE INDEX ix_billing_draft_pending_since ON draft_reconciliation_pending (pending_since);

GRANT SELECT, INSERT ON TABLE inbox_events, dead_messages TO billing_runtime;
GRANT SELECT, INSERT, UPDATE ON TABLE billing_term_state, enrollment_projection, invoices TO billing_runtime;
GRANT SELECT, INSERT, DELETE ON TABLE invoice_lines, draft_reconciliation_pending TO billing_runtime;
