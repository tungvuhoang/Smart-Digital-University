#!/usr/bin/env bash
(
    set -euo pipefail

    password_dir=${SDU_DB_PASSWORD_DIR:?Set SDU_DB_PASSWORD_DIR to the mounted role password directory}
    export PGUSER="${POSTGRES_USER:?Set the bootstrap administrator}"
    export PGHOST=/var/run/postgresql
    if [[ -n ${POSTGRES_PASSWORD_FILE:-} ]]; then
        export PGPASSWORD="$(<"$POSTGRES_PASSWORD_FILE")"
    else
        export PGPASSWORD="${POSTGRES_PASSWORD:?Supply the bootstrap administrator password}"
    fi

    psql_command=(psql -X --quiet --no-password --set ON_ERROR_STOP=1)
    owners=(student catalog enrollment billing analytics integration legacy_accounting keycloak)

    # Fail before provisioning if a role secret is missing or empty.
    for owner in "${owners[@]}"; do
        for role in "${owner}_migration" "${owner}_runtime"; do
            if [[ ! -r "$password_dir/$role" || -z "$(<"$password_dir/$role")" ]]; then
                printf 'Missing or unreadable PostgreSQL password file for %s\n' "$role" >&2
                exit 1
            fi
        done
    done

    "${psql_command[@]}" --dbname postgres <<'SQL'
REVOKE CONNECT, TEMPORARY ON DATABASE postgres, template0, template1 FROM PUBLIC;
SQL

    for owner in "${owners[@]}"; do
        database="${owner}_db"
        migration="${owner}_migration"
        runtime="${owner}_runtime"

        SDU_MIGRATION_PASSWORD="$(<"$password_dir/$migration")" \
        SDU_RUNTIME_PASSWORD="$(<"$password_dir/$runtime")" \
        "${psql_command[@]}" --dbname postgres \
            --set database="$database" --set migration="$migration" --set runtime="$runtime" <<'SQL'
SET log_statement = 'none';
SET log_min_error_statement = 'panic';
SELECT pg_advisory_lock(hashtextextended('sdu:db-bootstrap:' || :'database', 0)) AS lock_acquired \gset
\getenv migration_password SDU_MIGRATION_PASSWORD
\getenv runtime_password SDU_RUNTIME_PASSWORD

SELECT format('CREATE ROLE %I LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD %L',
              roles.name, roles.password)
FROM (VALUES (:'migration', :'migration_password'), (:'runtime', :'runtime_password')) AS roles(name, password)
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = roles.name)
\gexec
\unset migration_password
\unset runtime_password

SELECT count(*) = 2 AND bool_and(rolcanlogin AND NOT
       (rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls)) AS roles_safe
FROM pg_roles WHERE rolname IN (:'migration', :'runtime')
\gset
\if :roles_safe
\else
DO $$ BEGIN RAISE EXCEPTION 'Existing SDU roles have unexpected login or administrative privileges'; END $$;
\endif

SELECT format('CREATE DATABASE %I OWNER %I', :'database', :'migration')
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = :'database')
\gexec
SELECT pg_get_userbyid(datdba) = :'migration' AS ownership_matches
FROM pg_database WHERE datname = :'database'
\gset
\if :ownership_matches
\else
DO $$ BEGIN RAISE EXCEPTION 'Existing SDU database has unexpected owner'; END $$;
\endif

REVOKE CONNECT, TEMPORARY ON DATABASE :"database" FROM PUBLIC;
GRANT CONNECT ON DATABASE :"database" TO :"migration", :"runtime";
SQL

        "${psql_command[@]}" --dbname "$database" --set runtime="$runtime" <<'SQL'
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO :"runtime";
SQL
    done
)
