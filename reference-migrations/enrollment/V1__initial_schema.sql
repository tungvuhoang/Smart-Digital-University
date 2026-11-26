-- Flyway migration for enrollment_db only. Run once using migration account.
CREATE TABLE enrollment_terms (
 term_id uuid PRIMARY KEY, lifecycle_status varchar(20) NOT NULL CHECK(lifecycle_status IN ('PREPARING','READY','OPEN','CLOSED')),
 lifecycle_version bigint NOT NULL CHECK(lifecycle_version>=1), manifest_version bigint NOT NULL CHECK(manifest_version>=1),
 manifest_hash char(64) NOT NULL CHECK(manifest_hash ~ '^[0-9a-f]{64}$'), registration_open_at timestamptz NOT NULL,
 registration_close_at timestamptz NOT NULL, payment_due_at timestamptz NOT NULL, fee_policy_id uuid NOT NULL,
 unit_price_vnd bigint NOT NULL CHECK(unit_price_vnd BETWEEN 1 AND 375299968947541), expected_section_count integer NOT NULL CHECK(expected_section_count BETWEEN 1 AND 1000),
 closure_id uuid UNIQUE, final_registration_count integer CHECK(final_registration_count>=0), final_snapshot_hash char(64) CHECK(final_snapshot_hash ~ '^[0-9a-f]{64}$'),
 ready_at timestamptz, opened_at timestamptz, closed_at timestamptz, created_at timestamptz NOT NULL DEFAULT clock_timestamp(), updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 CHECK(registration_open_at<registration_close_at AND registration_close_at<payment_due_at),
 CHECK((lifecycle_status='CLOSED')=(closure_id IS NOT NULL AND closed_at IS NOT NULL AND final_registration_count IS NOT NULL AND final_snapshot_hash IS NOT NULL)),
 CHECK(lifecycle_status='CLOSED' OR (closure_id IS NULL AND closed_at IS NULL AND final_registration_count IS NULL AND final_snapshot_hash IS NULL)),
 CHECK((lifecycle_status='PREPARING')=(ready_at IS NULL)), CHECK(lifecycle_status<>'OPEN' OR opened_at IS NOT NULL),
 CHECK(lifecycle_status NOT IN ('PREPARING','READY') OR opened_at IS NULL)
);
CREATE INDEX ix_enrollment_close ON enrollment_terms(lifecycle_status,registration_close_at);
CREATE TABLE term_manifest_sections (
 term_id uuid NOT NULL REFERENCES enrollment_terms(term_id), section_id uuid NOT NULL, expected_version bigint NOT NULL CHECK(expected_version>=1),
 expected_snapshot_hash char(64) NOT NULL CHECK(expected_snapshot_hash ~ '^[0-9a-f]{64}$'), PRIMARY KEY(term_id,section_id)
);
CREATE TABLE catalog_projection (
 section_id uuid PRIMARY KEY, term_id uuid NOT NULL, course_id uuid NOT NULL, section_code varchar(50) NOT NULL,
 course_code varchar(50) NOT NULL, course_name varchar(200) NOT NULL, credits integer NOT NULL CHECK(credits BETWEEN 1 AND 6),
 capacity integer NOT NULL CHECK(capacity BETWEEN 1 AND 1000), snapshot_version bigint NOT NULL CHECK(snapshot_version>=1),
 snapshot_hash char(64) NOT NULL CHECK(snapshot_hash ~ '^[0-9a-f]{64}$'), published_at timestamptz NOT NULL,
 UNIQUE(section_id,term_id,course_id,credits), UNIQUE(section_id,capacity)
);
CREATE INDEX ix_catalog_projection_term ON catalog_projection(term_id,section_id);
CREATE TABLE catalog_schedule_projection (
 section_id uuid NOT NULL REFERENCES catalog_projection(section_id), slot_index integer NOT NULL CHECK(slot_index>=0),
 day_of_week integer NOT NULL CHECK(day_of_week BETWEEN 1 AND 7), start_time time NOT NULL, end_time time NOT NULL,
 PRIMARY KEY(section_id,slot_index), UNIQUE(section_id,day_of_week,start_time,end_time), CHECK(start_time<end_time AND end_time<time '24:00:00')
);
CREATE TABLE seat_ledger (
 section_id uuid PRIMARY KEY, capacity integer NOT NULL CHECK(capacity BETWEEN 1 AND 1000),
 used_seats integer NOT NULL DEFAULT 0 CHECK(used_seats>=0 AND used_seats<=capacity), updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 FOREIGN KEY(section_id,capacity) REFERENCES catalog_projection(section_id,capacity)
);
CREATE TABLE student_term_state (
 student_id uuid NOT NULL, term_id uuid NOT NULL REFERENCES enrollment_terms(term_id), credits integer NOT NULL DEFAULT 0 CHECK(credits BETWEEN 0 AND 24),
 updated_at timestamptz NOT NULL DEFAULT clock_timestamp(), PRIMARY KEY(student_id,term_id)
);
CREATE TABLE enrollment_pair_state (
 student_id uuid NOT NULL, section_id uuid NOT NULL REFERENCES catalog_projection(section_id), pair_version bigint NOT NULL CHECK(pair_version>=1),
 desired_status varchar(20) NOT NULL CHECK(desired_status IN ('ENROLLED','UNENROLLED')), latest_registration_id uuid NOT NULL,
 updated_at timestamptz NOT NULL DEFAULT clock_timestamp(), PRIMARY KEY(student_id,section_id)
);
CREATE TABLE registrations (
 registration_id uuid PRIMARY KEY, student_id uuid NOT NULL, term_id uuid NOT NULL REFERENCES enrollment_terms(term_id),
 section_id uuid NOT NULL, course_id uuid NOT NULL, course_code varchar(50) NOT NULL, credits integer NOT NULL CHECK(credits BETWEEN 1 AND 6),
 status varchar(20) NOT NULL CHECK(status IN ('ACTIVE','CANCELLED')), version bigint NOT NULL CHECK(version>=1),
 enrollment_pair_version bigint NOT NULL CHECK(enrollment_pair_version>=1), student_status_version bigint NOT NULL CHECK(student_status_version>=1),
 eligibility_checked_at timestamptz NOT NULL, registered_at timestamptz NOT NULL, cancelled_at timestamptz,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(), updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 FOREIGN KEY(section_id,term_id,course_id,credits) REFERENCES catalog_projection(section_id,term_id,course_id,credits),
 FOREIGN KEY(student_id,term_id) REFERENCES student_term_state(student_id,term_id),
 FOREIGN KEY(student_id,section_id) REFERENCES enrollment_pair_state(student_id,section_id),
 UNIQUE(registration_id,student_id,section_id),
 CHECK((status='ACTIVE' AND version=1 AND cancelled_at IS NULL) OR (status='CANCELLED' AND version=2 AND cancelled_at IS NOT NULL AND cancelled_at>=registered_at))
);
ALTER TABLE enrollment_pair_state ADD CONSTRAINT fk_pair_latest FOREIGN KEY(latest_registration_id,student_id,section_id)
 REFERENCES registrations(registration_id,student_id,section_id) DEFERRABLE INITIALLY DEFERRED;
CREATE UNIQUE INDEX uq_reg_active_section ON registrations(student_id,section_id) WHERE status='ACTIVE';
CREATE UNIQUE INDEX uq_reg_active_course_term ON registrations(student_id,term_id,course_id) WHERE status='ACTIVE';
CREATE INDEX ix_reg_student_term ON registrations(student_id,term_id,status);
CREATE INDEX ix_reg_section ON registrations(section_id,status);
CREATE INDEX ix_reg_term_cursor ON registrations(term_id,registration_id) WHERE status='ACTIVE';
CREATE TABLE integrity_blocks (
 block_id uuid PRIMARY KEY, term_id uuid NOT NULL, scope varchar(20) NOT NULL CHECK(scope IN ('TERM','SECTION','STUDENT_TERM')),
 resource_id uuid NOT NULL, reason varchar(100) NOT NULL, evidence jsonb NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(), resolved_at timestamptz,
 CHECK(scope<>'TERM' OR resource_id=term_id)
);
CREATE UNIQUE INDEX uq_integrity_open ON integrity_blocks(term_id,scope,resource_id) WHERE resolved_at IS NULL;
CREATE FUNCTION protect_enrollment_term() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF OLD.lifecycle_status='CLOSED' AND NEW IS DISTINCT FROM OLD THEN RAISE EXCEPTION 'closed term immutable' USING ERRCODE='23514'; END IF;
 IF ROW(NEW.term_id,NEW.manifest_version,NEW.manifest_hash,NEW.registration_open_at,NEW.registration_close_at,NEW.payment_due_at,NEW.fee_policy_id,NEW.unit_price_vnd,NEW.expected_section_count)
 IS DISTINCT FROM ROW(OLD.term_id,OLD.manifest_version,OLD.manifest_hash,OLD.registration_open_at,OLD.registration_close_at,OLD.payment_due_at,OLD.fee_policy_id,OLD.unit_price_vnd,OLD.expected_section_count) THEN
 RAISE EXCEPTION 'immutable term snapshot' USING ERRCODE='23514'; END IF;
 IF NEW.lifecycle_status<>OLD.lifecycle_status AND NOT ((OLD.lifecycle_status='PREPARING' AND NEW.lifecycle_status='READY') OR (OLD.lifecycle_status='READY' AND NEW.lifecycle_status IN ('OPEN','CLOSED')) OR (OLD.lifecycle_status='OPEN' AND NEW.lifecycle_status='CLOSED')) THEN
 RAISE EXCEPTION 'invalid lifecycle transition' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_enrollment_term BEFORE UPDATE ON enrollment_terms FOR EACH ROW EXECUTE FUNCTION protect_enrollment_term();
CREATE FUNCTION protect_registration() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF OLD.status='CANCELLED' AND NEW IS DISTINCT FROM OLD THEN RAISE EXCEPTION 'cancelled registration immutable' USING ERRCODE='23514'; END IF;
 IF ROW(NEW.registration_id,NEW.student_id,NEW.term_id,NEW.section_id,NEW.course_id,NEW.course_code,NEW.credits,NEW.student_status_version,NEW.eligibility_checked_at,NEW.registered_at,NEW.created_at)
 IS DISTINCT FROM ROW(OLD.registration_id,OLD.student_id,OLD.term_id,OLD.section_id,OLD.course_id,OLD.course_code,OLD.credits,OLD.student_status_version,OLD.eligibility_checked_at,OLD.registered_at,OLD.created_at) THEN
 RAISE EXCEPTION 'immutable registration fields' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_registration_guard BEFORE UPDATE ON registrations FOR EACH ROW EXECUTE FUNCTION protect_registration();
CREATE TABLE inbox_events (
 consumer_name varchar(100) NOT NULL, event_id uuid NOT NULL, event_type varchar(100) NOT NULL,
 payload_hash char(64) NOT NULL CHECK(payload_hash ~ '^[0-9a-f]{64}$'), processed_at timestamptz NOT NULL,
 outcome varchar(20) NOT NULL CHECK(outcome IN ('APPLIED','IGNORED_STALE','IGNORED_EQUAL')),
 PRIMARY KEY(consumer_name,event_id)
);
CREATE TABLE dead_messages (
 dead_message_id uuid PRIMARY KEY, event_id uuid, source_queue varchar(200) NOT NULL,
 routing_key varchar(200), payload_hash char(64) NOT NULL CHECK(payload_hash ~ '^[0-9a-f]{64}$'),
 protected_payload bytea, error_code varchar(100) NOT NULL,
 status varchar(20) NOT NULL DEFAULT 'OPEN' CHECK(status IN ('OPEN','RESOLVED')),
 received_at timestamptz NOT NULL DEFAULT clock_timestamp(), resolved_at timestamptz, resolved_by varchar(500),
 CHECK((status='RESOLVED')=(resolved_at IS NOT NULL AND resolved_by IS NOT NULL))
);
CREATE UNIQUE INDEX uq_dead_dedupe ON dead_messages(source_queue,payload_hash,error_code);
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
CREATE TABLE idempotency_requests (
 request_id uuid PRIMARY KEY, principal_issuer varchar(500) NOT NULL, principal_subject varchar(255) NOT NULL,
 http_method varchar(10) NOT NULL, resource_path varchar(500) NOT NULL,
 idempotency_key varchar(128) NOT NULL CHECK(idempotency_key ~ '^[A-Za-z0-9_.:-]{1,128}$'),
 request_hash char(64) NOT NULL CHECK(request_hash ~ '^[0-9a-f]{64}$'),
 resource_id uuid,
 response_status integer, response_body jsonb, response_headers jsonb NOT NULL DEFAULT '{}'::jsonb,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(), expires_at timestamptz,
 UNIQUE(principal_issuer,principal_subject,http_method,resource_path,idempotency_key),
 CHECK(response_status IS NULL OR response_status BETWEEN 200 AND 299),
 CHECK(response_status IS NULL OR response_status=204 OR (response_body IS NOT NULL AND response_body<>'null'::jsonb)),
 CHECK(response_status IS DISTINCT FROM 204 OR response_body IS NULL),
 CHECK(jsonb_typeof(response_headers)='object'),
 CHECK(expires_at IS NULL OR expires_at>=created_at)
);
CREATE INDEX ix_idempotency_expiry ON idempotency_requests(expires_at);
-- A provisional claim is allowed only inside an uncommitted transaction.
CREATE FUNCTION require_completed_idempotency() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF EXISTS(SELECT 1 FROM idempotency_requests WHERE request_id=NEW.request_id
           AND (resource_id IS NULL OR response_status IS NULL)) THEN
  RAISE EXCEPTION 'incomplete idempotency claim cannot commit' USING ERRCODE='23514';
 END IF;
 RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER tr_idempotency_complete AFTER INSERT OR UPDATE ON idempotency_requests
 DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION require_completed_idempotency();
CREATE TABLE audit_records (
 audit_id uuid PRIMARY KEY, actor_issuer varchar(500) NOT NULL, actor_subject varchar(255) NOT NULL,
 action varchar(100) NOT NULL, resource_id uuid, correlation_id uuid NOT NULL, outcome varchar(30) NOT NULL,
 reason varchar(1000), metadata jsonb NOT NULL DEFAULT '{}'::jsonb, created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX ix_audit_resource ON audit_records(resource_id,created_at);
