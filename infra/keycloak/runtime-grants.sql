BEGIN;

GRANT USAGE ON SCHEMA public TO keycloak_runtime;
GRANT SELECT ON TABLE public.databasechangelog, public.databasechangeloglock TO keycloak_runtime;
-- PostgreSQL requires UPDATE on at least one column for Keycloak's startup SELECT FOR UPDATE.
GRANT UPDATE (locked) ON TABLE public.databasechangeloglock TO keycloak_runtime;

-- Keycloak owns every application table in this dedicated database.
DO $$
DECLARE
    relation record;
BEGIN
    FOR relation IN
        SELECT tablename
        FROM pg_tables
        WHERE schemaname = 'public'
          AND tableowner = current_user
          AND tablename NOT IN ('databasechangelog', 'databasechangeloglock')
    LOOP
        EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO keycloak_runtime',
                       relation.tablename);
    END LOOP;
END
$$;

GRANT USAGE ON ALL SEQUENCES IN SCHEMA public TO keycloak_runtime;

COMMIT;
