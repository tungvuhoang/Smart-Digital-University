CREATE TABLE billing_finalization_runs (
    run_id uuid PRIMARY KEY,
    term_id uuid NOT NULL UNIQUE REFERENCES billing_term_state(term_id),
    closure_id uuid NOT NULL UNIQUE,
    status varchar(30) NOT NULL CHECK (status IN (
        'PENDING', 'LOADING_SNAPSHOT', 'SNAPSHOT_VERIFIED', 'PROCESSING',
        'SUCCESS', 'FAILED_RETRYABLE', 'FAILED_NONRETRYABLE'
    )),
    expected_registration_count integer NOT NULL CHECK (expected_registration_count >= 0),
    expected_snapshot_hash char(64) NOT NULL CHECK (expected_snapshot_hash ~ '^[0-9a-f]{64}$'),
    loaded_registration_count integer NOT NULL DEFAULT 0,
    snapshot_cursor varchar(500) CHECK (snapshot_cursor <> ''),
    issued_invoice_count integer NOT NULL DEFAULT 0 CHECK (issued_invoice_count >= 0),
    void_invoice_count integer NOT NULL DEFAULT 0 CHECK (void_invoice_count >= 0),
    requested_by varchar(500) NOT NULL,
    lease_until timestamptz,
    claim_token uuid,
    last_error_code varchar(100),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    completed_at timestamptz,
    UNIQUE (closure_id, term_id),
    CHECK (loaded_registration_count BETWEEN 0 AND expected_registration_count),
    CHECK ((lease_until IS NULL) = (claim_token IS NULL)),
    CHECK (status NOT IN ('SNAPSHOT_VERIFIED', 'PROCESSING', 'SUCCESS') OR
           (snapshot_cursor IS NULL AND loaded_registration_count = expected_registration_count))
);

CREATE TABLE final_registration_snapshot (
    closure_id uuid NOT NULL,
    registration_id uuid NOT NULL,
    student_id uuid NOT NULL,
    term_id uuid NOT NULL,
    section_id uuid NOT NULL,
    course_id uuid NOT NULL,
    course_code varchar(50) NOT NULL CHECK (course_code <> ''),
    credits integer NOT NULL CHECK (credits BETWEEN 1 AND 6),
    PRIMARY KEY (closure_id, registration_id),
    FOREIGN KEY (closure_id, term_id) REFERENCES billing_finalization_runs(closure_id, term_id)
);

CREATE TABLE finalization_students (
    run_id uuid NOT NULL REFERENCES billing_finalization_runs(run_id),
    student_id uuid NOT NULL,
    status varchar(20) NOT NULL CHECK (status IN ('PENDING', 'ISSUED', 'VOID', 'NO_INVOICE')),
    invoice_id uuid REFERENCES invoices(invoice_id),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (run_id, student_id)
);

CREATE FUNCTION protect_verified_registration_snapshot() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    snapshot_term uuid;
    input_status varchar(20);
BEGIN
    IF TG_OP = 'INSERT' THEN
        snapshot_term := NEW.term_id;
    ELSE
        snapshot_term := OLD.term_id;
        IF TG_OP = 'UPDATE' AND NEW.term_id <> OLD.term_id THEN
            RAISE EXCEPTION 'snapshot row cannot change term' USING ERRCODE = '23514';
        END IF;
    END IF;

    SELECT snapshot_status INTO input_status
    FROM billing_term_state WHERE term_id = snapshot_term FOR SHARE;
    IF input_status = 'VERIFIED' THEN
        RAISE EXCEPTION 'verified registration snapshot is immutable' USING ERRCODE = '23514';
    END IF;
    IF TG_OP = 'DELETE' THEN
        RETURN OLD;
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER tr_verified_registration_snapshot
    BEFORE INSERT OR UPDATE OR DELETE ON final_registration_snapshot
    FOR EACH ROW EXECUTE FUNCTION protect_verified_registration_snapshot();

CREATE FUNCTION protect_verified_billing_term() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.snapshot_status = 'VERIFIED' AND
       (NEW.snapshot_status, NEW.closure_id, NEW.payment_due_at) IS DISTINCT FROM
       (OLD.snapshot_status, OLD.closure_id, OLD.payment_due_at) THEN
        RAISE EXCEPTION 'verified Billing term input is immutable' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER tr_verified_billing_term BEFORE UPDATE ON billing_term_state
    FOR EACH ROW EXECUTE FUNCTION protect_verified_billing_term();

GRANT SELECT, INSERT ON TABLE final_registration_snapshot TO billing_runtime;
GRANT SELECT, INSERT ON TABLE billing_finalization_runs, finalization_students TO billing_runtime;
GRANT UPDATE (status, loaded_registration_count, snapshot_cursor, issued_invoice_count, void_invoice_count,
    lease_until, claim_token, last_error_code, updated_at, completed_at) ON billing_finalization_runs TO billing_runtime;
GRANT UPDATE (status, invoice_id, updated_at) ON finalization_students TO billing_runtime;
