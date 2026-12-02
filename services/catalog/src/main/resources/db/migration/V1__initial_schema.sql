-- Flyway migration for catalog_db only. Run once using migration account.
CREATE TABLE terms (
 term_id uuid PRIMARY KEY, code varchar(50) NOT NULL UNIQUE, name varchar(200) NOT NULL,
 registration_open_at timestamptz NOT NULL, registration_close_at timestamptz NOT NULL, payment_due_at timestamptz NOT NULL,
 preparation_status varchar(20) NOT NULL CHECK(preparation_status IN ('DRAFT','PREPARING','PREPARED')),
 registration_status varchar(20) CHECK(registration_status IN ('PREPARING','READY','OPEN','CLOSED')),
 registration_version bigint NOT NULL DEFAULT 0 CHECK(registration_version>=0), manifest_version bigint NOT NULL DEFAULT 0 CHECK(manifest_version>=0),
 manifest_hash char(64) CHECK(manifest_hash ~ '^[0-9a-f]{64}$'), manifest_payload jsonb, fee_policy_id uuid, closure_id uuid,
 version bigint NOT NULL CHECK(version>=1), created_at timestamptz NOT NULL DEFAULT clock_timestamp(), updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 CHECK(registration_open_at<registration_close_at AND registration_close_at<payment_due_at),
 CHECK((preparation_status='DRAFT' AND manifest_version=0 AND manifest_hash IS NULL AND manifest_payload IS NULL)
    OR (preparation_status<>'DRAFT' AND manifest_version>=1 AND manifest_hash IS NOT NULL AND manifest_payload IS NOT NULL)),
 CHECK(preparation_status<>'PREPARED' OR fee_policy_id IS NOT NULL),
 CHECK((registration_status IS NULL)=(registration_version=0)),
 CHECK((registration_status IS NOT DISTINCT FROM 'CLOSED')=(closure_id IS NOT NULL))
);
CREATE TABLE courses (
 course_id uuid PRIMARY KEY, code varchar(50) NOT NULL UNIQUE, name varchar(200) NOT NULL,
 default_credits integer NOT NULL CHECK(default_credits BETWEEN 1 AND 6), version bigint NOT NULL CHECK(version>=1),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(), updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE TABLE sections (
 section_id uuid PRIMARY KEY, term_id uuid NOT NULL REFERENCES terms(term_id), course_id uuid NOT NULL REFERENCES courses(course_id),
 code varchar(50) NOT NULL, course_code_snapshot varchar(50) NOT NULL, course_name_snapshot varchar(200) NOT NULL,
 credits integer NOT NULL CHECK(credits BETWEEN 1 AND 6), capacity integer NOT NULL CHECK(capacity BETWEEN 1 AND 1000),
 publication_status varchar(20) NOT NULL CHECK(publication_status IN ('DRAFT','PUBLISHED')),
 snapshot_hash char(64) CHECK(snapshot_hash ~ '^[0-9a-f]{64}$'), published_at timestamptz,
 version bigint NOT NULL CHECK(version>=1), created_at timestamptz NOT NULL DEFAULT clock_timestamp(), updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 UNIQUE(term_id,code), CHECK((publication_status='PUBLISHED')=(snapshot_hash IS NOT NULL AND published_at IS NOT NULL)),
 CHECK((snapshot_hash IS NULL)=(published_at IS NULL))
);
CREATE INDEX ix_sections_term ON sections(term_id,section_id);
CREATE INDEX ix_sections_course ON sections(course_id);
CREATE TABLE section_schedule_slots (
 slot_id uuid PRIMARY KEY, section_id uuid NOT NULL REFERENCES sections(section_id),
 day_of_week integer NOT NULL CHECK(day_of_week BETWEEN 1 AND 7), start_time time NOT NULL, end_time time NOT NULL,
 CHECK(start_time<end_time AND end_time<time '24:00:00'), UNIQUE(section_id,day_of_week,start_time,end_time)
);
CREATE TABLE preparation_jobs (
 job_id uuid PRIMARY KEY, term_id uuid NOT NULL UNIQUE REFERENCES terms(term_id),
 status varchar(30) NOT NULL CHECK(status IN ('PENDING','PROCESSING','RETRYING','SUCCESS','FAILED')),
 manifest_hash char(64) NOT NULL CHECK(manifest_hash ~ '^[0-9a-f]{64}$'), attempts integer NOT NULL DEFAULT 0 CHECK(attempts>=0),
 next_attempt_at timestamptz NOT NULL, lease_until timestamptz, claim_token uuid, last_error_code varchar(100),
 updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 CHECK((status='PROCESSING')=(lease_until IS NOT NULL AND claim_token IS NOT NULL)), CHECK((lease_until IS NULL)=(claim_token IS NULL))
);
CREATE INDEX ix_prep_due ON preparation_jobs(status,next_attempt_at);
CREATE INDEX ix_prep_lease ON preparation_jobs(status,lease_until);
-- Parent term -> section locks are required for every section/slot mutation; publish also locks course.
CREATE FUNCTION protect_catalog_term() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF NEW.term_id<>OLD.term_id OR NEW.code<>OLD.code THEN RAISE EXCEPTION 'immutable term identity' USING ERRCODE='23514'; END IF;
 IF OLD.preparation_status<>'DRAFT' AND ROW(NEW.name,NEW.registration_open_at,NEW.registration_close_at,NEW.payment_due_at,NEW.manifest_version,NEW.manifest_hash,NEW.manifest_payload)
 IS DISTINCT FROM ROW(OLD.name,OLD.registration_open_at,OLD.registration_close_at,OLD.payment_due_at,OLD.manifest_version,OLD.manifest_hash,OLD.manifest_payload) THEN
 RAISE EXCEPTION 'immutable prepared term' USING ERRCODE='23514'; END IF;
 IF OLD.preparation_status<>NEW.preparation_status AND NOT ((OLD.preparation_status='DRAFT' AND NEW.preparation_status='PREPARING') OR (OLD.preparation_status='PREPARING' AND NEW.preparation_status='PREPARED')) THEN
 RAISE EXCEPTION 'invalid preparation transition' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_term_guard BEFORE UPDATE ON terms FOR EACH ROW EXECUTE FUNCTION protect_catalog_term();
CREATE FUNCTION protect_section() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF OLD.publication_status='PUBLISHED' AND NEW IS DISTINCT FROM OLD THEN RAISE EXCEPTION 'immutable section' USING ERRCODE='23514'; END IF;
 IF NEW.term_id<>OLD.term_id OR NEW.section_id<>OLD.section_id THEN RAISE EXCEPTION 'immutable section identity' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_section_guard BEFORE UPDATE ON sections FOR EACH ROW EXECUTE FUNCTION protect_section();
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

CREATE FUNCTION guard_section_parent() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE prep varchar(20);
BEGIN
 SELECT preparation_status INTO prep FROM terms WHERE term_id=NEW.term_id FOR UPDATE;
 IF prep IS DISTINCT FROM 'DRAFT' THEN RAISE EXCEPTION 'term manifest locked' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_section_parent BEFORE INSERT OR UPDATE ON sections FOR EACH ROW EXECUTE FUNCTION guard_section_parent();
CREATE FUNCTION guard_slot_write() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE sid uuid; pub varchar(20); prep varchar(20); tid uuid;
BEGIN
 IF TG_OP='DELETE' THEN sid:=OLD.section_id; ELSE sid:=NEW.section_id; END IF;
 IF TG_OP='UPDATE' AND OLD.section_id<>NEW.section_id THEN RAISE EXCEPTION 'slot section immutable' USING ERRCODE='23514'; END IF;
 SELECT term_id INTO tid FROM sections WHERE section_id=sid;
 SELECT preparation_status INTO prep FROM terms WHERE term_id=tid FOR UPDATE;
 SELECT publication_status INTO pub FROM sections WHERE section_id=sid FOR UPDATE;
 IF prep IS DISTINCT FROM 'DRAFT' OR pub IS DISTINCT FROM 'DRAFT' THEN RAISE EXCEPTION 'immutable schedule' USING ERRCODE='23514'; END IF;
 IF TG_OP='DELETE' THEN RETURN OLD; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_slot_guard BEFORE INSERT OR UPDATE OR DELETE ON section_schedule_slots FOR EACH ROW EXECUTE FUNCTION guard_slot_write();
CREATE FUNCTION guard_course_code() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF NEW.code<>OLD.code AND EXISTS(SELECT 1 FROM sections WHERE course_id=OLD.course_id AND publication_status='PUBLISHED') THEN
 RAISE EXCEPTION 'published course code immutable' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_course_code BEFORE UPDATE ON courses FOR EACH ROW EXECUTE FUNCTION guard_course_code();
