-- Flyway migration for billing_db only. Run once using migration account.
CREATE TABLE term_fee_policies (
 fee_policy_id uuid PRIMARY KEY, term_id uuid NOT NULL UNIQUE, unit_price_vnd bigint NOT NULL CHECK(unit_price_vnd>0 AND unit_price_vnd<=375299968947541),
 currency char(3) NOT NULL CHECK(currency='VND'), status varchar(20) NOT NULL CHECK(status IN ('DRAFT','FROZEN')),
 version bigint NOT NULL CHECK(version>=1), frozen_at timestamptz, created_at timestamptz NOT NULL DEFAULT clock_timestamp(), updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 CHECK((status='FROZEN')=(frozen_at IS NOT NULL))
);
CREATE FUNCTION protect_frozen_policy() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF OLD.status='FROZEN' AND NEW IS DISTINCT FROM OLD THEN RAISE EXCEPTION 'frozen fee policy immutable' USING ERRCODE='23514'; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER tr_fee_guard BEFORE UPDATE ON term_fee_policies FOR EACH ROW EXECUTE FUNCTION protect_frozen_policy();
CREATE TABLE audit_records (
 audit_id uuid PRIMARY KEY, actor_issuer varchar(500) NOT NULL, actor_subject varchar(255) NOT NULL,
 action varchar(100) NOT NULL, resource_id uuid, correlation_id uuid NOT NULL, outcome varchar(30) NOT NULL,
 reason varchar(1000), metadata jsonb NOT NULL DEFAULT '{}'::jsonb, created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX ix_audit_resource ON audit_records(resource_id,created_at);
