CREATE INDEX ix_verified_snapshot_student
    ON final_registration_snapshot (closure_id, student_id, registration_id);
CREATE INDEX ix_finalization_pending_student
    ON finalization_students (run_id, student_id) WHERE status = 'PENDING';

ALTER TABLE invoices ADD CONSTRAINT ck_invoice_state_fields CHECK (
    (status = 'DRAFT' AND closure_id IS NULL AND issued_at IS NULL AND paid_at IS NULL AND voided_at IS NULL)
    OR
    (status = 'VOID' AND closure_id IS NOT NULL AND total_credits = 0 AND amount_vnd = 0
        AND issued_at IS NULL AND paid_at IS NULL AND voided_at IS NOT NULL)
    OR
    (status IN ('ISSUED','PAID') AND closure_id IS NOT NULL AND total_credits > 0 AND amount_vnd > 0
        AND issued_at IS NOT NULL AND voided_at IS NULL AND ((status = 'PAID') = (paid_at IS NOT NULL)))
);

CREATE FUNCTION protect_billing_invoice_state() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    line_credits bigint;
    line_amount numeric;
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.status <> 'DRAFT' THEN
            RAISE EXCEPTION 'new invoices must be draft' USING ERRCODE = '23514';
        END IF;
    ELSIF OLD.status = 'DRAFT' THEN
        IF NEW.status NOT IN ('DRAFT', 'ISSUED', 'VOID') THEN
            RAISE EXCEPTION 'invalid transition from draft invoice' USING ERRCODE = '23514';
        END IF;
        IF NEW.status IN ('ISSUED', 'VOID') THEN
            SELECT COALESCE(sum(credits), 0), COALESCE(sum(line_amount_vnd), 0)
            INTO line_credits, line_amount FROM invoice_lines WHERE invoice_id = OLD.invoice_id;
            IF (line_credits, line_amount) IS DISTINCT FROM (NEW.total_credits::bigint, NEW.amount_vnd::numeric) THEN
                RAISE EXCEPTION 'finalized invoice totals must match lines' USING ERRCODE = '23514';
            END IF;
        END IF;
    ELSIF NEW IS DISTINCT FROM OLD AND NOT (
        OLD.status = 'ISSUED' AND NEW.status = 'PAID' AND NEW.version = OLD.version + 1
        AND (NEW.invoice_id, NEW.student_id, NEW.term_id, NEW.fee_policy_id, NEW.closure_id, NEW.total_credits,
            NEW.amount_vnd, NEW.currency, NEW.due_at, NEW.issued_at, NEW.voided_at, NEW.created_at)
        IS NOT DISTINCT FROM
            (OLD.invoice_id, OLD.student_id, OLD.term_id, OLD.fee_policy_id, OLD.closure_id, OLD.total_credits,
            OLD.amount_vnd, OLD.currency, OLD.due_at, OLD.issued_at, OLD.voided_at, OLD.created_at)
    ) THEN
        RAISE EXCEPTION 'finalized invoice fields are immutable' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER tr_billing_invoice_state BEFORE INSERT OR UPDATE ON invoices
    FOR EACH ROW EXECUTE FUNCTION protect_billing_invoice_state();

CREATE FUNCTION protect_billing_invoice_lines() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    parent_id uuid;
    parent_status varchar(20);
BEGIN
    IF TG_OP = 'UPDATE' THEN
        RAISE EXCEPTION 'draft line changes require replacement' USING ERRCODE = '23514';
    END IF;
    IF TG_OP = 'INSERT' THEN
        parent_id := NEW.invoice_id;
    ELSE
        parent_id := OLD.invoice_id;
    END IF;
    SELECT status INTO parent_status FROM invoices WHERE invoice_id = parent_id FOR SHARE;
    IF parent_status IS DISTINCT FROM 'DRAFT' THEN
        RAISE EXCEPTION 'finalized invoice lines are immutable' USING ERRCODE = '23514';
    END IF;
    IF TG_OP = 'DELETE' THEN
        RETURN OLD;
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER tr_billing_invoice_lines BEFORE INSERT OR UPDATE OR DELETE ON invoice_lines
    FOR EACH ROW EXECUTE FUNCTION protect_billing_invoice_lines();

-- PostgreSQL requires UPDATE privilege on a column for SELECT FOR UPDATE.
-- The trigger still rejects line updates. Draft reconciliation replaces affected lines.
GRANT UPDATE (invoice_line_id) ON TABLE invoice_lines TO billing_runtime;
