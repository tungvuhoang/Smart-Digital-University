CREATE TABLE payments (
    payment_id uuid PRIMARY KEY,
    invoice_id uuid NOT NULL UNIQUE REFERENCES invoices (invoice_id),
    student_id uuid NOT NULL,
    term_id uuid NOT NULL,
    amount_vnd bigint NOT NULL CHECK (amount_vnd BETWEEN 1 AND 9007199254740991),
    currency char(3) NOT NULL CHECK (currency = 'VND'),
    payment_method varchar(20) NOT NULL CHECK (payment_method = 'SIMULATED'),
    recorded_by varchar(500) NOT NULL,
    paid_at timestamptz NOT NULL
);

CREATE FUNCTION protect_billing_payment() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'recorded payments are immutable' USING ERRCODE = '23514';
END
$$;

CREATE TRIGGER tr_billing_payment_immutable BEFORE UPDATE OR DELETE ON payments
    FOR EACH ROW EXECUTE FUNCTION protect_billing_payment();

CREATE TABLE idempotency_requests (
    request_id uuid PRIMARY KEY,
    principal_issuer varchar(500) NOT NULL,
    principal_subject varchar(255) NOT NULL,
    http_method varchar(10) NOT NULL,
    resource_path varchar(500) NOT NULL,
    idempotency_key varchar(128) COLLATE "C" NOT NULL CHECK (idempotency_key ~ '^[A-Za-z0-9_.:-]{1,128}$'),
    request_hash char(64) NOT NULL CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    resource_id uuid REFERENCES payments (payment_id),
    response_status integer CHECK (response_status BETWEEN 200 AND 299),
    response_body jsonb,
    response_headers jsonb NOT NULL DEFAULT '{}'::jsonb CHECK (jsonb_typeof(response_headers) = 'object'),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    expires_at timestamptz CHECK (expires_at IS NULL),
    UNIQUE (principal_issuer, principal_subject, http_method, resource_path, idempotency_key),
    CHECK (response_status IS NULL OR response_status = 204 OR (response_body IS NOT NULL AND response_body <> 'null'::jsonb)),
    CHECK (response_status IS DISTINCT FROM 204 OR response_body IS NULL)
);

CREATE FUNCTION require_completed_billing_idempotency() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM idempotency_requests WHERE request_id = NEW.request_id
        AND (resource_id IS NULL OR response_status IS NULL)) THEN
        RAISE EXCEPTION 'incomplete payment idempotency claim cannot commit' USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END
$$;

CREATE CONSTRAINT TRIGGER tr_billing_idempotency_complete
    AFTER INSERT OR UPDATE ON idempotency_requests
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION require_completed_billing_idempotency();

GRANT SELECT, INSERT ON TABLE payments TO billing_runtime;
GRANT SELECT, INSERT ON TABLE idempotency_requests TO billing_runtime;
GRANT UPDATE (resource_id, response_status, response_body, response_headers) ON TABLE idempotency_requests TO billing_runtime;
