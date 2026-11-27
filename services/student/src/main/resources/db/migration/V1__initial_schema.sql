-- Flyway migration for student_db only. Run once using migration account.
CREATE TABLE students (
 student_id uuid PRIMARY KEY, keycloak_issuer varchar(500) NOT NULL, keycloak_sub varchar(255) NOT NULL,
 code varchar(50) NOT NULL UNIQUE, full_name varchar(200) NOT NULL, email varchar(254) NOT NULL,
 status varchar(20) NOT NULL CHECK(status IN ('ACTIVE','INACTIVE')), version bigint NOT NULL CHECK(version>=1),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(), updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 UNIQUE(keycloak_issuer,keycloak_sub)
);
CREATE TABLE student_status_history (
 history_id uuid PRIMARY KEY, student_id uuid NOT NULL REFERENCES students(student_id),
 previous_status varchar(20) CHECK(previous_status IN ('ACTIVE','INACTIVE')),
 new_status varchar(20) NOT NULL CHECK(new_status IN ('ACTIVE','INACTIVE')),
 status_version bigint NOT NULL CHECK(status_version>=1), changed_at timestamptz NOT NULL,
 changed_by varchar(500) NOT NULL, UNIQUE(student_id,status_version),
 CHECK(previous_status IS DISTINCT FROM new_status)
);
CREATE INDEX ix_students_status ON students(status,student_id);
CREATE FUNCTION protect_student_identity() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF ROW(NEW.student_id,NEW.keycloak_issuer,NEW.keycloak_sub) IS DISTINCT FROM ROW(OLD.student_id,OLD.keycloak_issuer,OLD.keycloak_sub) THEN
  RAISE EXCEPTION 'immutable student identity' USING ERRCODE='23514';
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_student_identity BEFORE UPDATE ON students FOR EACH ROW EXECUTE FUNCTION protect_student_identity();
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
CREATE TABLE audit_records (
 audit_id uuid PRIMARY KEY, actor_issuer varchar(500) NOT NULL, actor_subject varchar(255) NOT NULL,
 action varchar(100) NOT NULL, resource_id uuid, correlation_id uuid NOT NULL, outcome varchar(30) NOT NULL,
 reason varchar(1000), metadata jsonb NOT NULL DEFAULT '{}'::jsonb, created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX ix_audit_resource ON audit_records(resource_id,created_at);
